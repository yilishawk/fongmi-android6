package com.fongmi.android.tv.player.mpv.hls;

import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;

import com.fongmi.android.tv.setting.Setting;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.Request;
import okhttp3.ResponseBody;

/**
 * MPV 用的最小 HLS 代理：**playlist 重写 + 分片剥壳**。
 *
 * <p>为什么需要它：mpv 直接向源站取分片时，App 没有任何机会检查/改写响应体，
 * 而「假图片头」bug 恰恰要在**分片响应体**上做（见 {@link MpvHlsSegmentContentPolicy}）。
 * ⇒ 必须让分片请求经过本机。</p>
 *
 * <p>设计（刻意做小）：</p>
 * <ul>
 *   <li><b>一个端点</b>：{@code /p/<sid>[?u=<base64url>]}。
 *       不带 {@code u} ⇒ 取 session 里记的入口 m3u8；带 {@code u} ⇒ 取该上游 URL。</li>
 *   <li><b>响应自判</b>：Content-Type 含 {@code mpegurl}，或 body 以 {@code #EXTM3U} 开头
 *       ⇒ 当作 playlist，重写 URI 后返回；否则当作分片，走剥壳探测。</li>
 *   <li><b>流式</b>：分片只缓冲开头 {@link MpvHlsSegmentContentPolicy#IMAGE_PREFIX_SCAN_LIMIT} 字节用于判断，
 *       其余用 {@link SequenceInputStream} 直接接上，不整片读进内存。</li>
 *   <li><b>找不到壳就原样透传</b>（含 Range），不制造新故障面。</li>
 * </ul>
 *
 * <p>⚠ 与 a6 的差异：a6 的 {@code MpvHlsProxy} 有 2440 行（多码率变体、byterange、广告解析、统计）。
 * 本类只做最小可用：<b>不支持对带 Range 的请求剥壳</b> —— 那类请求一律原样透传
 * （剥壳会打乱字节偏移，强行做会把正确性搞坏）。</p>
 *
 * <p>智能去广（实验分支）：借鉴 EXO，转发 media playlist 前用
 * {@link HlsAdTimeline#deleteAds} 直接删掉广告分片，mpv 拿到的清单无广告段；
 * 删段放弃条件严格（加密/byterange/MAP/PDT/cue/多变体/独立 rendition 等），
 * 放弃时退回原清单 + {@link HlsAdTimeline#detect} 区间计划由引擎 seek 跳过。
 * 删段成功时会话计划置空，seek 跳过不再触发。开关关闭时原样转发。</p>
 *
 * <p>上游抓取与 EXO 共用同一套 OkHttp（{@code OkHttp.player()}）：入口 m3u8 跨域
 * 302 到最终域名、分片只在最终域名上存在这类源，EXO 能播而 MPV 播放失败，
 * 差别不在「跟没跟重定向」（旧实现已手动跟随并用最终 URL 做 base），而在
 * 抓取栈——旧实现用 {@code HttpURLConnection}，安卓 6 上它的 TLS/证书根库、
 * DNS、壳代理规则都与 EXO 的 OkHttp（trust-all、自定义 DNS、代理选择器、
 * 请求/响应拦截器）不同，最终域名握手或解析失败时代理只能回 500。
 * 改用同一客户端后，重定向、跨域请求头策略（OkHttp 跨域自动丢弃
 * Authorization，UA/Referer/Cookie 保留，与 EXO 一致）、超时都与 EXO 对齐；
 * 最终 URL 取 {@code response.request().url()}，仍作 playlist 重写 base。</p>
 *
 * <p>⚠ 回滚：删掉本类与 {@link MpvHlsSegmentContentPolicy}，并去掉
 * {@code MpvPlayerEngine.startInternal()} 里的代理挂载那一行（见该处注释）。</p>
 */
public final class MpvHlsProxy extends NanoHTTPD {

    private static final String TAG = "MpvHlsProxy";
    private static final String PATH_PREFIX = "/p/";
    private static final String PLAYLIST_MIME = "application/vnd.apple.mpegurl";
    private static final int PLAYLIST_MAX_BYTES = 1024 * 1024;

    private static volatile MpvHlsProxy instance;

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    private MpvHlsProxy() {
        super("127.0.0.1", 0);
    }

    /**
     * 建一个会话并返回可供 mpv 播放的代理 URL。
     *
     * @param url     原始 m3u8 地址
     * @param headers 原始请求头（UA / Referer / Cookie…），会透传给上游
     * @return 代理 URL；任何异常都返回 {@code null}（调用方据此走直连，绝不影响播放）
     */
    public static String proxy(String url, Map<String, String> headers) {
        if (TextUtils.isEmpty(url)) return null;
        try {
            MpvHlsProxy server = instance();
            String id = UUID.randomUUID().toString().replace("-", "");
            server.sessions.put(id, new Session(url, headers == null ? new HashMap<>() : new HashMap<>(headers)));
            String proxyUrl = server.baseUrl() + PATH_PREFIX + id;
            Log.i(TAG, "session opened id=" + id + " url=" + redact(url));
            return proxyUrl;
        } catch (Throwable e) {
            Log.w(TAG, "proxy unavailable, fallback to direct url", e);
            return null;
        }
    }

    /** 会话结束（播放器释放时调用）。 */
    public static void release(String sessionId) {
        MpvHlsProxy server = instance;
        if (server != null && sessionId != null) server.sessions.remove(sessionId);
    }

    /**
     * 取会话当前生效的去广计划；无计划/不确定时返回 {@link HlsAdTimeline#NONE}。
     *
     * <p>入口就是 media playlist 时用其直接计划；入口是主清单时，mpv 实际取到的
     * 视频变体清单各自有计划——无法确定当前变体时，只有所有已取到变体的切点
     * 完全一致才采用，不一致就保守放弃，绝不拿另一路清单的区间去跳。</p>
     */
    public static HlsAdTimeline adTimeline(String sessionId) {
        MpvHlsProxy server = instance;
        if (server == null || sessionId == null) return HlsAdTimeline.NONE;
        Session session = server.sessions.get(sessionId);
        if (session == null) return HlsAdTimeline.NONE;
        synchronized (session) {
            if (session.directTimeline != null) return session.directTimeline;
            HlsAdTimeline candidate = null;
            for (HlsAdTimeline timeline : session.variantTimelines.values()) {
                if (candidate == null) candidate = timeline;
                else if (!candidate.sameCuts(timeline)) return HlsAdTimeline.NONE;
            }
            return candidate == null ? HlsAdTimeline.NONE : candidate;
        }
    }

    /**
     * 本会话已删掉的插播块数；0 = 没删段（seek 跳过兜底/开关关闭/无广告）。
     * 引擎据此在播放就绪时提示一次；会话与播放实例一一对应，拿不到就返回 0 不弹。
     */
    public static int deletedBlocks(String sessionId) {
        MpvHlsProxy server = instance;
        if (server == null || sessionId == null) return 0;
        Session session = server.sessions.get(sessionId);
        if (session == null) return 0;
        synchronized (session) {
            return session.deletedBlocks;
        }
    }

    /** 从代理 URL 里取回 session id（给调用方做释放用）。 */
    public static String sessionIdOf(String proxyUrl) {
        if (proxyUrl == null) return null;
        int index = proxyUrl.indexOf(PATH_PREFIX);
        if (index < 0) return null;
        return proxyUrl.substring(index + PATH_PREFIX.length());
    }

    /** 这个 URL 是不是本代理发出的（防止二次挂载套娃）。 */
    public static boolean isProxyUrl(String url) {
        return url != null && url.startsWith("http://127.0.0.1:") && url.indexOf(PATH_PREFIX) > 0;
    }

    private static synchronized MpvHlsProxy instance() throws IOException {
        if (instance == null) {
            MpvHlsProxy server = new MpvHlsProxy();
            server.start(SOCKET_READ_TIMEOUT, false);
            instance = server;
            Log.i(TAG, "started on port " + server.getListeningPort());
        }
        return instance;
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + getListeningPort();
    }

    // ------------------------------------------------------------------ serve

    @Override
    public Response serve(IHTTPSession httpSession) {
        String uri = httpSession.getUri();
        if (uri == null || !uri.startsWith(PATH_PREFIX)) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "not found");
        }
        String id = uri.substring(PATH_PREFIX.length());
        Session session = sessions.get(id);
        if (session == null) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "expired session");
        }
        String target = decodeTarget(httpSession.getParms().get("u"));
        if (target == null) target = session.url;
        if (TextUtils.isEmpty(target)) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "no target");
        }
        try {
            return handle(id, session, target, httpSession.getHeaders(),
                    httpSession.getMethod() == Method.HEAD);
        } catch (Throwable e) {
            // 异常类型要进日志：TLS 握手、DNS、超时在真机上只能靠这一行区分。
            Log.w(TAG, "serve failed " + e.getClass().getSimpleName() + ": " + e.getMessage()
                    + " url=" + redact(target), e);
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "proxy error");
        }
    }

    private Response handle(String id, Session session, String target,
                            Map<String, String> clientHeaders, boolean head) throws IOException {
        String range = clientHeaders == null ? null : clientHeaders.get("range");
        boolean ranged = !TextUtils.isEmpty(range);
        OpenResult opened = open(target, session.headers, range);
        okhttp3.Response upstream = opened.response;
        try {
            // ⭐ playlist 重写必须用**重定向后的最终 URL** 做 base：m3u8 里多是相对路径
            // （如 /redirect/xxx.ts），源站入口 m3u8 若 302 到另一个域名，用原始 URL 解析会
            // 拼回原域名并 404。OkHttp 自动跟随重定向，最终 URL 在 request 里。
            String finalUrl = opened.url;
            int code = upstream.code();
            String contentType = upstream.header("Content-Type");
            // 带 Range 取到 206 的 playlist 是截断的清单，重写出来必然坏；
            // 清单不该按 Range 取，丢掉 Range 重新取全文（分片的 Range 不受影响）。
            if (ranged && code == 206 && isPlaylistMime(contentType)) {
                Log.i(TAG, "playlist ranged 206, refetch without range url=" + redact(finalUrl));
                upstream.close();
                opened = open(target, session.headers, null);
                upstream = opened.response;
                finalUrl = opened.url;
                code = upstream.code();
                contentType = upstream.header("Content-Type");
                ranged = false;
            }
            if (code >= 400) {
                Log.w(TAG, "upstream " + code + " url=" + redact(finalUrl)
                        + (ranged ? " range=" + range : "") + (head ? " head" : ""));
                upstream.close();
                return newFixedLengthResponse(toStatus(code), MIME_PLAINTEXT, "upstream " + code);
            }
            ResponseBody body = upstream.body();
            long contentLength = body == null ? -1 : body.contentLength();
            String contentEncoding = upstream.header("Content-Encoding");
            boolean entry = target.equals(session.url);

            // ---- playlist：Content-Type 优先 ----
            if (isPlaylistMime(contentType)) {
                String text = readPlaylist(body, contentEncoding);
                upstream.close();
                return playlistResponse(session, target, finalUrl, text, id, entry, head);
            }

            // ---- HEAD（非清单）：只回响应头，不下载分片体 ----
            // 上游仍按 GET 打开（不少源站对 HEAD 回 405），拿到头就关连接；
            // Content-Length/Content-Range 按上游原样回，body 为空。
            if (head) {
                Response response = emptyResponse(toStatus(code), mimeOf(contentType), contentLength);
                copyRangeHeaders(response, upstream, range, contentLength);
                copyHeader(response, upstream, "Content-Encoding");
                upstream.close();
                return response;
            }

            if (body == null) {
                upstream.close();
                return emptyResponse(toStatus(code), mimeOf(contentType), 0);
            }
            InputStream stream = new ClosingInputStream(body.byteStream(), upstream);

            // ---- 读开头：既用于 playlist 兜底判断，也用于剥壳探测 ----
            byte[] prefix = readPrefix(stream, MpvHlsSegmentContentPolicy.IMAGE_PREFIX_SCAN_LIMIT);
            String headText = new String(prefix, StandardCharsets.UTF_8);

            // ---- playlist 兜底：上游 Content-Type 报错时靠内容认 ----
            if (looksLikePlaylist(headText)) {
                String text = headText + readAll(stream, PLAYLIST_MAX_BYTES);
                upstream.close();
                return playlistResponse(session, target, finalUrl, text, id, entry, false);
            }

            // ---- 带 Range 的分片：原样透传（剥壳会打乱偏移） ----
            // 206 必须带 Content-Range 回给 ffmpeg，缺了它会判定响应无效；
            // 上游没给就按请求 Range 合成。Content-Length 已知时定长回，
            // 不再一律 chunked。
            if (ranged) {
                InputStream rangedBody = new SequenceInputStream(new ByteArrayInputStream(prefix), stream);
                Response response = contentLength >= 0
                        ? newFixedLengthResponse(toStatus(code), mimeOf(contentType), rangedBody, contentLength)
                        : newChunkedResponse(toStatus(code), mimeOf(contentType), rangedBody);
                copyRangeHeaders(response, upstream, range, contentLength);
                copyHeader(response, upstream, "Content-Encoding");
                return response;
            }

            // ---- 分片：探测假图片头（压缩体上探测不到壳，自然落到透传） ----
            int stripOffset = TextUtils.isEmpty(contentEncoding)
                    ? MpvHlsSegmentContentPolicy.findTransportStreamOffset(prefix, prefix.length) : 0;
            if (stripOffset > 0 && stripOffset < prefix.length) {
                // ⭐ 验收日志（清单 §五）：strip image prefix offset=54 prefixBytes=54 kind=bmp
                Log.i(TAG, String.format(Locale.US,
                        "strip image prefix offset=%d prefixBytes=%d kind=%s url=%s",
                        stripOffset, prefix.length,
                        MpvHlsSegmentContentPolicy.imagePrefixKind(prefix, prefix.length), redact(finalUrl)));
                long stripped = MpvHlsSegmentContentPolicy.strippedContentLength(contentLength, stripOffset);
                InputStream strippedBody = new SequenceInputStream(
                        new ByteArrayInputStream(prefix, stripOffset, prefix.length - stripOffset), stream);
                if (stripped > 0) return newFixedLengthResponse(Response.Status.OK, mimeOf(contentType), strippedBody, stripped);
                return newChunkedResponse(Response.Status.OK, mimeOf(contentType), strippedBody);
            }

            // 没找到壳（或本来就是干净 TS）⇒ 原样透传，编码/Range 能力头一并转发
            InputStream plainBody = new SequenceInputStream(new ByteArrayInputStream(prefix), stream);
            Response response = contentLength > 0
                    ? newFixedLengthResponse(toStatus(code), mimeOf(contentType), plainBody, contentLength)
                    : newChunkedResponse(toStatus(code), mimeOf(contentType), plainBody);
            copyHeader(response, upstream, "Accept-Ranges");
            copyHeader(response, upstream, "Content-Encoding");
            return response;
        } catch (IOException | RuntimeException e) {
            upstream.close();
            throw e;
        }
    }

    /** 读 playlist 全文；上游无视 identity 硬回 gzip 时解开再重写。 */
    private String readPlaylist(ResponseBody body, String contentEncoding) throws IOException {
        if (body == null) return "";
        InputStream stream = body.byteStream();
        if ("gzip".equalsIgnoreCase(contentEncoding)) stream = new GZIPInputStream(stream);
        return readAll(stream, PLAYLIST_MAX_BYTES);
    }

    /** HEAD 用的空 body 响应：长度按上游声明（未知则 chunked 空体）。 */
    private Response emptyResponse(Response.Status status, String mime, long contentLength) {
        if (contentLength >= 0) {
            return newFixedLengthResponse(status, mime, new ByteArrayInputStream(new byte[0]), contentLength);
        }
        return newChunkedResponse(status, mime, new ByteArrayInputStream(new byte[0]));
    }

    private void copyHeader(Response response, okhttp3.Response upstream, String name) {
        String value = upstream.header(name);
        if (!TextUtils.isEmpty(value)) response.addHeader(name, value);
    }

    /**
     * 转发 Range 相关响应头。206 缺 Content-Range 时按请求合成
     * （{@code bytes start-end/*}），否则 ffmpeg 会把 206 当无效响应。
     */
    private void copyRangeHeaders(Response response, okhttp3.Response upstream, String range, long contentLength) {
        String contentRange = upstream.header("Content-Range");
        if (TextUtils.isEmpty(contentRange) && upstream.code() == 206) {
            contentRange = synthesizeContentRange(range, contentLength);
        }
        if (!TextUtils.isEmpty(contentRange)) response.addHeader("Content-Range", contentRange);
        String acceptRanges = upstream.header("Accept-Ranges");
        if (TextUtils.isEmpty(acceptRanges) && upstream.code() == 206) acceptRanges = "bytes";
        if (!TextUtils.isEmpty(acceptRanges)) response.addHeader("Accept-Ranges", acceptRanges);
    }

    /** 把 {@code Range: bytes=a-b} 合成 {@code Content-Range: bytes a-b/*}；解析不了返回 null。 */
    private static String synthesizeContentRange(String range, long contentLength) {
        if (TextUtils.isEmpty(range)) return null;
        String value = range.trim().toLowerCase(Locale.US);
        if (!value.startsWith("bytes=")) return null;
        String spec = value.substring("bytes=".length()).trim();
        int dash = spec.indexOf('-');
        if (dash <= 0 || spec.indexOf(',') >= 0) return null;
        String start = spec.substring(0, dash).trim();
        String end = spec.substring(dash + 1).trim();
        if (!isDigits(start) || (!end.isEmpty() && !isDigits(end))) return null;
        if (end.isEmpty()) {
            // 开放区间：用实际回的字节数算末尾，算不出就不合成（不回非法头）
            if (contentLength <= 0) return null;
            try {
                end = String.valueOf(Long.parseLong(start) + contentLength - 1);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return "bytes " + start + "-" + end + "/*";
    }

    private static boolean isDigits(String text) {
        if (text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) if (!Character.isDigit(text.charAt(i))) return false;
        return true;
    }

    private Response playlistResponse(Session session, String target, String playlistUrl,
                                      String text, String id, boolean entry, boolean head) {
        String effective = analyzeAdblock(session, target, playlistUrl, text, entry);
        String rewritten = rewritePlaylist(playlistUrl, effective, id);
        byte[] bytes = rewritten.getBytes(StandardCharsets.UTF_8);
        Log.i(TAG, "playlist rewritten bytes=" + text.length() + " -> " + bytes.length
                + " url=" + redact(playlistUrl));
        InputStream body = head ? new ByteArrayInputStream(new byte[0]) : new ByteArrayInputStream(bytes);
        return newFixedLengthResponse(Response.Status.OK, PLAYLIST_MIME, body, bytes.length);
    }

    // ------------------------------------------------------------------ 智能去广计划

    /**
     * 记录去广计划：主清单只登记变体/独立 rendition 的地址，media playlist
     * 才做广告识别。独立音频/字幕/I-frame 清单不得覆盖视频计划；主清单已见
     * 而地址又不在变体表里的 media playlist 来源不明，同样不采信。
     * 任何异常静默放弃计划，不影响清单重写与播放。
     */
    private String analyzeAdblock(Session session, String target, String playlistUrl, String text, boolean entry) {
        try {
            if (!looksLikePlaylist(text)) return text;
            synchronized (session) {
                if (text.contains("#EXT-X-STREAM-INF:")) {
                    session.masterSeen = true;
                    boolean variantNext = false;
                    for (String raw : text.split("\n", -1)) {
                        String line = raw.trim();
                        if (line.startsWith("#EXT-X-STREAM-INF:")) {
                            variantNext = true;
                        } else if (line.startsWith("#EXT-X-MEDIA:") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF:")) {
                            String uri = uriAttribute(line);
                            if (uri != null) session.renditionUrls.add(resolve(playlistUrl, uri));
                            variantNext = false;
                        } else if (variantNext && !line.isEmpty() && !line.startsWith("#")) {
                            session.declaredVariants.add(resolve(playlistUrl, line));
                            variantNext = false;
                        }
                    }
                    return text;
                }
                // 身份按「请求地址或重定向后最终地址」任一命中算：主清单登记的是
                // 请求地址，变体清单本身再 302 时最终地址对不上，只认最终地址会
                // 把计划误丢（只影响去广，不影响播放，但没必要丢）。
                if (session.renditionUrls.contains(target) || session.renditionUrls.contains(playlistUrl)) return text;
                boolean declaredVariant = session.declaredVariants.contains(target)
                        || session.declaredVariants.contains(playlistUrl);
                if (!declaredVariant && !entry && session.masterSeen) return text;
                if (!Setting.isAdblock()) {
                    // 开关关闭：原样转发、不删段，计划置空不跳过。
                    if (declaredVariant) session.variantTimelines.put(target, HlsAdTimeline.NONE);
                    else session.directTimeline = HlsAdTimeline.NONE;
                    return text;
                }
                // 删段放弃：独立 rendition 存在（音轨/字幕不会同步删段，时长对不上）
                // 或主清单多变体（切点一致性在转发单个变体时无从证明）。
                String deleteBail = null;
                if (!session.renditionUrls.isEmpty()) deleteBail = "renditions";
                else if (session.declaredVariants.size() > 1) deleteBail = "multi-variant";
                if (deleteBail == null) {
                    HlsAdTimeline.DeleteResult result = HlsAdTimeline.deleteAds(text, playlistUrl);
                    if (result.deleted()) {
                        // 记录删段块数供引擎提示；清单重取结果一致，取最大值防抖动。
                        session.deletedBlocks = Math.max(session.deletedBlocks, result.deletedBlocks);
                        if (declaredVariant) session.variantTimelines.put(target, HlsAdTimeline.NONE);
                        else session.directTimeline = HlsAdTimeline.NONE;
                        adblockLog("adblock delete segments=" + result.deletedSegments
                                + " deletedMs=" + result.deletedMs + " method=" + result.method
                                + " url=" + redact(playlistUrl));
                        return result.text;
                    }
                    deleteBail = result.bailReason;
                }
                HlsAdTimeline timeline = HlsAdTimeline.detect(text, playlistUrl);
                if (declaredVariant) session.variantTimelines.put(target, timeline);
                else session.directTimeline = timeline;
                if (!timeline.isEmpty()) {
                    adblockLog("adblock delete bail=" + deleteBail + " fallback=seek-skip ranges="
                            + timeline.rangeCount() + " cuts=" + timeline.describe()
                            + " reason=" + timeline.reason() + " url=" + redact(playlistUrl));
                }
                return text;
            }
        } catch (Throwable e) {
            Log.w(TAG, "adblock analyze failed, keep original playback", e);
            return text;
        }
    }

    /** 去广决策日志：Logcat + SpiderDebug（真机 debug 日志可核对删段/放弃原因）。 */
    private static void adblockLog(String message) {
        Log.i(TAG, message);
        if (SpiderDebug.isEnabled()) SpiderDebug.log(TAG, message);
    }

    /** 取标签里的 {@code URI="..."} 属性值；没有返回 null。 */
    private static String uriAttribute(String line) {
        int index = line.indexOf("URI=\"");
        if (index < 0) return null;
        int start = index + 5;
        int end = line.indexOf('"', start);
        return end < 0 ? null : line.substring(start, end);
    }

    // ------------------------------------------------------------------ upstream

    /**
     * 用与 EXO 相同的 OkHttp 客户端（{@code OkHttp.player()}）取上游，
     * 自动跟随重定向，返回最终响应与最终 URL。
     *
     * <p>为什么不用 {@code HttpURLConnection} 手动跟：重定向本身旧实现已经跟了、
     * base 也用了最终 URL，真机仍失败说明缺口在抓取栈——安卓 6 上
     * HttpURLConnection 的 TLS/根证书、系统 DNS 与 EXO 的 OkHttp
     * （trust-all、自定义 DNS/DoH、壳代理选择器、auth 拦截器）都不一致，
     * 跨域 302 到的最终域名在代理这侧握手/解析失败就只能回 500，
     * 而 EXO 同源正常。共用同一客户端后这些差异全部消失，超时也与 EXO 对齐。</p>
     *
     * <p>跨域请求头策略与 EXO 完全一致（同一客户端自动处理）：OkHttp 跨域
     * 自动丢弃 {@code Authorization} 防凭据泄漏到新域名，UA/Referer/Cookie
     * 保留——不少源站靠 Referer/UA 防盗链，丢了反而 403。</p>
     */
    private OpenResult open(String target, Map<String, String> headers, String range) throws IOException {
        Request.Builder builder = new Request.Builder().url(target);
        // ⚠ 不要 gzip：解压后长度对不上，剥壳的 Content-Length 修正会算错。
        // 手动设 Accept-Encoding 后 OkHttp 不做透明 gzip，语义与旧实现一致。
        builder.header("Accept-Encoding", "identity");
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String key = entry.getKey();
            if (key == null || entry.getValue() == null) continue;
            // 逐请求头 / 由本方法自己管的，不能照搬
            if (key.equalsIgnoreCase("Range") || key.equalsIgnoreCase("Host")
                    || key.equalsIgnoreCase("Accept-Encoding") || key.equalsIgnoreCase("Connection")
                    || key.equalsIgnoreCase("Content-Length")) continue;
            try {
                builder.header(key, entry.getValue());
            } catch (IllegalArgumentException ignored) {
                // 爬虫给的非法头名/头值跳过即可，不能因此整源播放失败
            }
        }
        if (!TextUtils.isEmpty(range)) builder.header("Range", range);
        okhttp3.Response response = OkHttp.player().newCall(builder.build()).execute();
        String finalUrl = response.request().url().toString();
        logRedirectChain(response, finalUrl);
        return new OpenResult(response, finalUrl);
    }

    /** 有重定向时记一行：跳数、每跳状态码、最终域名（不打完整 token 路径）。 */
    private void logRedirectChain(okhttp3.Response response, String finalUrl) {
        StringBuilder codes = new StringBuilder();
        int hops = 0;
        for (okhttp3.Response prior = response.priorResponse(); prior != null; prior = prior.priorResponse()) {
            if (hops > 0) codes.insert(0, ',');
            codes.insert(0, prior.code());
            hops++;
        }
        if (hops == 0) return;
        Log.i(TAG, "redirect hops=" + hops + " codes=" + codes + " final=" + redact(finalUrl));
    }

    /** 日志用 URL 脱敏：只留 scheme/域名/扩展名，token 路径不进日志。 */
    private static String redact(String url) {
        if (TextUtils.isEmpty(url)) return String.valueOf(url);
        try {
            URI uri = URI.create(url);
            String path = uri.getPath() == null ? "" : uri.getPath();
            int dot = path.lastIndexOf('.');
            int slash = path.lastIndexOf('/');
            String ext = dot > slash ? path.substring(dot) : "";
            if (uri.getHost() == null) return "<url>";
            return uri.getScheme() + "://" + uri.getHost() + "/..." + ext;
        } catch (Throwable e) {
            return "<url>";
        }
    }

    private static boolean isPlaylistMime(String contentType) {
        if (contentType == null) return false;
        String mime = contentType.toLowerCase(Locale.US);
        return mime.contains("mpegurl") || mime.contains("m3u8");
    }

    private static boolean looksLikePlaylist(String text) {
        return text != null && text.startsWith("#EXTM3U");
    }

    // ------------------------------------------------------------------ rewrite

    private String rewritePlaylist(String playlistUrl, String text, String id) {
        if (!looksLikePlaylist(text)) return text;
        StringBuilder out = new StringBuilder(text.length() + 256);
        for (String line : text.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                out.append(line).append('\n');
            } else if (trimmed.startsWith("#")) {
                out.append(rewriteTag(playlistUrl, line, id)).append('\n');
            } else {
                out.append(itemUrl(id, resolve(playlistUrl, trimmed))).append('\n');
            }
        }
        return out.toString();
    }

    /** 处理标签里的 {@code URI="..."}（EXT-X-KEY / EXT-X-MAP / EXT-X-MEDIA / EXT-X-PART…）。 */
    private String rewriteTag(String playlistUrl, String line, String id) {
        int index = line.indexOf("URI=\"");
        if (index < 0) return line;
        int start = index + 5;
        int end = line.indexOf('"', start);
        if (end < 0) return line;
        String resolved = resolve(playlistUrl, line.substring(start, end));
        return line.substring(0, start) + itemUrl(id, resolved) + line.substring(end);
    }

    private String itemUrl(String id, String url) {
        String encoded = Base64.encodeToString(url.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        return baseUrl() + PATH_PREFIX + id + "?u=" + encoded;
    }

    private static String decodeTarget(String encoded) {
        if (TextUtils.isEmpty(encoded)) return null;
        try {
            byte[] raw = Base64.decode(encoded, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
            return new String(raw, StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return null;
        }
    }

    private static String resolve(String base, String uri) {
        if (TextUtils.isEmpty(uri)) return uri;
        String lower = uri.toLowerCase(Locale.US);
        if (lower.startsWith("http://") || lower.startsWith("https://")) return uri;
        try {
            return URI.create(base).resolve(uri).toString();
        } catch (Throwable e) {
            return uri;
        }
    }

    // ------------------------------------------------------------------ io

    private static byte[] readPrefix(InputStream stream, int limit) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(Math.min(limit, 8192));
        byte[] chunk = new byte[4096];
        while (buffer.size() < limit) {
            int want = Math.min(chunk.length, limit - buffer.size());
            int read = stream.read(chunk, 0, want);
            if (read <= 0) break;
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }

    private static String readAll(InputStream stream, int limit) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(8192);
        byte[] chunk = new byte[4096];
        while (buffer.size() < limit) {
            int read = stream.read(chunk, 0, Math.min(chunk.length, limit - buffer.size()));
            if (read <= 0) break;
            buffer.write(chunk, 0, read);
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String mimeOf(String contentType) {
        if (TextUtils.isEmpty(contentType)) return "application/octet-stream";
        int index = contentType.indexOf(';');
        return index < 0 ? contentType : contentType.substring(0, index).trim();
    }

    private static Response.Status toStatus(int code) {
        Response.Status status = Response.Status.lookup(code);
        return status == null ? Response.Status.OK : status;
    }

    /** {@link #open} 的结果：最终响应 + 重定向后的最终 URL（playlist 重写的 base）。 */
    private static final class OpenResult {

        final okhttp3.Response response;
        final String url;

        OpenResult(okhttp3.Response response, String url) {
            this.response = response;
            this.url = url;
        }
    }

    /**
     * 流关闭时连带关 OkHttp 响应：NanoHTTPD 发送完/客户端断开会关数据流，
     * 借此释放连接回连接池；不关会把连接一直占着，切源多了就耗尽。
     */
    private static final class ClosingInputStream extends FilterInputStream {

        private final okhttp3.Response response;

        ClosingInputStream(InputStream stream, okhttp3.Response response) {
            super(stream);
            this.response = response;
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                response.close();
            }
        }
    }

    private static final class Session {

        final String url;
        final Map<String, String> headers;
        // 去广计划（访问须 synchronized(this)，代理在多线程 serve）：
        final Set<String> declaredVariants = new HashSet<>();
        final Set<String> renditionUrls = new HashSet<>();
        final Map<String, HlsAdTimeline> variantTimelines = new HashMap<>();
        HlsAdTimeline directTimeline;
        boolean masterSeen;
        /** 已删插播块数（访问须 synchronized(this)）。 */
        int deletedBlocks;

        Session(String url, Map<String, String> headers) {
            this.url = url;
            this.headers = headers;
        }
    }
}
