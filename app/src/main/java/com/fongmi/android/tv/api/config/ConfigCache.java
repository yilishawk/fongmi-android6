package com.fongmi.android.tv.api.config;

import android.text.TextUtils;

import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Crypto;
import com.github.catvod.utils.Path;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 本地配置缓存：解码后的配置文本按 type + 订阅 URL 的 md5 分文件存放。
 * <p>
 * 目录在 filesDir/config/ 下（Path.files()），不在 cacheDir：
 * 手动清缓存（FileUtil.clearCache 整删 cacheDir）和自动清理
 * （CacheCleaner 白名单）都不会动到这里，清理缓存不会清掉配置。
 */
public class ConfigCache {

    private static final String TAG = ConfigCache.class.getSimpleName();
    private static final Object LOCK = new Object();

    private static File dir() {
        File dir = new File(Path.files(), "config");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File file(int type, String url) {
        return new File(dir(), type + "_" + Crypto.md5(url) + ".cache");
    }

    /** type + URL md5，作为缓存身份（多订阅按 URL 分开，互不串扰）。 */
    public static String key(int type, String url) {
        return type + ":" + Crypto.md5(url);
    }

    /** 日志用短 key：只打 hash 前缀，不打订阅 URL 全文。 */
    public static String shortKey(int type, String url) {
        String key = key(type, url);
        return key.length() > 14 ? key.substring(0, 14) : key;
    }

    public static String hash(String json) {
        return Crypto.md5(json == null ? "" : json);
    }

    public static String read(int type, String url) {
        if (TextUtils.isEmpty(url)) return null;
        synchronized (LOCK) {
            File file = file(type, url);
            if (!file.exists() || file.length() == 0) return null;
            String json = Path.read(file);
            return TextUtils.isEmpty(json) ? null : json;
        }
    }

    /** 原子写：先写同目录临时文件，落盘后 rename 覆盖，避免写一半被读到。 */
    public static boolean write(int type, String url, String json) {
        if (TextUtils.isEmpty(url) || TextUtils.isEmpty(json)) return false;
        synchronized (LOCK) {
            File target = file(type, url);
            File temp = new File(dir(), target.getName() + "." + System.nanoTime() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.getFD().sync();
            } catch (Exception e) {
                SpiderDebug.log(TAG, "config cache write failed %s %s", shortKey(type, url), e.toString());
                temp.delete();
                return false;
            }
            if (temp.renameTo(target)) return true;
            // 个别文件系统 rename 不覆盖已存在文件：删旧再 rename（短暂窗口，读端有 LOCK 保护）。
            if (target.exists()) target.delete();
            if (temp.renameTo(target)) return true;
            SpiderDebug.log(TAG, "config cache rename failed %s", shortKey(type, url));
            temp.delete();
            return false;
        }
    }

    /**
     * 手动更新成功（已是最新或已更新）后刷新缓存文件时间，持久化「上次检查/更新时间」。
     * 内容没变时不会 write，只靠文件 mtime 显示会永远停在上次内容变化的时间。
     */
    public static void touch(int type, String url) {
        if (TextUtils.isEmpty(url)) return;
        synchronized (LOCK) {
            File file = file(type, url);
            if (file.exists()) file.setLastModified(System.currentTimeMillis());
        }
    }

    /** 缓存文件时间（设置页「上次更新时间」，手动更新成功即刷新），无缓存返回 0。 */
    public static long lastUpdateTime(int type, String url) {
        if (TextUtils.isEmpty(url)) return 0;
        File file = file(type, url);
        return file.exists() ? file.lastModified() : 0;
    }
}
