package com.fongmi.android.tv.player.mpv.hls;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * MPV「智能去广」的广告区间计划：只识别、不删片。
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
 * 不连续块识别（正文块分片数取众数，非众数的小块视为广告，最后一块保留）。</p>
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
     * 策略不参与；其余块以分片数的众数为正文块大小（平票取较大者，与
     * EXO 一致，误标的长正文块由 120 秒护栏兜底保留），明显小于众数的
     * 块视为广告。候选块还须满足：分片数不超过众数一半，或众数出现
     * 至少两次且候选块更小——避免把时长略有差异的正文块误判。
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

        // 众数只在非最后一块里取。
        Map<Integer, Integer> frequency = new HashMap<>();
        for (int i = 0; i < blocks.size() - 1; i++) {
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
        if (modeSize <= 0) return null;

        boolean[] ads = new boolean[playlist.segments.size()];
        boolean any = false;
        for (int i = 0; i < blocks.size() - 1; i++) {
            int[] block = blocks.get(i);
            int size = block[1];
            boolean candidate = size < modeSize && (size * 2 <= modeSize || modeFrequency >= 2);
            if (!candidate) continue;
            for (int j = block[0]; j < block[0] + size; j++) ads[j] = true;
            any = true;
        }
        return any ? ads : null;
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
        try {
            for (String raw : content.split("\\r?\\n")) {
                String line = raw.trim();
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
                    segments.add(new Segment(line, resolve(playlistUrl, line), durationUs, byteRange, discontinuity));
                    durationUs = -1;
                    byteRange = "";
                    discontinuity = false;
                }
            }
        } catch (IllegalArgumentException | ArithmeticException e) {
            return null;
        }
        if (!ended || durationUs >= 0 || segments.isEmpty()) return null;
        return new Playlist(segments, totalUs);
    }

    private static String resolve(String base, String uri) {
        if (base == null || uri.startsWith("http://") || uri.startsWith("https://")) return uri;
        try {
            return URI.create(base).resolve(uri).toString();
        } catch (Throwable e) {
            return uri;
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

        Segment(String uri, String resolvedUri, long durationUs, String byteRange, boolean discontinuityBefore) {
            this.uri = uri;
            this.resolvedUri = resolvedUri;
            this.durationUs = durationUs;
            this.byteRange = byteRange;
            this.discontinuityBefore = discontinuityBefore;
        }
    }

    private static final class Playlist {

        final List<Segment> segments;
        final long totalUs;

        Playlist(List<Segment> segments, long totalUs) {
            this.segments = segments;
            this.totalUs = totalUs;
        }
    }
}
