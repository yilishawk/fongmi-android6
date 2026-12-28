package com.github.catvod.crawler;

import android.content.Context;

import com.github.catvod.net.OkHttp;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import okhttp3.Dns;
import okhttp3.OkHttpClient;

public abstract class Spider {

    public String siteKey;

    public static Dns safeDns() {
        return OkHttp.dns();
    }

    public static OkHttpClient client() {
        return OkHttp.client();
    }

    public void init(Context context) throws Exception {
    }

    public void init(Context context, String extend) throws Exception {
        init(context);
    }

    public String homeContent(boolean filter) throws Exception {
        return "";
    }

    public String homeVideoContent() throws Exception {
        return "";
    }

    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        return "";
    }

    public String detailContent(List<String> ids) throws Exception {
        return "";
    }

    public String searchContent(String key, boolean quick) throws Exception {
        return "";
    }

    public String searchContent(String key, boolean quick, String pg) throws Exception {
        return "";
    }

    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        return "";
    }

    public String liveContent(String url) throws Exception {
        return "";
    }

    public boolean manualVideoCheck() throws Exception {
        return false;
    }

    public boolean isVideoFormat(String url) throws Exception {
        return false;
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        return null;
    }

    public String action(String action) throws Exception {
        return null;
    }

    /**
     * 壳子是否支持详情二次刷新补线路（b6_progressive 协议）。
     * jar 反射探测本方法：返回 true 才在 detailContent 里带
     * {@code "b6_progressive":"<token>"} 并后台加载其余线路组。
     */
    public boolean b6ProgressiveSupported() {
        return true;
    }

    /**
     * 详情二次刷新补线路：壳子在详情显示后约 500ms 轮询本方法（上限约 30s），
     * 返回 {@code {"done":bool,"vod_play_from":"组A$$$组B","vod_play_url":"集...$$$集..."}}，
     * 只含新增线路组，done=true 表示补完。默认无补线路，直接 done。
     */
    public String progressiveLines(String token) throws Exception {
        return "{\"done\":true}";
    }

    public void destroy() {
    }
}
