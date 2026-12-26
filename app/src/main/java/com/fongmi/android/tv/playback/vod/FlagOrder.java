package com.fongmi.android.tv.playback.vod;

import com.fongmi.android.tv.bean.Flag;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Prefers;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户自定义线路顺序：按站点（爬虫 key）保存线路名顺序，不按单部剧。
 * 该站点以后所有详情默认按此顺序显示；渐进补的线路按已存顺序插入，
 * 未排过的新线路追加后面（保持其原相对顺序）。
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
            for (int i = 0; i < array.length(); i++) names.add(array.optString(i));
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
}
