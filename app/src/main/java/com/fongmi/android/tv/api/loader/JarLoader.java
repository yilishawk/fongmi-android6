package com.fongmi.android.tv.api.loader;

import android.content.Context;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.utils.Download;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.crawler.SpiderNull;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Crypto;
import com.github.catvod.utils.Path;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dalvik.system.DexClassLoader;

public class JarLoader {

    public static final int REFRESH_FAILED = -1;
    public static final int REFRESH_UNCHANGED = 0;
    public static final int REFRESH_UPDATED = 1;
    public static final int REFRESH_SKIPPED = 2;

    /** 同一 jar 短时间内只真刷一次：设置页手动更新会连着更新 Vod+Live，spider 相同。 */
    private static final long REFRESH_DEDUPE_MS = 60_000;
    private volatile String lastRefreshKey;
    private volatile long lastRefreshAt;
    private volatile int lastRefreshResult = REFRESH_SKIPPED;

    private final ConcurrentHashMap<String, DexClassLoader> loaders;
    private final ConcurrentHashMap<String, Method> methods;
    private final ConcurrentHashMap<String, Spider> spiders;
    private final ConcurrentHashMap<String, Object> locks;
    private volatile String recent;
    /** 当前已加载 jar 的内容哈希短码（前 8 位），设置页显示用；无 jar 为空。 */
    private volatile String currentHash = "";

    public JarLoader() {
        loaders = new ConcurrentHashMap<>();
        methods = new ConcurrentHashMap<>();
        spiders = new ConcurrentHashMap<>();
        locks = new ConcurrentHashMap<>();
    }

    public void clear() {
        spiders.values().forEach(Spider::destroy);
        loaders.clear();
        methods.clear();
        spiders.clear();
        locks.clear();
        recent = null;
        currentHash = "";
    }

    public String currentHash() {
        return currentHash;
    }

    public void setRecent(String recent) {
        this.recent = recent;
    }

    private void load(String key, File file) {
        if (Thread.interrupted()) return;
        if (!Path.exists(file) || !file.setReadOnly()) return;
        String cachePath = Path.jar().getAbsolutePath();
        DexClassLoader loader = new DexClassLoader(file.getAbsolutePath(), cachePath, cachePath, App.get().getClassLoader());
        invokeInit(loader);
        invokeProxy(key, loader);
        loaders.put(key, loader);
        try {
            String hash = Crypto.md5(file);
            currentHash = hash.length() > 8 ? hash.substring(0, 8) : hash;
        } catch (Throwable ignored) {
        }
    }

    private void invokeInit(DexClassLoader loader) {
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Init");
            Method method = clz.getMethod("init", Context.class);
            method.invoke(clz, App.get());
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private void invokeProxy(String key, DexClassLoader loader) {
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Proxy");
            Method method = clz.getMethod("proxy", Map.class);
            methods.put(key, method);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    public void parseJar(String key, String jar) {
        if (loaders.containsKey(key)) return;
        if (jar.startsWith("assets")) jar = UrlUtil.convert(jar);
        Object lock = locks.computeIfAbsent(key, k -> new Object());
        synchronized (lock) {
            if (loaders.containsKey(key)) return;
            String[] texts = jar.split(";md5;");
            String md5 = texts.length > 1 ? texts[1].trim() : "";
            if (md5.startsWith("http")) md5 = OkHttp.string(md5).trim();
            jar = texts[0];
            if (!md5.isEmpty() && Crypto.equals(Path.jar(jar), md5)) {
                load(key, Path.jar(jar));
            } else if (jar.startsWith("http")) {
                load(key, Download.create(jar, Path.jar(jar)).get());
            } else if (jar.startsWith("file")) {
                load(key, Path.local(jar));
            }
        }
    }


    /**
     * 强制重下 jar 并重载：先下到临时文件校验（非空、含 classes*.dex、md5 若有），
     * 与现 jar 相同则不换；不同才备份旧 jar 后替换并清该 jar 的 loader/spider 实例重载。
     * 任一步失败都保留/恢复旧 jar 文件与已加载实例，返回 REFRESH_FAILED。
     * 无 md5 的固定 jar URL 靠 cache-buster + no-cache 头绕代理缓存。
     */
    public int refreshJar(String key, String jar) {
        if (jar.startsWith("assets")) jar = UrlUtil.convert(jar);
        Object lock = locks.computeIfAbsent(key, k -> new Object());
        synchronized (lock) {
            long now = System.currentTimeMillis();
            if (key.equals(lastRefreshKey) && now - lastRefreshAt < REFRESH_DEDUPE_MS
                    && lastRefreshResult != REFRESH_FAILED) {
                SpiderDebug.log("JarLoader", "jar refresh skip recent key=%s", key.substring(0, 8));
                return lastRefreshResult;
            }
            int result = doRefreshJar(key, jar);
            lastRefreshKey = key;
            lastRefreshAt = System.currentTimeMillis();
            lastRefreshResult = result;
            return result;
        }
    }

    private int doRefreshJar(String key, String jar) {
        String[] texts = jar.split(";md5;");
        String md5 = texts.length > 1 ? texts[1].trim() : "";
        String url = texts[0];
        if (!url.startsWith("http")) {
            SpiderDebug.log("JarLoader", "jar refresh skip non-http key=%s", key.substring(0, 8));
            return REFRESH_SKIPPED;
        }
        File target = Path.jar(url);
        File temp = new File(target.getParentFile(), target.getName() + ".tmp");
        File backup = new File(target.getParentFile(), target.getName() + ".bak");
        try {
            if (md5.startsWith("http")) md5 = OkHttp.string(cacheBuster(md5)).trim();
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "no-cache");
            headers.put("Pragma", "no-cache");
            delete(temp);
            Download.create(cacheBuster(url), temp).headers(headers).get();
            if (!Path.exists(temp) || !isDexJar(temp)) throw new IllegalStateException("downloaded jar invalid");
            if (!md5.isEmpty() && !Crypto.equals(temp, md5)) throw new IllegalStateException("downloaded jar md5 mismatch");
            String newHash = Crypto.md5(temp);
            if (Path.exists(target) && newHash.equals(Crypto.md5(target))) {
                delete(temp);
                if (!loaders.containsKey(key)) load(key, target);
                SpiderDebug.log("JarLoader", "jar refresh unchanged key=%s hash=%s size=%d", key.substring(0, 8), newHash.substring(0, 8), target.length());
                return REFRESH_UNCHANGED;
            }
            boolean hadOld = Path.exists(target);
            if (hadOld) copy(target, backup);
            delete(target);
            if (!temp.renameTo(target)) {
                if (hadOld) copy(backup, target);
                throw new IllegalStateException("replace jar failed");
            }
            evict(key);
            load(key, target);
            if (!loaders.containsKey(key)) {
                delete(target);
                if (hadOld) {
                    copy(backup, target);
                    load(key, target);
                }
                throw new IllegalStateException("load refreshed jar failed, old restored");
            }
            delete(backup);
            SpiderDebug.log("JarLoader", "jar refresh updated key=%s hash=%s size=%d", key.substring(0, 8), newHash.substring(0, 8), target.length());
            return REFRESH_UPDATED;
        } catch (Throwable e) {
            delete(temp);
            // 下载/校验阶段失败时 target 未动；替换后失败上面已恢复 backup。
            SpiderDebug.log("JarLoader", "jar refresh failed key=%s oldKept=%s err=%s", key.substring(0, 8), Path.exists(target), e);
            return REFRESH_FAILED;
        }
    }

    /** 清该 jar 的已加载实例，下次 getSpider/proxy 用新 loader 重建。 */
    private void evict(String key) {
        spiders.entrySet().removeIf(entry -> {
            if (!entry.getKey().startsWith(key)) return false;
            entry.getValue().destroy();
            return true;
        });
        loaders.remove(key);
        methods.remove(key);
    }

    private static boolean isDexJar(File file) {
        try (ZipFile zip = new ZipFile(file)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.startsWith("classes") && name.endsWith(".dex")) return true;
            }
            return false;
        } catch (Throwable e) {
            return false;
        }
    }

    private static String cacheBuster(String url) {
        int fragment = url.indexOf('#');
        String base = fragment == -1 ? url : url.substring(0, fragment);
        String suffix = fragment == -1 ? "" : url.substring(fragment);
        return base + (base.contains("?") ? "&" : "?") + "_t=" + System.currentTimeMillis() + suffix;
    }

    private static void copy(File from, File to) throws Exception {
        delete(to);
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
    }

    private static void delete(File file) {
        if (file == null || !file.exists()) return;
        file.setWritable(true);
        file.delete();
    }

    public DexClassLoader dex(String jar) {
        try {
            String jaKey = Crypto.md5(jar);
            parseJar(jaKey, jar);
            return loaders.get(jaKey);
        } catch (Throwable e) {
            e.printStackTrace();
            return null;
        }
    }

    public Spider getSpider(String key, String api, String ext, String jar) {
        String jaKey = Crypto.md5(jar);
        String spKey = jaKey + key;
        return spiders.computeIfAbsent(spKey, k -> {
            try {
                parseJar(jaKey, jar);
                DexClassLoader loader = loaders.get(jaKey);
                if (loader == null) return new SpiderNull();
                Spider spider = (Spider) loader.loadClass("com.github.catvod.spider." + api.split("csp_")[1]).newInstance();
                spider.siteKey = key;
                spider.init(App.get(), ext);
                return spider;
            } catch (Throwable e) {
                e.printStackTrace();
                return new SpiderNull();
            }
        });
    }

    private DexClassLoader requireRecentLoader() {
        DexClassLoader loader = loaders.get(recent);
        if (loader == null) throw new IllegalStateException("No jar loaded for recent key: " + recent);
        return loader;
    }

    public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) throws Throwable {
        Class<?> clz = requireRecentLoader().loadClass("com.github.catvod.parser.Json" + key);
        Method method = clz.getMethod("parse", LinkedHashMap.class, String.class);
        return (JSONObject) method.invoke(null, jxs, url);
    }

    public JSONObject jsonExtMix(String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) throws Throwable {
        Class<?> clz = requireRecentLoader().loadClass("com.github.catvod.parser.Mix" + key);
        Method method = clz.getMethod("parse", LinkedHashMap.class, String.class, String.class, String.class);
        return (JSONObject) method.invoke(null, jxs, name, flag, url);
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        Method method = recent != null ? methods.get(recent) : null;
        Object[] result = proxyInvoke(method, params);
        if (result != null) return result;
        return tryOthers(params);
    }

    private Object[] tryOthers(Map<String, String> p) {
        return methods.entrySet().stream().filter(e -> !e.getKey().equals(recent)).map(e -> proxyInvoke(e.getValue(), p)).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private Object[] proxyInvoke(Method method, Map<String, String> params) {
        try {
            return method == null ? null : (Object[]) method.invoke(null, params);
        } catch (Throwable e) {
            e.printStackTrace();
            return null;
        }
    }
}
