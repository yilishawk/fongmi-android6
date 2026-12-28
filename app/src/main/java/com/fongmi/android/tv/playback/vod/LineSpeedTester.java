package com.fongmi.android.tv.playback.vod;

import android.text.TextUtils;

import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;

import org.json.JSONObject;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 线路组测速：抽每组第一集后台限量下载计时，算 bytes/sec。
 *
 * <p>m3u8 先取播放列表（master 取第一个 variant），再对首个分片限量下载；
 * 非 m3u8 直链直接限量下载。测速用独立请求 + Range 限量 + 短超时，
 * 失败静默标 0（显示 —），不阻塞播放。注意：首个分片与播放器将要请求的
 * 可能是同一个签名 URL，绝大多数 CDN 签名在有效期内可重复使用；
 * 若某源是一次性签名，测速可能消耗它——已用 Range 限量把影响降到最低，
 * 真机验证时留意该类源。</p>
 *
 * <p>集 id 不是直链媒体时一律先走壳子正常播放解析链路
 * {@link SiteApi#playerContentForSpeed} 拿到真实地址+请求头再测，
 * 不先要求 id 以 http 开头：集 id 可能根本不是 URL（如独播优选
 * DB|/CZ|/GZ|/JP| 前缀 token），也可能是 TeGou 的 parse_api|token、
 * DuBoKu 的播放页等，要爬虫 playerContent 解析后才是真实地址。
 * 解析并发限 2、结果缓存 10 分钟，避免重复打解析接口和打扰当前播放。
 * 解析失败/超时/仍需嗅探（needParse）直接标 —，不回退测原始 id：
 * 非 http 的 id 测不了，http 解析页测出的也不是线路速度。
 * 只有 http(s) 直链媒体（.m3u8/.mp4 等后缀）才跳过解析、保持原探针。</p>
 *
 * <p>回调在测速线程，调用方负责切主线程。{@link #cancel()} 取消在途请求
 * 并使后续回调失效（代次校验），换片/页面销毁时调用。</p>
 */
public class LineSpeedTester {

    private static final long TIMEOUT_MS = 5_000;
    private static final int MAX_BYTES = 512 * 1024;
    private static final int MAX_PLAYLIST_BYTES = 256 * 1024;
    private static final Pattern HEADER_SUFFIX = Pattern.compile("@(Headers|Cookie|Referer|User-Agent)=");

    private static final long RESOLVE_TIMEOUT_MS = 10_000;
    private static final long CACHE_TTL_MS = 10 * 60_000;
    private static final Semaphore RESOLVE_PERMITS = new Semaphore(2);
    private static final Map<String, Cached> CACHE = new ConcurrentHashMap<>();

    private record Cached(Target target, long at) {
    }

    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final Set<Call> calls = ConcurrentHashMap.newKeySet();
    private volatile int generation;

    /** 测一组线路；结果 bytes/sec，0 表示失败/超时/不可测。siteKey 用于解析链路。 */
    public void test(String siteKey, Flag flag, Consumer<Double> callback) {
        if (flag == null || flag.getEpisodes().isEmpty()) {
            if (callback != null) callback.accept(0d);
            return;
        }
        int gen = generation;
        String url = flag.getEpisodes().get(0).getUrl();
        executor.execute(() -> {
            double speed = measure(siteKey, flag.getFlag(), url);
            if (gen == generation && callback != null) callback.accept(speed);
        });
    }

    public void cancel() {
        generation++;
        for (Call call : calls) call.cancel();
        calls.clear();
    }

    private double measure(String siteKey, String name, String rawUrl) {
        long start = System.currentTimeMillis();
        try {
            if (TextUtils.isEmpty(rawUrl)) return fail(name, "empty-id", start);
            // 判断顺序：只有 http(s) 直链媒体才直测；其余（非 http 的
            // token 型集 id、解析页、无媒体后缀）一律先解析拿真实地址+头，
            // 不能先要求 http 开头，否则 token 型集 id 永远测不出。
            Target raw = Target.parse(rawUrl);
            Target target;
            if (raw != null && isDirectMedia(raw.url)) {
                target = raw;
            } else {
                target = resolve(siteKey, name, rawUrl);
                if (target == null) return fail(name, "resolve-miss", start);
            }
            String url = target.url;
            Map<String, String> headers = target.headers;
            if (isPlaylistUrl(url)) {
                url = firstSegment(url, headers);
                if (url == null) return fail(name, "no-segment", start);
            }
            long bytes = download(url, headers);
            long elapsed = Math.max(1, System.currentTimeMillis() - start);
            if (bytes <= 0) return fail(name, "empty", start);
            double speed = bytes * 1000.0 / elapsed;
            SpiderDebug.log("B6", "[B6] speed flag=%s %.2fMB/s bytes=%d elapsed=%dms", name, speed / 1048576.0, bytes, elapsed);
            return speed;
        } catch (Throwable e) {
            return fail(name, e.getClass().getSimpleName(), start);
        }
    }

    /** 直链媒体地址直接测，不走解析；其余（解析页/token/无后缀）先解析。 */
    private boolean isDirectMedia(String url) {
        String path = url.toLowerCase(Locale.ROOT);
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        return path.endsWith(".m3u8") || path.endsWith(".mp4") || path.endsWith(".mkv")
                || path.endsWith(".flv") || path.endsWith(".ts") || path.endsWith(".mpd")
                || path.endsWith(".avi") || path.endsWith(".mov") || path.endsWith(".webm");
    }

    /**
     * 走正常播放解析链路拿真实地址：限并发 2、10 分钟缓存、总耗时上限；
     * 解析失败/超时、结果仍 needParse（要 WebView 嗅探）或非 http 时
     * 返回 null，调用方直接标 —。
     */
    private Target resolve(String siteKey, String name, String rawUrl) {
        if (TextUtils.isEmpty(siteKey)) return null;
        String key = siteKey + "|" + name + "|" + rawUrl;
        Cached cached = CACHE.get(key);
        if (cached != null && System.currentTimeMillis() - cached.at() < CACHE_TTL_MS) return cached.target();
        boolean acquired = false;
        long start = System.currentTimeMillis();
        try {
            acquired = RESOLVE_PERMITS.tryAcquire(RESOLVE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (!acquired) return null;
            Result result = SiteApi.playerContentForSpeed(siteKey, name, rawUrl);
            long elapsed = System.currentTimeMillis() - start;
            if (elapsed > RESOLVE_TIMEOUT_MS) {
                SpiderDebug.log("B6", "[B6] speed flag=%s resolve timeout elapsed=%dms", name, elapsed);
                return null;
            }
            if (result == null || result.needParse() || result.isUseParse()) {
                SpiderDebug.log("B6", "[B6] speed flag=%s resolve need-parse elapsed=%dms", name, elapsed);
                return null;
            }
            Target target = Target.parse(result.getRealUrl());
            if (target == null) return null;
            Map<String, String> headers = new HashMap<>(target.headers);
            if (result.getHeader() != null) headers.putAll(result.getHeader());
            target = new Target(target.url, headers);
            if (CACHE.size() > 64) CACHE.clear();
            CACHE.put(key, new Cached(target, System.currentTimeMillis()));
            SpiderDebug.log("B6", "[B6] speed flag=%s resolved elapsed=%dms", name, elapsed);
            return target;
        } catch (Throwable e) {
            SpiderDebug.log("B6", "[B6] speed flag=%s resolve fail reason=%s", name, e.getClass().getSimpleName());
            return null;
        } finally {
            if (acquired) RESOLVE_PERMITS.release();
        }
    }

    private double fail(String name, String reason, long start) {
        SpiderDebug.log("B6", "[B6] speed flag=%s fail reason=%s elapsed=%dms", name, reason, System.currentTimeMillis() - start);
        return 0;
    }

    private boolean isPlaylistUrl(String url) {
        String path = url.toLowerCase(Locale.ROOT);
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        return path.endsWith(".m3u8");
    }

    /** 取播放列表首个分片绝对地址；master 列表先下钻一层 variant。失败返回 null。 */
    private String firstSegment(String playlistUrl, Map<String, String> headers) throws Exception {
        String body = fetchText(playlistUrl, headers);
        if (body == null || !body.contains("#EXTM3U")) return null;
        String variant = null;
        String segment = null;
        for (String line : body.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (body.contains("#EXT-X-STREAM-INF")) {
                variant = line;
                break;
            }
            segment = line;
            break;
        }
        if (variant != null) {
            String resolved = resolve(playlistUrl, variant);
            return resolved == null ? null : firstSegment(resolved, headers);
        }
        return segment == null ? null : resolve(playlistUrl, segment);
    }

    private String resolve(String base, String relative) {
        HttpUrl parsed = HttpUrl.parse(base);
        if (parsed == null) return null;
        HttpUrl resolved = parsed.resolve(relative);
        return resolved == null ? null : resolved.toString();
    }

    private String fetchText(String url, Map<String, String> headers) throws Exception {
        Request.Builder builder = new Request.Builder().url(url);
        headers.forEach(builder::header);
        Call call = client().newCall(builder.build());
        calls.add(call);
        try (Response response = call.execute()) {
            if (!response.isSuccessful() || response.body() == null) return null;
            try (InputStream in = response.body().byteStream()) {
                byte[] buffer = new byte[MAX_PLAYLIST_BYTES];
                int total = 0;
                int read;
                while (total < buffer.length && (read = in.read(buffer, total, buffer.length - total)) != -1) total += read;
                return new String(buffer, 0, total, "UTF-8");
            }
        } finally {
            calls.remove(call);
        }
    }

    /** 限量下载计时主体：Range 限量，读满上限或流结束即停，返回实际字节数。 */
    private long download(String url, Map<String, String> headers) throws Exception {
        Request.Builder builder = new Request.Builder().url(url).header("Range", "bytes=0-" + (MAX_BYTES - 1));
        headers.forEach(builder::header);
        Call call = client().newCall(builder.build());
        calls.add(call);
        try (Response response = call.execute()) {
            if (!response.isSuccessful() || response.body() == null) return 0;
            String type = response.header("Content-Type", "").toLowerCase(Locale.ROOT);
            // 解析页/HTML 不是媒体流，下载再快也不是线路速度，判失败。
            if (type.contains("text/html")) return 0;
            try (InputStream in = response.body().byteStream()) {
                byte[] buffer = new byte[32 * 1024];
                long total = 0;
                int read;
                while (total < MAX_BYTES && (read = in.read(buffer, 0, (int) Math.min(buffer.length, MAX_BYTES - total))) != -1) total += read;
                return total;
            }
        } finally {
            calls.remove(call);
        }
    }

    private OkHttpClient client() {
        return OkHttp.client(TIMEOUT_MS);
    }

    /** 集 URL 可能带 @Headers={...} / @Referer= / @Cookie= / @User-Agent= 后缀，拆出请求头。 */
    private record Target(String url, Map<String, String> headers) {

        static Target parse(String raw) {
            if (TextUtils.isEmpty(raw)) return null;
            String url = raw.trim();
            Map<String, String> headers = new HashMap<>();
            Matcher matcher = HEADER_SUFFIX.matcher(url);
            if (matcher.find()) {
                String suffix = url.substring(matcher.start());
                url = url.substring(0, matcher.start());
                parseSuffix(suffix, headers);
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) return null;
            return new Target(url, headers);
        }

        private static void parseSuffix(String suffix, Map<String, String> headers) {
            try {
                Matcher matcher = HEADER_SUFFIX.matcher(suffix);
                int start = -1;
                String key = null;
                while (true) {
                    boolean found = matcher.find();
                    if (start >= 0 && key != null) {
                        String value = suffix.substring(start, found ? matcher.start() : suffix.length());
                        put(headers, key, value);
                    }
                    if (!found) break;
                    key = matcher.group(1);
                    start = matcher.end();
                }
            } catch (Throwable ignored) {
            }
        }

        private static void put(Map<String, String> headers, String key, String value) throws Exception {
            if ("Headers".equals(key)) {
                JSONObject json = new JSONObject(value);
                Iterator<String> keys = json.keys();
                while (keys.hasNext()) {
                    String name = keys.next();
                    headers.put(name, json.optString(name));
                }
            } else {
                headers.put(key, value);
            }
        }
    }
}
