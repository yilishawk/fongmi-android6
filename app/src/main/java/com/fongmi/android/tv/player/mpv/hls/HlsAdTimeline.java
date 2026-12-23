package com.fongmi.android.tv.player.mpv.hls;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * MPV「智能去广」的广告区间计划：识别区间供 seek 跳过；实验分支另有
 * {@link #deleteAds} 代理删段（借鉴 EXO，严格放弃条件，见该方法）。
 *
 * <p>为什么不照搬 EXO 的做法：EXO 的去广在 media3 fork 的 HLS 解析器里，
 * 解析清单时直接删掉广告分片，再靠 TimestampAdjuster 把各不连续段对齐到
 * 累积时长。MPV 没有这层时间戳对齐，若把删片后的清单喂给它，时间轴/seek
 * 会错位，AES 隐式 IV 与 byterange 的语义也会被打乱。</p>
 *
 * <p>所以这里保留<b>原始清单和原时间轴</b>：本类只算出广告在原时间轴上的
 * 毫秒区间，{@code MpvPlayerEngine} 在播放位置进入区间时精确 seek 到区间
 * 末尾。代价是总时长保留原样、跳广告时有一次正常 seek 的短暂停顿；好处是
 * 清单、密钥、Range、字幕时间戳全部不动。</p>
 *
 * <p>判定与 EXO 的 HlsAdsParser 同思路：只处理带 {@code EXT-X-ENDLIST}
 * 的点播清单；先按分片路径/文件名前缀的主群组识别（正文分片同目录同前缀，
 * 插入广告通常来自另一路径），找不到再按 {@code EXT-X-DISCONTINUITY}
 * 不连续块识别（广告型短块独立证据 + 正文块分片数众数小块，最后一块保留，
 * 见 {@code findAdsByDiscontinuity}）。</p>
 *
 * <p>⚠ 安全护栏：判定是启发式的，真实清单上发生过误识别——不连续块分片数
 * 平票时把数百秒的正文块标成广告。因此单个候选块超过
 * {@link #MAX_AUTO_SKIP_BLOCK_US}（120 秒）一律保留不跳；重复分片身份导致
 * 分类歧义、时长无效/溢出、非点播、候选删光全部内容时，整体放弃去广。
 * 宁可播一段广告，不可跳掉正文。</p>
 *
 * <p>纯 Java、无 Android 依赖，方便单测与静态核对。</p>
 */
public final class HlsAdTimeline {

    public static final HlsAdTimeline NONE = new HlsAdTimeline(Collections.emptyList(), 0, "no-ads");

    private static final int MAX_SEGMENTS = 100_000;
    /** 单个候选广告块的自动跳过上限（微秒）。见类注释：防误识别跳正文。 */
    private static final long MAX_AUTO_SKIP_BLOCK_US = 120_000_000L;
    /** 广告型块（独立证据）的总时长上限（微秒）。 */
    private static final long AD_LIKE_BLOCK_MAX_US = 60_000_000L;
    /** 广告型块的分片数上限。 */
    private static final int AD_LIKE_BLOCK_MAX_SEGMENTS = 5;
    /**
     * 仅靠「分片数明显小于众数」这一弱证据命中的候选块时长上限（微秒）。
     * 众数频次低时众数可能只是平票撑出的大块（正文被 discontinuity 切碎
     * 的清单上出现过 13 段/50.5 秒正文块被误标），取 45 秒排除这类正文块；
     * 已观测的真广告块为 16–29 秒，不受影响。代价：45–60 秒、平均段时长
     * 又不异常的真广告在众数不稳定时漏检（正常播放，不误删）。
     */
    private static final long WEAK_CANDIDATE_MAX_US = 45_000_000L;

    private final List<Range> ranges;
    private final long durationUs;
    private final String reason;

    private HlsAdTimeline(List<Range> ranges, long durationUs, String reason) {
        this.ranges = Collections.unmodifiableList(new ArrayList<>(ranges));
        this.durationUs = durationUs;
        this.reason = reason;
    }

    // ------------------------------------------------------------------ 判定入口

    /**
     * 从一份 media playlist 文本识别广告区间。
     *
     * @param text        清单原文（未经代理重写的上游文本）
     * @param playlistUrl 清单最终 URL，用于把相对分片地址解析成绝对地址再分组；可为 null
     * @return 广告区间计划；任何不确定情况都返回 {@link #NONE}（正常播放）
     */
    public static HlsAdTimeline detect(String text, String playlistUrl) {
        try {
            Playlist playlist = parse(text, playlistUrl);
            if (playlist == null) return NONE;
            boolean[] ads = findAdsByPrefix(playlist);
            String method = "prefix";
            if (ads == null) {
                ads = findAdsByDiscontinuity(playlist);
                method = "discontinuity";
            }
            if (ads == null) return NONE;
            return build(playlist, ads, method);
        } catch (Throwable e) {
            // 去广是锦上添花：任何异常都退回正常播放，绝不影响能播的源。
            return NONE;
        }
    }

    // ------------------------------------------------------------------ 判定：路径/前缀主群组

    /**
     * 按「目录」分组、再按「目录 + 文件名前缀」分组：时长占主导（&gt;50%）的
     * 群组视为正文，其余群组的分片为广告候选。没有主导群组（如正文分片被
     * 拆到两个 CDN 各半）时返回 null，交给不连续块判定，避免误伤。
     */
    private static boolean[] findAdsByPrefix(Playlist playlist) {
        boolean[] ads = findAdsByGroup(playlist, true);
        if (ads != null) return ads;
        return findAdsByGroup(playlist, false);
    }

    private static boolean[] findAdsByGroup(Playlist playlist, boolean directoryOnly) {
        Map<String, Long> groupDuration = new HashMap<>();
        List<String> keys = new ArrayList<>(playlist.segments.size());
        for (Segment segment : playlist.segments) {
            String key = directoryOnly ? directoryKey(segment.resolvedUri) : prefixKey(segment.resolvedUri);
            keys.add(key);
            Long sum = groupDuration.get(key);
            groupDuration.put(key, (sum == null ? 0 : sum) + segment.durationUs);
        }
        if (groupDuration.size() < 2) return null;
        String mainKey = null;
        long mainDuration = 0;
        for (Map.Entry<String, Long> entry : groupDuration.entrySet()) {
            if (entry.getValue() > mainDuration) {
                mainDuration = entry.getValue();
                mainKey = entry.getKey();
            }
        }
        // 主群组必须占总时长一半以上才敢把其余都当广告。
        if (mainKey == null || mainDuration * 2 <= playlist.totalUs) return null;
        boolean[] ads = new boolean[playlist.segments.size()];
        boolean any = false;
        for (int i = 0; i < keys.size(); i++) {
            if (!mainKey.equals(keys.get(i))) {
                ads[i] = true;
                any = true;
            }
        }
        return any ? ads : null;
    }

    /** 分组键：scheme://host[:port] + 目录路径（去掉 query 与文件名）。 */
    private static String directoryKey(String uri) {
        String path = stripQuery(uri);
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(0, slash + 1);
    }

    /** 分组键：目录 + 文件名前缀（去掉扩展名与尾部序号）。 */
    private static String prefixKey(String uri) {
        String path = stripQuery(uri);
        int slash = path.lastIndexOf('/');
        String directory = slash < 0 ? "" : path.substring(0, slash + 1);
        String name = slash < 0 ? path : path.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        int end = name.length();
        while (end > 0 && Character.isDigit(name.charAt(end - 1))) end--;
        while (end > 0 && (name.charAt(end - 1) == '-' || name.charAt(end - 1) == '_')) end--;
        return directory + name.substring(0, end);
    }

    private static String stripQuery(String uri) {
        int query = uri.indexOf('?');
        return query < 0 ? uri : uri.substring(0, query);
    }

    // ------------------------------------------------------------------ 判定：不连续块

    /**
     * 按 {@code EXT-X-DISCONTINUITY} 分块：最后一块沿用 EXO 判定器的保留
     * 策略不参与。两条独立证据，任一命中即为候选：
     *
     * <p>1. <b>广告型块</b>：总时长 ≤60 秒、分片数 ≤5、且平均段时长
     * ≥1.8×全表段时长中位数。插入广告常见构造是少数长分片拼成的短块，
     * 正文段时长则相对均匀；中位数自适应使正文段普遍较长的源不被误伤。
     * 这条不依赖众数——正文块大小全不重复时，两个同为 3 段的广告块会
     * 反而成为唯一重复的「众数」，纯众数判定整体失效（真实清单已出现）。</p>
     *
     * <p>2. <b>众数小块</b>（原有判定）：其余块以分片数的众数为正文块
     * 大小（平票取较大者，与 EXO 一致），明显小于众数的块视为广告；
     * 候选还须分片数不超过众数一半，或众数出现至少两次且候选更小。
     * 这是弱证据，另加时长上限：众数频次 ≥3 说明正文切分节奏稳定，
     * 上限放宽到 120 秒护栏；频次 &lt;3 时众数可能只是平票撑出的大块，
     * 上限收紧到 {@link #WEAK_CANDIDATE_MAX_US}，防误标正文块。</p>
     *
     * <p>众数自检：广告型块不参与众数统计，不作正文参照。</p>
     */
    private static boolean[] findAdsByDiscontinuity(Playlist playlist) {
        List<int[]> blocks = new ArrayList<>(); // [startIndex, segmentCount]
        int start = 0;
        for (int i = 1; i < playlist.segments.size(); i++) {
            if (playlist.segments.get(i).discontinuityBefore) {
                blocks.add(new int[]{start, i - start});
                start = i;
            }
        }
        blocks.add(new int[]{start, playlist.segments.size() - start});
        if (blocks.size() < 2) return null;

        long medianUs = medianSegmentUs(playlist);
        long[] blockUs = new long[blocks.size()];
        boolean[] adLike = new boolean[blocks.size()];
        for (int i = 0; i < blocks.size() - 1; i++) {
            int[] block = blocks.get(i);
            long sumUs = 0;
            for (int j = block[0]; j < block[0] + block[1]; j++) {
                sumUs += playlist.segments.get(j).durationUs;
            }
            blockUs[i] = sumUs;
            adLike[i] = isAdLikeBlock(block[1], sumUs, medianUs);
        }

        // 众数只在非最后一块、且非广告型块里取（广告型块不作正文参照）。
        Map<Integer, Integer> frequency = new HashMap<>();
        for (int i = 0; i < blocks.size() - 1; i++) {
            if (adLike[i]) continue;
            int size = blocks.get(i)[1];
            Integer count = frequency.get(size);
            frequency.put(size, count == null ? 1 : count + 1);
        }
        int modeSize = -1;
        int modeFrequency = 0;
        for (Map.Entry<Integer, Integer> entry : frequency.entrySet()) {
            if (entry.getValue() > modeFrequency
                    || (entry.getValue() == modeFrequency && entry.getKey() > modeSize)) {
                modeFrequency = entry.getValue();
                modeSize = entry.getKey();
            }
        }

        long weakMaxUs = modeFrequency >= 3 ? MAX_AUTO_SKIP_BLOCK_US : WEAK_CANDIDATE_MAX_US;
        boolean[] ads = new boolean[playlist.segments.size()];
        boolean any = false;
        for (int i = 0; i < blocks.size() - 1; i++) {
            int[] block = blocks.get(i);
            int size = block[1];
            boolean candidate = adLike[i]
                    || (modeSize > 0 && size < modeSize
                            && (size * 2 <= modeSize || modeFrequency >= 2)
                            && blockUs[i] <= weakMaxUs);
            if (!candidate) continue;
            for (int j = block[0]; j < block[0] + size; j++) ads[j] = true;
            any = true;
        }
        return any ? ads : null;
    }

    /**
     * 广告型块：短总时长 + 少分片 + 平均段时长明显高于全表段时长中位数
     * （≥1.8 倍，整数运算避免浮点）。三重条件同时满足的正文块很少；
     * 片头/回顾等短正文块通常段时长与正文一致，不命中第三条。
     */
    private static boolean isAdLikeBlock(int segmentCount, long blockUs, long medianUs) {
        return segmentCount <= AD_LIKE_BLOCK_MAX_SEGMENTS
                && blockUs <= AD_LIKE_BLOCK_MAX_US
                && medianUs > 0 && medianUs <= AD_LIKE_BLOCK_MAX_US
                && blockUs * 10 >= segmentCount * medianUs * 18;
    }

    /** 全表分片时长中位数（微秒）；偶数个取中间两值平均。 */
    private static long medianSegmentUs(Playlist playlist) {
        int count = playlist.segments.size();
        long[] durations = new long[count];
        for (int i = 0; i < count; i++) durations[i] = playlist.segments.get(i).durationUs;
        Arrays.sort(durations);
        int mid = count / 2;
        return count % 2 == 1 ? durations[mid] : (durations[mid - 1] + durations[mid]) / 2;
    }

    // ------------------------------------------------------------------ 护栏与区间构建

    /**
     * 把候选分类变成区间：先按不连续边界/正文分片切成独立候选块逐块校验
     * 120 秒上限（误标的长正文块不能吞掉相邻的真广告），再合并相邻区间。
     * 重复分片身份（URI+时长+byterange 相同）分类不一致、或候选覆盖全部
     * 内容时，整体放弃。
     */
    private static HlsAdTimeline build(Playlist playlist, boolean[] ads, String method) {
        Map<String, Boolean> identityClass = new HashMap<>();
        int kept = 0;
        for (int i = 0; i < playlist.segments.size(); i++) {
            Segment segment = playlist.segments.get(i);
            String identity = segment.uri + '\n' + segment.durationUs + '\n' + segment.byteRange;
            Boolean previous = identityClass.put(identity, ads[i]);
            if (previous != null && previous != ads[i]) return NONE; // 歧义：无法唯一映射
            if (!ads[i]) kept++;
        }
        if (kept == 0) return NONE; // 删光全部内容必然是误判

        List<Range> ranges = new ArrayList<>();
        long positionUs = 0;
        long blockStartUs = -1;
        int preservedBlocks = 0;
        for (int i = 0; i < playlist.segments.size(); i++) {
            Segment segment = playlist.segments.get(i);
            // 候选块在正文分片或不连续边界处收尾，逐块过 120 秒护栏。
            if (blockStartUs >= 0 && (!ads[i] || segment.discontinuityBefore)) {
                if (!addRange(ranges, blockStartUs, positionUs)) preservedBlocks++;
                blockStartUs = -1;
            }
            if (ads[i] && blockStartUs < 0) blockStartUs = positionUs;
            positionUs += segment.durationUs;
        }
        if (blockStartUs >= 0 && !addRange(ranges, blockStartUs, positionUs)) preservedBlocks++;
        // 相邻候选块合并后总长同样受 120 秒上限约束（如广告分片逐片带
        // discontinuity 时逐块校验会失效），超限的合并区间整体保留不跳。
        // （不用 Collection.removeIf：那是 API 24，minSdk 23 会 NoSuchMethodError。）
        for (Iterator<Range> it = ranges.iterator(); it.hasNext(); ) {
            Range range = it.next();
            if (range.endMs - range.startMs > MAX_AUTO_SKIP_BLOCK_US / 1000) it.remove();
        }
        if (ranges.isEmpty()) return NONE;
        String reason = method + (preservedBlocks > 0 ? "-long-blocks-preserved" : "");
        return new HlsAdTimeline(ranges, playlist.totalUs, reason);
    }

    /** 超过 120 秒的候选块保留不跳（返回 false）；区间向内取整，绝不多跳正文。 */
    private static boolean addRange(List<Range> ranges, long startUs, long endUs) {
        if (endUs - startUs > MAX_AUTO_SKIP_BLOCK_US) return false;
        long startMs = startUs / 1000 + (startUs % 1000 == 0 ? 0 : 1);
        long endMs = endUs / 1000;
        if (endMs <= startMs) return true;
        if (!ranges.isEmpty() && ranges.get(ranges.size() - 1).endMs == startMs) {
            startMs = ranges.remove(ranges.size() - 1).startMs;
        }
        ranges.add(new Range(startMs, endMs));
        return true;
    }

    // ------------------------------------------------------------------ 清单解析

    /**
     * 只解析点播 media playlist：master（STREAM-INF）、低延迟 PART/SKIP、
     * I-frame 清单、直播（无 ENDLIST）一律返回 null，不参与去广。
     */
    private static Playlist parse(String text, String playlistUrl) {
        if (text == null) return null;
        String content = text.trim();
        if (content.startsWith("\uFEFF")) content = content.substring(1);
        if (!content.startsWith("#EXTM3U")) return null;
        List<Segment> segments = new ArrayList<>();
        long durationUs = -1;
        long totalUs = 0;
        String byteRange = "";
        boolean discontinuity = false;
        boolean ended = false;
        String deleteBail = null;
        String[] lines = content.split("\\r?\\n", -1);
        int blockStart = -1; // 首分片标签块起点在首个 EXTINF 处定，清单头不进分片块
        try {
            for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
                String line = lines[lineIndex].trim();
                // 删段放弃条件（只影响 deleteAds，不影响 seek 跳过计划）：
                // 加密/IV、byterange、MAP、PDT/cue 引用、discontinuity 序号
                // 在删段后语义都会变，任一出现整表不删。
                if (deleteBail == null) {
                    if (line.startsWith("#EXT-X-KEY:")) deleteBail = "key";
                    else if (line.startsWith("#EXT-X-BYTERANGE:")) deleteBail = "byterange";
                    else if (line.startsWith("#EXT-X-MAP:")) deleteBail = "map";
                    else if (line.startsWith("#EXT-X-PROGRAM-DATE-TIME")) deleteBail = "pdt";
                    else if (line.startsWith("#EXT-X-CUE") || line.startsWith("#EXT-X-DATERANGE")
                            || line.startsWith("#EXT-X-SCTE") || line.startsWith("#EXT-X-ASSET")) deleteBail = "cue";
                    else if (line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE")) deleteBail = "discontinuity-sequence";
                }
                if (line.startsWith("#EXT-X-STREAM-INF:")
                        || line.startsWith("#EXT-X-PART:")
                        || line.startsWith("#EXT-X-SKIP:")
                        || line.equals("#EXT-X-I-FRAMES-ONLY")) return null;
                if (line.equals("#EXT-X-ENDLIST")) {
                    ended = true;
                } else if (line.equals("#EXT-X-DISCONTINUITY")) {
                    discontinuity = true;
                } else if (line.startsWith("#EXTINF:")) {
                    if (ended || durationUs >= 0) return null;
                    if (blockStart < 0) blockStart = lineIndex;
                    int comma = line.indexOf(',');
                    String value = line.substring(8, comma < 0 ? line.length() : comma).trim();
                    if (value.length() > 48) return null;
                    BigDecimal seconds = new BigDecimal(value);
                    if (seconds.scale() < -12 || seconds.scale() > 18) return null;
                    durationUs = seconds.movePointRight(6)
                            .setScale(0, RoundingMode.HALF_UP).longValueExact();
                    if (durationUs <= 0) return null;
                } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                    byteRange = line.substring(17).trim();
                } else if (!line.isEmpty() && !line.startsWith("#")) {
                    if (ended || durationUs <= 0 || segments.size() >= MAX_SEGMENTS) return null;
                    totalUs = Math.addExact(totalUs, durationUs);
                    segments.add(new Segment(line, resolve(playlistUrl, line), durationUs, byteRange,
                            discontinuity, blockStart, lineIndex));
                    durationUs = -1;
                    byteRange = "";
                    discontinuity = false;
                    blockStart = lineIndex + 1;
                }
            }
        } catch (IllegalArgumentException | ArithmeticException e) {
            return null;
        }
        if (!ended || durationUs >= 0 || segments.isEmpty()) return null;
        return new Playlist(segments, totalUs, lines, deleteBail);
    }

    private static String resolve(String base, String uri) {
        if (base == null || uri.startsWith("http://") || uri.startsWith("https://")) return uri;
        try {
            return URI.create(base).resolve(uri).toString();
        } catch (Throwable e) {
            return uri;
        }
    }


    // ------------------------------------------------------------------ 代理删段（实验）

    /**
     * 借鉴 EXO：在代理转发 media playlist 前直接删掉广告分片，mpv 拿到的
     * 清单里没有广告段——不闪、不用 seek、不用冻结。代价是时间轴变短
     * （总时长减去广告总长，广告后位置整体前移），且删段后正文分片的
     * 原始 PTS 偏移要靠 ffmpeg 在 discontinuity 处归一化，未经真机证明，
     * 故只在实验分支启用且放弃条件比 seek 跳过严得多。
     *
     * <p>放弃（返回 bail 原因，调用方退回原清单 + seek 跳过）：非点播/
     * master/直播（parse 已挡）、含 EXT-X-KEY / BYTERANGE / MAP /
     * PROGRAM-DATE-TIME / CUE·DATERANGE·SCTE / DISCONTINUITY-SEQUENCE、
     * 检测无候选或身份歧义、候选删光全部、任一候选块或合并区间 &gt;120 秒。
     * 独立 rendition / 多变体由代理层放弃（本类只看单份清单）。</p>
     *
     * <p>删段时：广告分片的整个标签块（EXTINF/注释/discontinuity/URI）
     * 一并删除；每个删除段之后第一个保留分片前保留恰好一个
     * EXT-X-DISCONTINUITY（给 ffmpeg 时间戳归一化的信号），片头/片尾
     * 删除段不留 discontinuity；EXT-X-MEDIA-SEQUENCE 原样保留（无 KEY
     * 时序号只影响 IV，此处已放弃含 KEY 清单）。</p>
     */
    public static DeleteResult deleteAds(String text, String playlistUrl) {
        try {
            Playlist playlist = parse(text, playlistUrl);
            if (playlist == null) return DeleteResult.bail("not-vod-media");
            if (playlist.deleteBail != null) return DeleteResult.bail(playlist.deleteBail);
            boolean[] ads = findAdsByPrefix(playlist);
            String method = "prefix";
            if (ads == null) {
                ads = findAdsByDiscontinuity(playlist);
                method = "discontinuity";
            }
            if (ads == null) return DeleteResult.bail("no-candidate");
            // 与 build() 相同的身份歧义/删光护栏，但 >120 秒整表放弃不删
            // （seek 跳过可以只保留长块，删段删一半会让时间轴更难解释）。
            Map<String, Boolean> identityClass = new HashMap<>();
            int kept = 0;
            for (int i = 0; i < playlist.segments.size(); i++) {
                Segment segment = playlist.segments.get(i);
                String identity = segment.uri + '\n' + segment.durationUs + '\n' + segment.byteRange;
                Boolean previous = identityClass.put(identity, ads[i]);
                if (previous != null && previous != ads[i]) return DeleteResult.bail("ambiguous");
                if (!ads[i]) kept++;
            }
            if (kept == 0) return DeleteResult.bail("all-ads");
            long runUs = 0;
            long deletedUs = 0;
            int deleted = 0;
            int deletedBlocks = 0;
            for (int i = 0; i < playlist.segments.size(); i++) {
                if (ads[i]) {
                    if (runUs == 0) deletedBlocks++;
                    runUs += playlist.segments.get(i).durationUs;
                    deletedUs += playlist.segments.get(i).durationUs;
                    deleted++;
                    if (runUs > MAX_AUTO_SKIP_BLOCK_US) return DeleteResult.bail("block-too-long");
                } else {
                    runUs = 0;
                }
            }
            if (deleted == 0) return DeleteResult.bail("no-candidate");
            return new DeleteResult(renderDeleted(playlist, ads), null, deleted, deletedBlocks, deletedUs / 1000, method);
        } catch (Throwable e) {
            return DeleteResult.bail("error");
        }
    }

    /** 按分片标签块拼删段后清单；保留分片的标签原样，拼接处补一个 discontinuity。 */
    private static String renderDeleted(Playlist playlist, boolean[] ads) {
        StringBuilder out = new StringBuilder();
        int firstBlockStart = playlist.segments.get(0).blockStartLine;
        for (int i = 0; i < firstBlockStart; i++) out.append(playlist.lines[i]).append('\n');
        boolean splicePending = false;
        boolean wroteSegment = false;
        for (int i = 0; i < playlist.segments.size(); i++) {
            Segment segment = playlist.segments.get(i);
            if (ads[i]) {
                splicePending = true;
                continue;
            }
            boolean discontinuityWritten = false;
            for (int line = segment.blockStartLine; line <= segment.uriLine; line++) {
                String trimmed = playlist.lines[line].trim();
                if (trimmed.equals("#EXT-X-DISCONTINUITY")) {
                    // 拼接处只留一个；无拼接的原始 discontinuity 原样保留。
                    if (splicePending && wroteSegment && !discontinuityWritten) {
                        out.append("#EXT-X-DISCONTINUITY\n");
                        discontinuityWritten = true;
                    } else if (!splicePending) {
                        out.append(playlist.lines[line]).append('\n');
                        discontinuityWritten = true;
                    }
                    continue;
                }
                if (splicePending && wroteSegment && !discontinuityWritten
                        && trimmed.startsWith("#EXTINF:")) {
                    out.append("#EXT-X-DISCONTINUITY\n");
                    discontinuityWritten = true;
                }
                out.append(playlist.lines[line]).append('\n');
            }
            splicePending = false;
            wroteSegment = true;
        }
        int lastUri = playlist.segments.get(playlist.segments.size() - 1).uriLine;
        for (int i = lastUri + 1; i < playlist.lines.length; i++) {
            String trimmed = playlist.lines[i].trim();
            if (trimmed.equals("#EXT-X-DISCONTINUITY")) continue;
            out.append(playlist.lines[i]);
            if (i < playlist.lines.length - 1) out.append('\n');
        }
        return out.toString();
    }

    /** {@link #deleteAds} 结果：成功带删段后清单，放弃带原因。 */
    public static final class DeleteResult {

        public final String text;
        public final String bailReason;
        public final int deletedSegments;
        /** 连续广告块数（插播段数），提示文案用；与分片数不同。 */
        public final int deletedBlocks;
        public final long deletedMs;
        public final String method;

        private DeleteResult(String text, String bailReason, int deletedSegments, int deletedBlocks, long deletedMs, String method) {
            this.text = text;
            this.bailReason = bailReason;
            this.deletedSegments = deletedSegments;
            this.deletedBlocks = deletedBlocks;
            this.deletedMs = deletedMs;
            this.method = method;
        }

        static DeleteResult bail(String reason) {
            return new DeleteResult(null, reason, 0, 0, 0, null);
        }

        public boolean deleted() {
            return text != null;
        }
    }

    // ------------------------------------------------------------------ 查询

    public boolean isEmpty() {
        return ranges.isEmpty();
    }

    public int rangeCount() {
        return ranges.size();
    }

    public String reason() {
        return reason;
    }

    /** 两份计划切点是否完全一致（主清单多码率变体间比对用）。 */
    public boolean sameCuts(HlsAdTimeline other) {
        return other != null && durationUs == other.durationUs && ranges.equals(other.ranges);
    }

    /** 位置落在广告区间内时返回区间末尾（seek 目标），否则返回 -1。 */
    public long skipTargetMs(long positionMs) {
        Range range = rangeAt(positionMs);
        return range == null ? -1 : range.endMs;
    }

    /**
     * 位置之后（含当前位置所在区间）最近一个广告区间的起点，无则 -1。
     * 引擎据此在边界临近时加密轮询，平时保持低频。
     */
    public long nextStartMs(long positionMs) {
        for (Range range : ranges) {
            if (positionMs < range.endMs) return range.startMs;
        }
        return -1;
    }

    /** 日志用区间摘要，如 {@code [496320,512786) [2013507,2031173)}。 */
    public String describe() {
        StringBuilder out = new StringBuilder();
        for (Range range : ranges) {
            if (out.length() > 0) out.append(' ');
            out.append('[').append(range.startMs).append(',').append(range.endMs).append(')');
        }
        return out.toString();
    }

    private Range rangeAt(long positionMs) {
        int low = 0;
        int high = ranges.size() - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            Range range = ranges.get(mid);
            if (positionMs < range.startMs) high = mid - 1;
            else if (positionMs >= range.endMs) low = mid + 1;
            else return range;
        }
        return null;
    }

    // ------------------------------------------------------------------ 类型

    public static final class Range {

        public final long startMs;
        public final long endMs;

        Range(long startMs, long endMs) {
            this.startMs = startMs;
            this.endMs = endMs;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Range)) return false;
            Range range = (Range) other;
            return startMs == range.startMs && endMs == range.endMs;
        }

        @Override
        public int hashCode() {
            return Objects.hash(startMs, endMs);
        }
    }

    /**
     * 防重复触发：同一区间只发一次 seek，旧的位置事件不会反复跳。
     * 用户手动 seek 后由引擎 {@link #clear()}，使拖回广告仍能再次跳过。
     */
    public static final class SkipState {

        private final Set<Range> requested = new HashSet<>();

        /** 位置命中未跳过的区间时返回 seek 目标，否则 -1。 */
        public long nextTargetMs(HlsAdTimeline timeline, long positionMs) {
            return nextTargetMs(timeline, positionMs, 0);
        }

        /**
         * 同上，但允许在区间起点前 {@code leadMs} 毫秒就触发（提前 seek）。
         *
         * <p>为什么提前：等位置真正进入广告才 seek，轮询间隔 + seek 生效
         * 延迟期间广告首帧已经上屏（真机可见闪一下）。提前量换的是边界前
         * 至多 leadMs 的正文尾巴，引擎把 leadMs 控制在数百毫秒并按倍速
         * 缩放。leadMs=0 时与原行为一致（手动 seek 落入广告仍由此兜住）。</p>
         */
        public long nextTargetMs(HlsAdTimeline timeline, long positionMs, long leadMs) {
            if (timeline == null) return -1;
            for (Range range : timeline.ranges) {
                if (positionMs >= range.endMs) continue;
                if (positionMs < range.startMs - Math.max(0, leadMs)) return -1;
                return requested.add(range) ? range.endMs : -1;
            }
            return -1;
        }

        public void clear() {
            requested.clear();
        }
    }

    private static final class Segment {

        final String uri;
        final String resolvedUri;
        final long durationUs;
        final String byteRange;
        final boolean discontinuityBefore;
        /** 本分片标签块起始行（上一分片 URI 的下一行）与 URI 行，删段用。 */
        final int blockStartLine;
        final int uriLine;

        Segment(String uri, String resolvedUri, long durationUs, String byteRange,
                boolean discontinuityBefore, int blockStartLine, int uriLine) {
            this.uri = uri;
            this.resolvedUri = resolvedUri;
            this.durationUs = durationUs;
            this.byteRange = byteRange;
            this.discontinuityBefore = discontinuityBefore;
            this.blockStartLine = blockStartLine;
            this.uriLine = uriLine;
        }
    }

    private static final class Playlist {

        final List<Segment> segments;
        final long totalUs;
        final String[] lines;
        /** 非 null 表示含删段不安全标签，值为原因（key/byterange/map/pdt/cue/...）。 */
        final String deleteBail;

        Playlist(List<Segment> segments, long totalUs, String[] lines, String deleteBail) {
            this.segments = segments;
            this.totalUs = totalUs;
            this.lines = lines;
            this.deleteBail = deleteBail;
        }
    }
}
