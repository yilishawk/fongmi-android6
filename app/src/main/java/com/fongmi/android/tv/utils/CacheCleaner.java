package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.setting.CacheSetting;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Path;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 启动时自动清理缓存：只动 cacheDir 下的白名单目录，永不整删 cacheDir。
 *
 * <p>不碰自带 LRU 淘汰的 image_manager_disk_cache（Glide）和 exo（SimpleCache）；
 * 历史/收藏/配置/登录态不在 cacheDir 里，天然不受影响。
 *
 * <p>三层规则（设置里关掉自动清理时整层不跑）：
 * <ol>
 *   <li>年龄：thunder 子目录超 7 天、epg/subtitle 超 30 天、jar 保留最近 2 个其余超 30 天、
 *       mpv 残文件超 1 天、调试日志超 5MB 截断保留尾部 1MB。
 *       年龄按子树内最新修改时间算，最近播过的磁力不会被误删。</li>
 *   <li>thunder 总量上限 512MB：磁力下载是唯一能涨到 GB 级的项，单独封顶，
 *       与设置阈值取更严者（阈值 512MB 时两者相同，1GB/2GB 时 thunder 仍封 512MB），
 *       超出按旧到新删。</li>
 *   <li>总量兜底：cacheDir 总量超设置阈值时，在白名单（thunder/epg/subtitle/
 *       jar 超出保留数部分/mpv）里按旧到新删到阈值 70% 或白名单删空为止
 *       （图片/EXO 自带淘汰不在白名单，可能删不到 70%，日志会记明）。</li>
 * </ol>
 */
public class CacheCleaner {

    private static final long DAY = 24L * 60 * 60 * 1000;
    private static final long THUNDER_LIMIT = 512L * 1024 * 1024;
    private static final long DEBUG_LOG_LIMIT = 5L * 1024 * 1024;
    private static final long DEBUG_LOG_KEEP = 1024L * 1024;
    private static final int JAR_KEEP = 2;

    public static void cleanAsync() {
        if (!CacheSetting.isEnabled()) return;
        Task.execute(CacheCleaner::clean);
    }

    private static void clean() {
        try {
            long limit = CacheSetting.getLimitBytes();
            if (limit <= 0) return;
            long before = Path.size(Path.cache());
            Map<String, Long> freed = new LinkedHashMap<>();
            long now = System.currentTimeMillis();

            // 1) 年龄清理
            freed.put("thunder-age", cleanByAge(dir("thunder"), now - 7 * DAY));
            freed.put("epg-age", cleanByAge(dir("epg"), now - 30 * DAY));
            freed.put("subtitle-age", cleanByAge(dir("subtitle"), now - 30 * DAY));
            freed.put("jar-age", cleanJarByAge(now - 30 * DAY));
            freed.put("mpv-age", cleanByAge(dir("mpv"), now - DAY));
            freed.put("debug-log", trimDebugLog());

            // 2) thunder 总量封顶（与阈值取更严者）
            freed.put("thunder-cap", cleanToLimit(children(dir("thunder")), Math.min(THUNDER_LIMIT, limit)));

            // 3) cacheDir 总量兜底到阈值 70%
            freed.put("total", cleanTotal(limit));

            long after = Path.size(Path.cache());
            SpiderDebug.log("cache", "auto clean limit=%d before=%d after=%d freed=%s",
                    limit, before, after, freed);
        } catch (Throwable e) {
            SpiderDebug.log("cache", e);
        }
    }

    private static File dir(String name) {
        return Path.cache(name);
    }

    private static List<File> children(File dir) {
        List<File> list = new ArrayList<>();
        File[] files = dir == null ? null : dir.listFiles();
        if (files != null) Collections.addAll(list, files);
        return list;
    }

    /** 子树内最新修改时间；目录本身的 mtime 不随内部文件修改而更新，不能只看它。 */
    private static long latestModified(File file) {
        long latest = file.lastModified();
        if (file.isDirectory()) {
            for (File child : children(file)) latest = Math.max(latest, latestModified(child));
        }
        return latest;
    }

    private static long cleanByAge(File dir, long cutoff) {
        long freed = 0;
        for (File child : children(dir)) {
            if (latestModified(child) < cutoff) freed += delete(child);
        }
        return freed;
    }

    private static List<File> jarBeyondKeep() {
        List<File> jars = children(dir("jar"));
        jars.sort(Comparator.comparingLong(CacheCleaner::latestModified).reversed());
        return jars.size() <= JAR_KEEP ? new ArrayList<>() : new ArrayList<>(jars.subList(JAR_KEEP, jars.size()));
    }

    private static long cleanJarByAge(long cutoff) {
        long freed = 0;
        for (File jar : jarBeyondKeep()) {
            if (latestModified(jar) < cutoff) freed += delete(jar);
        }
        return freed;
    }

    /** 把给定条目集合的总量压到 limit 以下，按旧到新删。返回释放字节。 */
    private static long cleanToLimit(List<File> entries, long limit) {
        long total = 0;
        for (File entry : entries) total += Path.size(entry);
        if (total <= limit) return 0;
        entries.sort(Comparator.comparingLong(CacheCleaner::latestModified));
        long freed = 0;
        for (File entry : entries) {
            if (total <= limit) break;
            long size = Path.size(entry);
            long removed = delete(entry);
            freed += removed;
            total -= removed > 0 ? removed : size;
        }
        return freed;
    }

    private static long cleanTotal(long limit) {
        long total = Path.size(Path.cache());
        if (total <= limit) return 0;
        long target = limit * 7 / 10;
        List<File> candidates = new ArrayList<>();
        candidates.addAll(children(dir("thunder")));
        candidates.addAll(children(dir("epg")));
        candidates.addAll(children(dir("subtitle")));
        candidates.addAll(jarBeyondKeep());
        candidates.addAll(children(dir("mpv")));
        candidates.sort(Comparator.comparingLong(CacheCleaner::latestModified));
        long freed = 0;
        for (File entry : candidates) {
            if (total <= target) break;
            long removed = delete(entry);
            freed += removed;
            total -= removed;
        }
        return freed;
    }

    /** 调试日志超 5MB 时只保留尾部 1MB，避免无上限追加。 */
    private static long trimDebugLog() {
        File log = Path.cache("fongmi-debug-log.txt");
        long length = log.isFile() ? log.length() : 0;
        if (length <= DEBUG_LOG_LIMIT) return 0;
        try {
            byte[] tail = new byte[(int) DEBUG_LOG_KEEP];
            try (RandomAccessFile raf = new RandomAccessFile(log, "r")) {
                raf.seek(length - DEBUG_LOG_KEEP);
                raf.readFully(tail);
            }
            try (FileOutputStream out = new FileOutputStream(log, false)) {
                out.write(tail);
            }
            return length - DEBUG_LOG_KEEP;
        } catch (Throwable e) {
            return 0;
        }
    }

    /** 递归删，返回实际释放字节（删前大小减删后残留）。 */
    private static long delete(File file) {
        long before = Path.size(file);
        deleteRecursive(file);
        return before - Path.size(file);
    }

    private static void deleteRecursive(File file) {
        if (file.isDirectory()) {
            for (File child : children(file)) deleteRecursive(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
