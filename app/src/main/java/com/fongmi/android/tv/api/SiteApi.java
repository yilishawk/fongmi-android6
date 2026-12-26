package com.fongmi.android.tv.api;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.collection.ArrayMap;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Class;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.playback.vod.FlagOrder;
import com.fongmi.android.tv.player.extractor.Source;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Sniffer;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Prefers;
import com.github.catvod.utils.Util;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.Response;

public class SiteApi {

    public static final String PUSH = "push_agent";

    private static final Pattern PIC_HEADERS = Pattern.compile("@(?:Headers|Cookie|Referer|User-Agent)=");
    private static final Pattern URI_SCHEME = Pattern.compile("[a-zA-Z][a-zA-Z0-9+.-]*:");

    public static String call(@NonNull Site site, @NonNull ArrayMap<String, String> params) throws IOException {
        try (Response response = newCall(site, params).execute()) {
            return response.body().string();
        }
    }

    private static Call newCall(Site site, ArrayMap<String, String> params) {
        String extend = site.getExt();
        if (!extend.isEmpty()) params.put("extend", extend);
        return extend.length() <= 1000 ? OkHttp.newCall(site.getApi(), site.getHeader(), params) : OkHttp.newCall(site.getApi(), site.getHeader(), OkHttp.toBody(params));
    }

    private static Result callResult(Site site, ArrayMap<String, String> params, String action) throws IOException {
        try (Response response = newCall(site, params).execute()) {
            return readResult(site, response, action);
        }
    }

    private static Result readResult(Site site, Response response, String action) throws IOException {
        String body = response.body().string();
        SpiderDebug.log(action, body);
        return parseResult(site, response.request().url(), body);
    }

    private static Result parseResult(Site site, HttpUrl base, String body) {
        int type = site.getType();
        Result result = Result.fromType(type, body);
        if (type == 0 || type == 1) for (Vod vod : result.getList()) resolvePic(vod, base);
        return result;
    }

    private static void resolvePic(Vod vod, HttpUrl base) {
        String pic = vod.getPic();
        if (pic.isEmpty() || URI_SCHEME.matcher(pic).lookingAt()) return;
        Matcher matcher = PIC_HEADERS.matcher(pic);
        int end = matcher.find() ? matcher.start() : pic.length();
        if (end == 0) return;
        HttpUrl resolved = base.resolve(pic.substring(0, end));
        if (resolved != null) vod.setPic(resolved + pic.substring(end));
    }

    private static Result readSpiderResult(String action, String body) {
        SpiderDebug.log(action, body);
        return Result.fromJson(body);
    }

    private static boolean isSpider(@NonNull Site site) {
        return site.getType() == 3;
    }

    private static String ac(int type) {
        return type == 0 ? "videolist" : "detail";
    }

    @NonNull
    public static Result homeContent(@NonNull Site site) throws Exception {
        if (isSpider(site)) {
            Spider spider = site.recent().spider();
            boolean crash = Prefers.getBoolean("crash");
            String home = crash ? "" : spider.homeContent(true);
            String video = crash ? "" : spider.homeVideoContent();
            Prefers.put("crash", false);
            SpiderDebug.log("home", home);
            SpiderDebug.log("homeVideo", video);
            Result result = Result.fromJson(home);
            List<Vod> list = Result.fromJson(video).getList();
            if (!list.isEmpty()) result.setList(list);
            setTypes(site, result);
            return result;
        } else if (site.getType() == 4) {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("filter", "true");
            String homeContent = call(site.fetchExt(), params);
            SpiderDebug.log("home", homeContent);
            Result result = Result.fromJson(homeContent);
            setTypes(site, result);
            return result;
        } else {
            try (Response response = OkHttp.newCall(site.getApi(), site.getHeader()).execute()) {
                Result result = fetchPic(site, readResult(site, response, "home"));
                setTypes(site, result);
                return result;
            }
        }
    }

    @NonNull
    public static Result categoryContent(@NonNull String key, @NonNull String tid, @NonNull String page, boolean filter, @NonNull HashMap<String, String> extend) throws Exception {
        SpiderDebug.log("category", "key=%s,tid=%s,page=%s,filter=%s,extend=%s", key, tid, page, filter, extend);
        Site site = VodConfig.get().getSite(key);
        if (isSpider(site)) return readSpiderResult("category", site.recent().spider().categoryContent(tid, page, filter, extend));
        ArrayMap<String, String> params = new ArrayMap<>();
        if (site.getType() == 1 && !extend.isEmpty()) params.put("f", App.gson().toJson(extend));
        if (site.getType() == 4) params.put("ext", Util.base64(App.gson().toJson(extend), Util.URL_SAFE));
        params.put("ac", ac(site.getType()));
        params.put("t", tid);
        params.put("pg", page);
        return callResult(site, params, "category");
    }

    @NonNull
    public static Result detailContent(@NonNull String key, @NonNull String id) throws Exception {
        SpiderDebug.log("detail", "key=%s,id=%s", key, id);
        Site site = VodConfig.get().getSite(key);
        if (site.isEmpty() && PUSH.equals(key)) {
            Vod vod = new Vod();
            vod.setId(id);
            vod.setName(id);
            vod.setPlayUrl(id);
            vod.setPlayFrom(ResUtil.getString(R.string.push));
            vod.setPic(ResUtil.getString(R.string.push_image));
            Source.get().parse(vod.setFlags());
            return Result.vod(vod);
        } else if (isSpider(site)) {
            Spider spider = site.recent().spider();
            // 谁排第一谁做主线路：detailContent 之前把该站点的自定义线路
            // 顺序传给爬虫（无顺序/普通爬虫无此方法时静默跳过）。
            FlagOrder.passToSpider(key, spider);
            Result result = readSpiderResult("detail", spider.detailContent(Arrays.asList(id)));
            Source.get().parse(result.getVod().setFlags());
            return result;
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("ac", ac(site.getType()));
            params.put("ids", id);
            Result result = callResult(site, params, "detail");
            Source.get().parse(result.getVod().setFlags());
            return result;
        }
    }

    @NonNull
    public static Result playerContent(@NonNull String key, @NonNull String flag, @NonNull String id) throws Exception {
        return playerContent(key, flag, id, false);
    }

    /**
     * 线路测速专用解析：与正常播放走同一条 playerContent 链路（爬虫内
     * 解析出真实直链，如 TeGou 的 parse_api、DuBoKu 的播放页解析），但
     * 不 Source.stop()、不启动磁力/YouTube 等重型 extractor，避免打扰
     * 当前播放；非 http(s) 结果原样返回由测速判失败。结果仍 needParse
     * （要 WebView 嗅探/解析接口）时测速直接标 —，不在后台嗅探。
     */
    @NonNull
    public static Result playerContentForSpeed(@NonNull String key, @NonNull String flag, @NonNull String id) throws Exception {
        return playerContent(key, flag, id, true);
    }

    @NonNull
    private static Result playerContent(@NonNull String key, @NonNull String flag, @NonNull String id, boolean forSpeed) throws Exception {
        SpiderDebug.log("player", "key=%s,flag=%s,id=%s%s", key, flag, id, forSpeed ? " (speed)" : "");
        Site site = VodConfig.get().getSite(key);
        if (!forSpeed) Source.get().stop();
        if (site.getType() == 3) {
            String playerContent = site.recent().spider().playerContent(flag, id, VodConfig.get().getFlags());
            SpiderDebug.log("player", playerContent);
            Result result = Result.fromJson(playerContent);
            if (result.getFlag().isEmpty()) result.setFlag(flag);
            result.setUrl(fetch(result, forSpeed));
            result.setHeader(site.getHeader());
            result.setKey(key);
            return result;
        } else if (site.getType() == 4) {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("play", id);
            params.put("flag", flag);
            String playerContent = call(site, params);
            SpiderDebug.log("player", playerContent);
            Result result = Result.fromJson(playerContent);
            if (result.getFlag().isEmpty()) result.setFlag(flag);
            result.setUrl(fetch(result, forSpeed));
            result.setHeader(site.getHeader());
            result.setKey(key);
            return result;
        } else if (site.isEmpty() && "push_agent".equals(key)) {
            Result result = new Result();
            result.setUrl(id);
            result.setKey(key);
            result.setParse(0);
            result.setFlag(flag);
            result.setUrl(fetch(result, forSpeed));
            SpiderDebug.log("player", result.toString());
            return result;
        } else {
            Result result = new Result();
            result.setUrl(id);
            result.setKey(key);
            result.setFlag(flag);
            result.setHeader(site.getHeader());
            result.setPlayUrl(site.getPlayUrl());
            result.setParse(Sniffer.isVideoFormat(id) && result.getPlayUrl().isEmpty() ? 0 : 1);
            result.setUrl(fetch(result, forSpeed));
            SpiderDebug.log("player", result.toString());
            return result;
        }
    }

    /** 测速时只对 http(s) 地址做 extractor fetch（Video 嗅探标记等），磁力/推送等重型提取跳过。 */
    private static String fetch(Result result, boolean forSpeed) throws Exception {
        String url = result.getUrl().v();
        if (forSpeed && !url.startsWith("http://") && !url.startsWith("https://")) return url;
        return Source.get().fetch(result);
    }

    @NonNull
    public static Result searchContent(@NonNull Site site, @NonNull String keyword, boolean quick, @NonNull String page) throws Exception {
        SpiderDebug.log("search", "site=%s,keyword=%s,quick=%s,page=%s", site.getName(), keyword, quick, page);
        boolean hasPage = !page.equals("1");
        Result result;
        if (isSpider(site)) {
            String body = hasPage ? site.spider().searchContent(keyword, quick, page) : site.spider().searchContent(keyword, quick);
            result = readSpiderResult("search", body);
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("wd", keyword);
            params.put("quick", String.valueOf(quick));
            params.put("extend", "");
            if (hasPage) params.put("pg", page);
            result = fetchPic(site, callResult(site, params, "search"));
        }
        for (Vod vod : result.getList()) vod.setSite(site);
        return result;
    }

    @NonNull
    public static Result action(@NonNull String key, @NonNull String action) throws Exception {
        Site site = VodConfig.get().getSite(key);
        SpiderDebug.log("action", "key=%s,action=%s", key, action);
        if (site.getType() == 3) return Result.fromJson(site.recent().spider().action(action));
        if (site.getType() == 4) return Result.fromJson(OkHttp.string(action));
        return Result.empty();
    }

    @NonNull
    public static Result fetchPic(@NonNull Site site, @NonNull Result result) throws Exception {
        if (site.getType() > 2 || result.getList().isEmpty() || !result.getVod().getPic().isEmpty()) return result;
        ArrayList<String> ids = new ArrayList<>();
        boolean empty = site.getCategories().isEmpty();
        for (Vod item : result.getList()) if (empty || site.getCategories().contains(item.getTypeName())) ids.add(item.getId());
        if (ids.isEmpty()) return result.clear();
        ArrayMap<String, String> params = new ArrayMap<>();
        params.put("ac", ac(site.getType()));
        params.put("ids", TextUtils.join(",", ids));
        try (Response response = OkHttp.newCall(site.getApi(), site.getHeader(), params).execute()) {
            result.setList(parseResult(site, response.request().url(), response.body().string()).getList());
            return result;
        }
    }

    private static void setTypes(@NonNull Site site, @NonNull Result result) {
        result.getTypes().stream().filter(type -> result.getFilters().containsKey(type.getTypeId())).forEach(type -> type.setFilters(result.getFilters().get(type.getTypeId())));
        if (site.getCategories().isEmpty()) return;
        Map<String, Class> typeByName = new HashMap<>();
        result.getTypes().forEach(type -> typeByName.put(type.getTypeName(), type));
        List<Class> types = site.getCategories().stream().map(typeByName::get).filter(Objects::nonNull).toList();
        if (!types.isEmpty()) result.setTypes(types);
    }
}
