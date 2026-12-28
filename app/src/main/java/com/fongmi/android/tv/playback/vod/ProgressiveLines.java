package com.fongmi.android.tv.playback.vod;

import android.text.TextUtils;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;

import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 详情二次刷新补线路（壳子侧）。
 *
 * <p>协议（与 jar 约定）：爬虫 detailContent 返回的 vod 对象可带
 * {@code "b6_progressive":"<token>"}，表示还有线路组在后台加载中，
 * 当次 vod_play_from/vod_play_url 只是主线路。壳子详情显示后后台轮询
 * （约 500ms、上限约 30s）反射调用爬虫实例
 * {@code public String progressiveLines(String token)}，返回
 * {@code {"done":bool,"vod_play_from":"组A$$$组B","vod_play_url":"集...$$$集..."}}，
 * 只含新增线路组；done=true 停止。普通爬虫无 token 时本类不启动，行为不变。</p>
 *
 * <p>轮询在后台线程跑，回调也在后台线程，调用方负责切主线程。
 * {@link #stop()} 后不再回调（代次校验），换片/页面销毁时调用。</p>
 */
public class ProgressiveLines {

    private static final long POLL_INTERVAL_MS = 500;
    private static final long POLL_TIMEOUT_MS = 30_000;

    public interface Callback {

        /** 新增线路组（已解析为 Flag，只含本次新到的组）。 */
        void onNewFlags(List<Flag> flags);

        /** 轮询结束：done=true、超时、无方法或异常。 */
        void onDone(String reason);
    }

    private volatile int generation;
    private volatile boolean running;

    public boolean isRunning() {
        return running;
    }

    public void start(String siteKey, String token, Callback callback) {
        stop();
        if (TextUtils.isEmpty(token) || callback == null) return;
        int gen = ++generation;
        running = true;
        SpiderDebug.log("B6", "[B6] progressive start key=%s token=%s", siteKey, token);
        Task.execute(() -> poll(gen, siteKey, token, callback));
    }

    public void stop() {
        generation++;
        if (running) SpiderDebug.log("B6", "[B6] progressive stop");
        running = false;
    }

    private boolean alive(int gen) {
        return running && gen == generation;
    }

    private void poll(int gen, String siteKey, String token, Callback callback) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MS;
        String reason = "timeout";
        try {
            Method method = null;
            Object spider = null;
            while (alive(gen) && System.currentTimeMillis() < deadline) {
                Thread.sleep(POLL_INTERVAL_MS);
                if (!alive(gen)) return;
                if (method == null) {
                    spider = spider(siteKey);
                    if (spider == null) {
                        reason = "no-spider";
                        break;
                    }
                    try {
                        method = spider.getClass().getMethod("progressiveLines", String.class);
                    } catch (NoSuchMethodException e) {
                        reason = "no-method";
                        break;
                    }
                }
                Object value;
                try {
                    value = method.invoke(spider, token);
                } catch (Throwable e) {
                    SpiderDebug.log("B6", "[B6] progressive invoke failed: %s", String.valueOf(e.getCause() != null ? e.getCause() : e));
                    reason = "invoke-error";
                    break;
                }
                if (!(value instanceof String body) || body.isEmpty()) continue;
                JSONObject json = new JSONObject(body);
                List<Flag> flags = parse(json.optString("vod_play_from"), json.optString("vod_play_url"));
                if (!flags.isEmpty() && alive(gen)) {
                    SpiderDebug.log("B6", "[B6] progressive +%d groups: %s", flags.size(), names(flags));
                    callback.onNewFlags(flags);
                }
                if (json.optBoolean("done")) {
                    reason = "done";
                    break;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (Throwable e) {
            SpiderDebug.log("B6", "[B6] progressive poll failed: %s", String.valueOf(e));
            reason = "error";
        }
        if (alive(gen)) {
            running = false;
            SpiderDebug.log("B6", "[B6] progressive finish reason=%s", reason);
            callback.onDone(reason);
        }
    }

    private Spider spider(String siteKey) {
        try {
            Site site = VodConfig.get().getSite(siteKey);
            if (site == null || site.isEmpty() || site.getType() == null || site.getType() != 3) return null;
            // JarLoader 按 siteKey 缓存实例，与 detailContent 是同一实例，token 状态才对得上。
            return site.recent().spider();
        } catch (Throwable e) {
            SpiderDebug.log("B6", "[B6] progressive spider failed: %s", String.valueOf(e));
            return null;
        }
    }

    static List<Flag> parse(String playFrom, String playUrl) {
        List<Flag> flags = new ArrayList<>();
        if (TextUtils.isEmpty(playFrom) || TextUtils.isEmpty(playUrl)) return flags;
        String[] froms = playFrom.split("\\$\\$\\$");
        String[] urls = playUrl.split("\\$\\$\\$");
        for (int i = 0; i < froms.length && i < urls.length; i++) {
            if (froms[i].trim().isEmpty() || TextUtils.isEmpty(urls[i])) continue;
            flags.add(Flag.create(froms[i].trim(), urls[i]));
        }
        return flags;
    }

    private static String names(List<Flag> flags) {
        StringBuilder builder = new StringBuilder();
        for (Flag flag : flags) {
            if (builder.length() > 0) builder.append(',');
            builder.append(flag.getFlag());
        }
        return builder.toString();
    }
}
