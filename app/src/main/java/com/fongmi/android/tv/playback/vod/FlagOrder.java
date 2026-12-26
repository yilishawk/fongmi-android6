package com.fongmi.android.tv.playback.vod;

import com.fongmi.android.tv.bean.Flag;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Prefers;

import org.json.JSONArray;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户自定义线路顺序：按站点（爬虫 key）保存线路名顺序，不按单部剧。
 * 该站点以后所有详情默认按此顺序显示；渐进补的线路按已存顺序插入，
 * 未排过的新线路追加后面（保持其原相对顺序）。
 *
 * <p>谁排第一谁做主线路：详情请求调用爬虫 detailContent 之前，壳子把
 * 已保存顺序以 JSON 数组反射传给爬虫的 {@code b6SetFlagOrder(String)}
 * （见 {@link #passToSpider}），支持该协议的爬虫（如 jar 的合并源）据此
 * 把排第一的线路当主线路先加载返回，其余渐进补上；普通爬虫没有此
 * 方法，静默跳过、无感。</p>
 */
public class FlagOrder {

    private static String key(String siteKey) {
        return "flag_order_" + siteKey;
    }

    public static List<String> load(String siteKey) {
        List<String> names = new ArrayList<>();
        if (siteKey == null || siteKey.isEmpty()) return names;
        try {
            JSONArray array = new JSONArray(Prefers.getString(key(siteKey), "[]"));
            for (int i = 0; i < array.length(); i++) {
                String name = array.optString(i);
                if (!name.isEmpty() && !names.contains(name)) names.add(name);
            }
        } catch (Exception ignored) {
        }
        return names;
    }

    public static void save(String siteKey, List<Flag> flags) {
        if (siteKey == null || siteKey.isEmpty() || flags == null || flags.isEmpty()) return;
        JSONArray array = new JSONArray();
        for (Flag flag : flags) array.put(flag.getFlag());
        Prefers.put(key(siteKey), array.toString());
        SpiderDebug.log("B6", "[B6] flag order saved site=%s order=%s", siteKey, array);
    }

    /** 稳定排序：已存顺序在前，未排过的保持原序追加后面。无已存顺序时不动。 */
    public static void apply(String siteKey, List<Flag> flags) {
        if (flags == null || flags.size() < 2) return;
        List<String> names = load(siteKey);
        if (names.isEmpty()) return;
        Map<String, Integer> rank = new HashMap<>();
        for (int i = 0; i < names.size(); i++) rank.put(names.get(i), i);
        flags.sort(Comparator.comparingInt(flag -> {
            Integer value = rank.get(flag.getFlag());
            return value == null ? Integer.MAX_VALUE : value;
        }));
    }

    /**
     * 详情请求前把已保存的自定义顺序传给爬虫（协议：反射调用爬虫实例的
     * public 方法 {@code b6SetFlagOrder(String json)}，json 为线路名数组，
     * 如 {@code ["备暴风","jjm3u8"]}；爬虫据此把排第一的线路做主线路
     * 先返回）。无已保存顺序时不调用；爬虫没有此方法时静默跳过（普通
     * 爬虫无感）；调用抛错只记日志，不阻断详情请求。
     *
     * @return 是否已成功传给爬虫
     */
    public static boolean passToSpider(String siteKey, Object spider) {
        if (spider == null) return false;
        List<String> names = load(siteKey);
        if (names.isEmpty()) return false;
        JSONArray array = new JSONArray();
        for (String name : names) array.put(name);
        Method method;
        try {
            method = spider.getClass().getMethod("b6SetFlagOrder", String.class);
        } catch (NoSuchMethodException e) {
            return false;
        } catch (Throwable e) {
            SpiderDebug.log("B6", "[B6] flag order pass failed site=%s error=%s", siteKey, String.valueOf(e));
            return false;
        }
        try {
            method.setAccessible(true);
            method.invoke(spider, array.toString());
        } catch (Throwable e) {
            Throwable cause = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
            SpiderDebug.log("B6", "[B6] flag order pass failed site=%s error=%s", siteKey, String.valueOf(cause));
            return false;
        }
        SpiderDebug.log("B6", "[B6] flag order passed site=%s order=%s", siteKey, array);
        return true;
    }
}
