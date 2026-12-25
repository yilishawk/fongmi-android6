package com.fongmi.android.tv.api.config;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.Decoder;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.event.ConfigEvent;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.Task;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.bean.Header;
import com.github.catvod.bean.Proxy;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.InterruptedIOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 配置加载基类。Vod/Live 通过 cacheable() opt-in 本地配置缓存
 * （见 ConfigCache，存 filesDir/config/，清缓存不清配置）：
 * <ul>
 * <li>load：有缓存先解析缓存秒开，后台静默拉订阅比对 hash，
 *     有变化只写缓存并 toast「配置有更新，下次启动生效」，不打扰观影、不自动重载；
 *     无缓存走原网络拉取，成功写缓存；缓存解析失败回退网络拉取。</li>
 * <li>update：手动强制拉订阅，hash 相同回 RESULT_LATEST；
 *     不同写缓存并立即重新解析生效；拉取失败保留当前已加载配置不清空。
 *     无论配置是否变化，手动更新都强制重下 spider jar 并重载（无 md5 的
 *     jar URL 配置内容不变时靠这条生效）；后台比对不强制。</li>
 * </ul>
 * Wall（壁纸图片）不参与缓存，走原 load(Config) 路径。
 */
public abstract class BaseConfig {

    public static final int VOD = 0;
    public static final int LIVE = 1;
    public static final int WALL = 2;

    /** update(Callback) 通过 success(String) 回报的结果。 */
    public static final String RESULT_LATEST = "latest";
    public static final String RESULT_UPDATED = "updated";

    protected enum Mode {LOAD, UPDATE}

    /** 后台比对每进程每配置（type+URL）只跑一次。 */
    private static final Set<String> CHECKED = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private final AtomicInteger taskId = new AtomicInteger(0);
    /** 已解析生效的配置 hash，按 ConfigCache.key 记（depot 外层/内层各一份）。 */
    private final Map<String, String> loadedHashes = new ConcurrentHashMap<>();

    protected boolean sync;
    protected volatile Config config;
    private volatile boolean loaded;
    private volatile Future<?> future;

    protected abstract String getTag();

    protected abstract Config defaultConfig();

    protected abstract void load(Config config) throws Throwable;

    protected abstract boolean isLoaded();

    /** 是否参与本地配置缓存（Vod/Live 为 true，Wall 为 false）。 */
    protected boolean cacheable() {
        return false;
    }

    /** 缓存分文件用的 type（VOD/LIVE），cacheable 时必须给出。 */
    protected int cacheType() {
        return -1;
    }

    /** 重新解析前清空已加载状态（子类 clear()），只在拉取+校验成功后调用。 */
    protected void clearConfig() {
    }

    /** 该文本是否为 depot（urls 形式），depot 的内层配置各自走 loadOrUpdate 缓存。 */
    protected boolean isDepot(String json) {
        return false;
    }

    /** 拉取后、清空/写缓存前的基本校验（msg、结构），失败抛异常且不触碰旧配置与旧缓存。 */
    protected void validate(String json) throws Throwable {
    }

    /**
     * 解析已取得的配置文本（缓存或网络）。depot 时递归 loadOrUpdate 内层并返回其结果，
     * 普通配置返回 RESULT_UPDATED。
     */
    protected String parse(Config config, String json, Mode mode) throws Throwable {
        throw new UnsupportedOperationException(getTag());
    }

    /** 网络拉取并解码订阅文本（原 Vod/Live 的 Decoder.getJson 路径）。 */
    protected String fetch(Config config) throws Throwable {
        return fetch(config, false);
    }

    /**
     * fresh=true（手动更新/后台比对，depot 内层随 Mode 递归同样 fresh）：
     * http(s) 订阅加 cache-buster 参数并带 Cache-Control: no-cache，绕 gh 代理/CDN
     * 对原样 URL 的缓存。壳子 OkHttp 本身未设 HTTP cache（getBuilder 无 cache()），
     * 拉到旧配置只可能来自中间层。本地文件/assets/proxy 等非 http(s) 原样走
     * convert，不拼参数、不加头。缓存 key/hash 仍按原订阅 URL，buster 不进 ConfigCache。
     */
    protected String fetch(Config config, boolean fresh) throws Throwable {
        String url = config.getUrl();
        if (!fresh || !isHttp(url)) return Decoder.getJson(UrlUtil.convert(url), getTag());
        return Decoder.getJson(cacheBuster(url), getTag(), true);
    }

    private static boolean isHttp(String url) {
        String scheme = UrlUtil.scheme(url);
        return "http".equals(scheme) || "https".equals(scheme);
    }

    /**
     * 给订阅 URL 拼 _t=&lt;毫秒&gt;：已有 query 用 &amp; 续接，fragment 保持在最后，
     * 已有 _t 先剔除再拼（避免服务端取第一个旧值）。query 里嵌着完整 URL
     * （?https://... 代理形式）时续接会改掉被代理地址，跳过 buster、只靠 no-cache 头。
     */
    static String cacheBuster(String url) {
        int fragment = url.indexOf('#');
        String base = fragment == -1 ? url : url.substring(0, fragment);
        String suffix = fragment == -1 ? "" : url.substring(fragment);
        int query = base.indexOf('?');
        if (query != -1 && base.substring(query + 1).contains("://")) return url;
        StringBuilder result = new StringBuilder();
        if (query == -1) {
            result.append(base).append('?');
        } else {
            result.append(base, 0, query + 1);
            for (String param : base.substring(query + 1).split("&")) {
                if (param.isEmpty() || param.equals("_t") || param.startsWith("_t=")) continue;
                result.append(param).append('&');
            }
        }
        return result.append("_t=").append(System.currentTimeMillis()).append(suffix).toString();
    }

    /** 子类 clear() 时调用：标记当前已加载状态失效。 */
    protected final void resetLoaded() {
        loaded = false;
    }

    public boolean isSync() {
        return sync;
    }

    /** 当前配置的缓存文件时间（设置页「上次更新时间」），无缓存返回 0。 */
    public long lastUpdateTime() {
        if (!cacheable()) return 0;
        Config current = getConfig();
        return ConfigCache.lastUpdateTime(cacheType(), current.getUrl());
    }

    public synchronized void ensureLoaded() {
        try {
            if (isLoaded()) return;
            if (config == null) config = defaultConfig();
            Server.get().start();
            load(config);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    protected void postEvent() {
        ConfigEvent.common();
    }

    public boolean needSync(String url) {
        return sync || config == null || TextUtils.isEmpty(config.getUrl()) || url.equals(config.getUrl());
    }

    public Config getConfig() {
        return config == null ? defaultConfig() : config;
    }

    protected void setHeaders(List<Header> headers) {
        OkHttp.responseInterceptor().addAll(headers);
    }

    protected void setProxy(List<Proxy> proxy) {
        OkHttp.selector().addAll(proxy);
    }

    protected void setHosts(List<String> hosts) {
        OkHttp.dns().addAll(hosts);
    }

    public void load(Callback callback) {
        int id = taskId.incrementAndGet();
        if (future != null && !future.isDone()) future.cancel(true);
        future = Task.submit(() -> loadConfig(id, config, callback));
        callback.start();
    }

    protected void loadConfig(int id, Config config, Callback callback) {
        try {
            Server.get().start();
            OkHttp.cancel(getTag());
            load(config);
            if (taskId.get() != id) return;
            if (config.equals(this.config)) config.update();
            App.post(() -> Notify.show(config.getNotice()));
            App.post(callback::success);
        } catch (Throwable e) {
            e.printStackTrace();
            if (isCanceled(e)) return;
            if (taskId.get() != id) return;
            if (TextUtils.isEmpty(config.getUrl())) App.post(() -> callback.error(""));
            else App.post(() -> callback.error(Notify.getError(R.string.error_config_get, e)));
        } finally {
            if (taskId.get() == id) postEvent();
        }
    }

    /**
     * 手动更新配置：强制拉订阅比对。success(String) 回 RESULT_LATEST / RESULT_UPDATED，
     * 失败走 error(String) 且保留当前已加载配置与旧缓存。
     */
    public void update(Callback callback) {
        int id = taskId.incrementAndGet();
        if (future != null && !future.isDone()) future.cancel(true);
        future = Task.submit(() -> updateConfig(id, config, callback));
        callback.start();
    }

    private void updateConfig(int id, Config config, Callback callback) {
        try {
            Server.get().start();
            OkHttp.cancel(getTag());
            String result;
            if (cacheable()) {
                result = loadOrUpdate(config, Mode.UPDATE);
            } else {
                load(config);
                result = RESULT_UPDATED;
            }
            if (taskId.get() != id) return;
            Config current = this.config;
            if (current != null) current.update();
            App.post(() -> callback.success(result));
        } catch (Throwable e) {
            e.printStackTrace();
            if (isCanceled(e)) return;
            if (taskId.get() != id) return;
            log("update failed " + e);
            App.post(() -> callback.error(Notify.getError(R.string.error_config_get, e)));
        } finally {
            if (taskId.get() == id) postEvent();
        }
    }

    /**
     * cacheable 子类的统一加载/更新入口（load(Config) 转到这里，depot 内层也递归到这里）。
     * 返回 RESULT_LATEST / RESULT_UPDATED（LOAD 时仅供 depot 透传，调用方一般忽略）。
     */
    protected String loadOrUpdate(Config config, Mode mode) throws Throwable {
        if (!cacheable() || config == null || TextUtils.isEmpty(config.getUrl())) {
            String json = fetch(config, mode == Mode.UPDATE);
            validate(json);
            if (!isDepot(json)) clearConfig();
            String result = parse(config, json, mode);
            if (mode == Mode.UPDATE && !isDepot(json)) refreshJar(json);
            return result;
        }
        int type = cacheType();
        String url = config.getUrl();
        String key = ConfigCache.key(type, url);
        String shortKey = ConfigCache.shortKey(type, url);
        if (mode == Mode.LOAD) {
            boolean cacheFailed = false;
            String cached = ConfigCache.read(type, url);
            if (cached != null) {
                try {
                    String result = parse(config, cached, mode);
                    markLoaded(key, cached);
                    log("cache hit " + shortKey);
                    scheduleCheck(config, cached);
                    return result;
                } catch (Throwable e) {
                    if (isCanceled(e)) throw e;
                    // 缓存损坏/过期结构：不白屏，回退网络拉取并覆盖缓存。
                    cacheFailed = true;
                    log("cache parse failed, fallback to network " + shortKey + " " + e);
                }
            } else {
                log("cache miss " + shortKey);
            }
            String json = fetch(config);
            validate(json);
            // 干净 miss 不 clear（保持原 load 语义，解析直接覆盖）；仅缓存解析失败留下的半成品状态需要清掉再解析。
            if (cacheFailed && !isDepot(json)) clearConfig();
            String result = parse(config, json, mode);
            ConfigCache.write(type, url, json);
            markLoaded(key, json);
            CHECKED.add(key);
            log("fetched and cached " + shortKey);
            return result;
        }
        // Mode.UPDATE：fresh 拉取+校验，失败直接抛，当前已加载配置与旧缓存原样保留。
        String json = fetch(config, true);
        validate(json);
        String cached = ConfigCache.read(type, url);
        boolean sameCache = cached != null && ConfigCache.hash(cached).equals(ConfigCache.hash(json));
        if (sameCache && !isDepot(json) && loaded && ConfigCache.hash(json).equals(loadedHashes.get(key))) {
            CHECKED.add(key);
            // 配置没变也要强制刷 jar：spider 是无 md5 的固定 URL 时 jar 更新
            // 不改变配置内容，parseJar 又因 loader 已存在直接返回，不刷永远是旧 jar。
            int jar = refreshJar(json);
            if (jar == BaseLoader.JAR_REFRESH_FAILED) throw new java.io.IOException("jar refresh failed");
            ConfigCache.touch(type, url);
            log("update latest (fresh) " + shortKey + (jar == BaseLoader.JAR_REFRESH_UPDATED ? " jar refreshed" : ""));
            return jar == BaseLoader.JAR_REFRESH_UPDATED ? RESULT_UPDATED : RESULT_LATEST;
        }
        // depot 不在这里 clear：内层 loadOrUpdate 拉取成功后才 clear+解析，
        // 内层拉取失败时当前配置不被清空。普通配置此时拉取已成功，clear 后立即解析生效。
        // 解析后仍强制刷 jar：spider URL 不变（无 md5）时 parseJar 不会重下。
        boolean hadLoadedHash = loadedHashes.containsKey(key);
        if (!isDepot(json)) clearConfig();
        String inner = parse(config, json, mode);
        // 刷 jar 失败只记日志（旧 jar 保留可用），不推翻已生效的新配置。
        int jar = isDepot(json) ? BaseLoader.JAR_REFRESH_SKIPPED : refreshJar(json);
        ConfigCache.write(type, url, json);
        ConfigCache.touch(type, url);
        markLoaded(key, json);
        CHECKED.add(key);
        log("update updated " + shortKey + (sameCache ? " (reapplied)" : ""));
        // depot 外层未变时以最内层结果为准；外层变了即算已更新。
        if (isDepot(json)) return sameCache ? inner : RESULT_UPDATED;
        // 与缓存相同且本进程还没加载过它（只是把缓存内容首次解析生效）算已是最新，
        // 但 jar 真刷新了算已更新；后台比对已写新缓存、内存还是旧配置时手动更新是真更新。
        if (jar == BaseLoader.JAR_REFRESH_UPDATED) return RESULT_UPDATED;
        return sameCache && !hadLoadedHash ? RESULT_LATEST : RESULT_UPDATED;
    }

    /** 手动更新时强制重下并重载配置里的 spider jar（后台比对不调用）。 */
    private int refreshJar(String json) {
        try {
            String spider = Json.safeString(Json.parse(json).getAsJsonObject(), "spider");
            if (TextUtils.isEmpty(spider)) return BaseLoader.JAR_REFRESH_SKIPPED;
            return BaseLoader.get().refreshJar(spider, cacheType() == VOD);
        } catch (Throwable e) {
            log("jar refresh skip " + e);
            return BaseLoader.JAR_REFRESH_SKIPPED;
        }
    }

    private void markLoaded(String key, String json) {
        loadedHashes.put(key, ConfigCache.hash(json));
        loaded = true;
    }

    /**
     * 缓存秒开后的后台静默比对：每进程每配置只跑一次，失败静默。
     * 有变化只写缓存 + toast 提示下次启动生效，不重载当前配置、不打扰观影；
     * 想立即生效走设置页手动更新。
     */
    private void scheduleCheck(Config config, String cached) {
        int type = cacheType();
        String url = config.getUrl();
        String key = ConfigCache.key(type, url);
        if (!CHECKED.add(key)) return;
        String shortKey = ConfigCache.shortKey(type, url);
        Task.execute(() -> {
            try {
                String json = fetch(config, true);
                if (ConfigCache.hash(json).equals(ConfigCache.hash(cached))) {
                    log("check latest (fresh) " + shortKey);
                    return;
                }
                validate(json);
                if (!ConfigCache.write(type, url, json)) {
                    log("check updated but cache write failed " + shortKey);
                    return;
                }
                log("check updated, cached for next launch " + shortKey);
                App.post(() -> Notify.show(R.string.config_update_next));
            } catch (Throwable e) {
                log("check failed silently " + shortKey + " " + e);
            }
        });
    }

    private void log(String msg) {
        SpiderDebug.log(getTag(), "config cache %s", msg);
    }

    protected boolean isCanceled(Throwable e) {
        if ("Canceled".equals(e.getMessage())) return true;
        if (e instanceof InterruptedException) return true;
        if (e instanceof InterruptedIOException) return true;
        return e.getCause() instanceof InterruptedIOException;
    }

    protected JsonArray fetchArray(JsonObject object, String key) {
        if (!object.has(key)) return new JsonArray();
        JsonElement element = object.get(key);
        if (element.isJsonObject()) return new JsonArray();
        if (element.isJsonPrimitive()) element = fetch(element.getAsString());
        JsonArray result = new JsonArray();
        for (JsonElement item : element.getAsJsonArray()) {
            if (item.isJsonPrimitive()) result.addAll(fetch(item.getAsString()));
            else if (item.isJsonObject()) result.add(item);
        }
        return result;
    }

    private JsonArray fetch(String url) {
        try {
            JsonElement parsed = Json.parse(OkHttp.string(UrlUtil.convert(url)));
            return parsed.isJsonArray() ? parsed.getAsJsonArray() : new JsonArray();
        } catch (Exception e) {
            return new JsonArray();
        }
    }
}
