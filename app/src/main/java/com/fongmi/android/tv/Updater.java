package com.fongmi.android.tv;

import android.os.Build;
import android.text.TextUtils;
import android.view.View;

import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.impl.UpdateListener;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.dialog.UpdateDialog;
import com.fongmi.android.tv.utils.Download;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.Github;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.PermissionUtil;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Task;
import com.github.catvod.crawler.DebugLogStore;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Path;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

public class Updater implements Download.Callback, UpdateListener {

    private static final String BASE_APP_ID = "com.fongmi.android.tv";

    // ⚠ download 不是 final：API ≤ 23 首次下载前要先拿到 WRITE_EXTERNAL_STORAGE，权限到手后
    // 下载目标会从私有 cache 变成公共 Download/（而 Download 的目标在构造时就固定了）⇒ 必须重建。
    private Download download;
    private UpdateDialog dialog;
    private FragmentActivity activity;
    // 这次检查是不是用户手动点「版本」触发的（force()）。自动检查（HomeActivity 启动时，
    // Setting.getUpdate() 默认 true）失败**不弹**提示 —— 否则每次开机都要打扰一次；
    // 手动检查才把失败原因摆出来。两条路径都会写 DebugLogStore。
    private boolean manual;
    // 测试渠道：手动检查时选中的包（正式版 / 测试包）。selectedUrl 为空 = 走旧的 latest 正式版地址。
    private Release formal;
    private Release test;
    private String selectedUrl;
    private boolean formalIsTest;

    private static class Release {
        String tag;
        String name;
        String desc;
        String published;
        String apkUrl;
        int code;
    }

    private Updater() {
        this.download = Download.create(getDownloadUrl(), getFile());
    }

    public static Updater create() {
        return new Updater();
    }

    private File getFile() {
        // ⭐ API ≤ 23：安装器只认 file://，而且它拿到 URI 之后是 `new File(uri.getPath())`
        // **自己按路径读文件**（AOSP PackageInstallerActivity，详见 FileUtil.openFile 的注释）
        // ⇒ 包必须落在安装器读得到的地方。应用私有目录和 Android/data/<pkg> 都不行，
        // 只有共享外部存储的公共目录可以（判据集中在 FileUtil.getInstallStagingDir）。
        // 有写权限就直接下到那里，**一次拷贝都不需要**；没有就退回私有目录，
        // 安装前再由 FileUtil 兜底搬运（搬不动就保持旧行为，不额外制造故障面）。
        File dir = FileUtil.getInstallStagingDir();
        return dir == null ? Path.cache("update.apk") : new File(dir, "update.apk");
    }

    /**
     * 更新检测用的 release JSON 地址。
     *
     * 2026-10-02 起**也套加速前缀**（原来是直连）。原因见 getDownloadUrl 的注释：
     * 实测直连 github.com 时 json 与 APK 是一起挂的，症结在域不可达而不是 json 特有。
     */
    private String getJson() {
        return applyProxy(Github.getJson(BuildConfig.FLAVOR));
    }

    private String getApk() {
        return Github.getApk(BuildConfig.FLAVOR + "-" + getAbi() + getCoexistSuffix());
    }

    private String getAbi() {
        return android.os.Process.is64Bit() ? "arm64_v8a" : "armeabi_v7a";
    }

    /**
     * 共存包名后缀 -> 资产文件名后缀。
     *
     * 包名后缀（applicationIdSuffix）与 CI 产出的 APK 文件名后缀同源，都来自 -PcoexistSuffix，
     * 规则也一样：去掉前导点、改成前导横线（.b6 -> -b6；见 workflow 的 APK_SUFFIX 与
     * buildSrc 的 AbiApkPackaging.apkSuffix()）。
     * 这样资产名不用把 "b6" 写死在 App 里；不带后缀的构建（applicationId 就是基础包名）得到空串。
     */
    private String getCoexistSuffix() {
        String id = BuildConfig.APPLICATION_ID;
        if (!id.startsWith(BASE_APP_ID)) return "";
        return id.substring(BASE_APP_ID.length()).replace('.', '-');
    }

    /**
     * 套上用户配置的加速前缀。
     *
     * gh-proxy 这类服务是「URL 前缀」而不是 HTTP/SOCKS 代理：
     * https://gh-proxy.org/https://github.com/&lt;owner&gt;/&lt;repo&gt;/releases/download/...
     * 所以这里是字符串拼接，不能走 OkHttp 的 ProxySelector。
     *
     * 前缀为空 ⇒ 原样返回，行为与「没有这个功能」逐字节一致（零回归）。
     */
    private String applyProxy(String url) {
        String proxy = normalizeProxy(Setting.getUpdateProxy());
        return TextUtils.isEmpty(proxy) ? url : proxy + url;
    }

    /**
     * 下载用的最终 URL：APK 地址 + 加速前缀。
     *
     * ⚠ 范围变更（2026-10-02）：原先只有这里套前缀，检测用的 release JSON 不套
     * （2026-09-30 拍板）。但 2026-10-02 实测（`.gradle-user/proxytest.py`）：
     * 直连 `github.com` 时 **json 与 APK 一起超时**（各 0/2）⇒ 症结是**整个域不可达**，
     * 不是 json 特有；同一个前缀 + json 实测 200（gh-proxy.com / ghfast.top / ghproxy.net）。
     * 所以 json 现在也走 applyProxy（见 getJson），两条链路同构。
     */
    private String getDownloadUrl() {
        return TextUtils.isEmpty(selectedUrl) ? applyProxy(getApk()) : applyProxy(selectedUrl);
    }

    private String normalizeProxy(String proxy) {
        String value = proxy == null ? "" : proxy.trim();
        if (TextUtils.isEmpty(value)) return "";
        return value.endsWith("/") ? value : value + "/";
    }

    public Updater force() {
        manual = true;
        // 点击「版本」必须立刻有可见反馈，并带上当前包的辨认信息（versionName 固定，
        // 真正区分包的是 versionCode）。
        Notify.show(ResUtil.getString(R.string.update_check_detail, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        Setting.putUpdate(true);
        return this;
    }

    public void start(FragmentActivity activity) {
        // 手动检查不受「自动检查更新」偏好拦截（force() 虽已置 true，这里再兜底，
        // 避免偏好被关时点击版本毫无反应）。
        if (!manual && !Setting.getUpdate()) return;
        Task.execute(() -> doInBackground(activity));
    }

    private void doInBackground(FragmentActivity activity) {
        // 手动检查：同时列最新正式版 + 最新测试包供选择（测试渠道）。
        // 自动检查保持旧行为：只看正式版、只有更高 versionCode 才提示，避免每次启动打扰。
        if (manual && checkChannels(activity)) return;
        try {
            JSONObject object = new JSONObject(OkHttp.string(getJson()));
            String name = object.optString("name");
            String desc = object.optString("desc");
            int code = object.optInt("code");
            // 2026-10-01：原来是直接 return（静默）。用户点「版本」后只看到「正在检测更新…」，
            // 之后什么都不发生，分不清是「已是最新」还是「请求失败」。这里补一句明确反馈。
            // 注意：**不要**在这里动 Setting.putUpdate —— 那是持久化的「自动检查更新」偏好
            // （只有 UpdateDialog 的 onCancel 才置 false），在此置 false 会把用户的自动检查一并关掉。
            if (code <= BuildConfig.VERSION_CODE) {
                // 只有手动检查才提示「已是最新」（自动检查每次启动都弹是打扰），
                // 且带当前版本号，用户能确认自己装的是哪个包。
                if (manual) App.post(() -> Notify.show(ResUtil.getString(R.string.update_latest_detail, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)));
                return;
            }
            App.post(() -> show(activity, name, code, desc));
        } catch (Exception e) {
            e.printStackTrace();
            // 2026-10-02：原来是纯静默（只有 printStackTrace）⇒ 用户分不清「已是最新」和「请求失败」。
            // 现在失败**一定**落 DebugLogStore（9978 /debug/logs 可查，带 URL 与异常）；
            // 手动点「版本」时再弹一句提示（自动检查不弹，避免每次启动打扰）。
            DebugLogStore.add("update", "check failed url=" + getJson() + " error=" + e);
            if (manual) App.post(() -> Notify.show(Notify.getError(R.string.update_failed, e)));
        }
    }

    /**
     * 测试渠道：Releases API 取最新正式版与最新测试包（pre-release），弹窗二选一。
     * versionCode 策略：测试包与当前正式版同号（分支不抬号），同号可覆盖安装，
     * 正式↔测试双向切换；下一正式版抬号后更高，装了测试包也能更新切回。
     * 低于已装 versionCode 的包系统不允许覆盖，选中时直接提示、不下载。
     * API 不可达时返回 false，退回旧的 latest 正式版检测。
     */
    private boolean checkChannels(FragmentActivity activity) {
        try {
            JSONArray releases = new JSONArray(fetchReleases());
            Release foundFormal = null;
            Release foundTest = null;
            for (int i = 0; i < releases.length() && (foundFormal == null || foundTest == null); i++) {
                JSONObject item = releases.optJSONObject(i);
                if (item == null || item.optBoolean("draft")) continue;
                Release release = parseRelease(item);
                if (release == null) continue;
                if (item.optBoolean("prerelease")) {
                    if (foundTest == null) foundTest = release;
                } else if (foundFormal == null) {
                    foundFormal = release;
                }
            }
            if (foundFormal == null && foundTest == null) return false;
            formal = foundFormal;
            test = foundTest;
            // 只有测试包时把它放确认按钮，避免确认按钮指向不存在的正式版。
            if (formal == null) {
                formal = test;
                test = null;
                formalIsTest = true;
            }
            App.post(() -> showChannels(activity));
            return true;
        } catch (Exception e) {
            DebugLogStore.add("update", "channel check failed error=" + e);
            return false;
        }
    }

    private String fetchReleases() throws Exception {
        try {
            return OkHttp.string(Github.RELEASES_API);
        } catch (Exception e) {
            // 直连 api.github.com 不通时再试用户配置的加速前缀。
            if (TextUtils.isEmpty(Setting.getUpdateProxy())) throw e;
            return OkHttp.string(applyProxy(Github.RELEASES_API));
        }
    }

    private Release parseRelease(JSONObject item) {
        String apkName = BuildConfig.FLAVOR + "-" + getAbi() + getCoexistSuffix() + ".apk";
        String jsonName = BuildConfig.FLAVOR + ".json";
        String apkUrl = null;
        String jsonUrl = null;
        JSONArray assets = item.optJSONArray("assets");
        if (assets == null) return null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) continue;
            if (apkName.equals(asset.optString("name"))) apkUrl = asset.optString("browser_download_url");
            if (jsonName.equals(asset.optString("name"))) jsonUrl = asset.optString("browser_download_url");
        }
        if (TextUtils.isEmpty(apkUrl)) return null;
        Release release = new Release();
        release.tag = item.optString("tag_name");
        release.name = release.tag;
        release.desc = item.optString("body");
        release.published = item.optString("published_at");
        release.apkUrl = apkUrl;
        // 包内 versionCode 以该 release 的 <flavor>.json 为准（CI 生成），拿不到则按 0 处理、选中时提示。
        if (!TextUtils.isEmpty(jsonUrl)) {
            try {
                JSONObject meta = new JSONObject(OkHttp.string(applyProxy(jsonUrl)));
                release.code = meta.optInt("code");
                if (!TextUtils.isEmpty(meta.optString("name"))) release.name = meta.optString("name");
                if (!TextUtils.isEmpty(meta.optString("desc"))) release.desc = meta.optString("desc");
            } catch (Exception e) {
                DebugLogStore.add("update", "channel meta failed tag=" + release.tag + " error=" + e);
            }
        }
        return release;
    }

    private String describe(String label, Release release) {
        if (release == null) return "";
        String date = release.published == null ? "" : release.published.replace("T", " ").replace("Z", "");
        StringBuilder sb = new StringBuilder();
        sb.append("【").append(label).append("】").append(release.name)
                .append(" (").append(release.code).append(") ").append(release.tag);
        if (!TextUtils.isEmpty(date)) sb.append("\n").append(date);
        if (!TextUtils.isEmpty(release.desc)) sb.append("\n").append(release.desc.trim());
        return sb.toString();
    }

    private void showChannels(FragmentActivity activity) {
        if (activity == null || activity.isFinishing()) return;
        dismiss();
        this.activity = activity;
        String title = ResUtil.getString(R.string.update_choose, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE);
        StringBuilder desc = new StringBuilder();
        desc.append(describe(ResUtil.getString(formalIsTest ? R.string.update_test : R.string.update_formal), formal));
        if (test != null) {
            if (desc.length() > 0) desc.append("\n\n");
            desc.append(describe(ResUtil.getString(R.string.update_test), test));
        }
        UpdateDialog created = UpdateDialog.create().title(title).desc(desc.toString()).listener(this);
        if (formal != null) created.confirmText(ResUtil.getString(formalIsTest ? R.string.update_test : R.string.update_formal));
        if (test != null) created.testText(ResUtil.getString(R.string.update_test));
        dialog = created.show(activity);
    }

    private void show(FragmentActivity activity, String version, int code, String desc) {
        if (activity == null || activity.isFinishing()) return;
        dismiss();
        this.activity = activity;
        // 标题带新版 versionCode 与当前版本：versionName 长期固定（如 5.6.3），
        // 只显示它分不清是哪个包。
        String title = ResUtil.getString(R.string.update_version_detail, version, code, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE);
        dialog = UpdateDialog.create().title(title).desc(desc).listener(this).show(activity);
    }

    @Override
    public void onConfirm(View view) {
        if (formal != null && !select(view, formal)) return;
        startDownload(view);
    }

    @Override
    public void onTest(View view) {
        if (test != null && select(view, test)) startDownload(view);
    }

    /** 选中一个包：低于已装 versionCode 无法覆盖安装，直接提示；同号/更高可装。 */
    private boolean select(View view, Release release) {
        if (release.code > 0 && release.code < BuildConfig.VERSION_CODE) {
            Notify.show(ResUtil.getString(R.string.update_downgrade, release.code, BuildConfig.VERSION_CODE));
            return false;
        }
        selectedUrl = release.apkUrl;
        return true;
    }

    private void startDownload(View view) {
        view.setEnabled(false);
        // ⭐ API ≤ 23：装包必须经过**共享外部存储的公共目录**（见 FileUtil.getInstallStagingDir）——
        // 应用私有目录和 Android/data/<pkg> 安装器都读不到，下完了也装不上。而写公共目录需要
        // WRITE_EXTERNAL_STORAGE。所以先要权限；要不到也继续走（退回私有目录，
        // 至少不改变"能下、能提示"的既有行为）。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N && !Setting.hasFileAccess() && activity != null && !activity.isFinishing()) {
            PermissionUtil.requestFile(activity, granted -> prepareDownload());
            return;
        }
        prepareDownload();
    }

    /** 权限到手后下载目标可能变了 ⇒ 重建 Download 再开始下（目标在构造时固定，不能复用）。 */
    private void prepareDownload() {
        download = Download.create(getDownloadUrl(), getFile());
        download.start(this);
    }

    @Override
    public void onCancel(View view) {
        Setting.putUpdate(false);
        download.cancel();
        dismiss();
    }

    private void dismiss() {
        try {
            if (dialog != null) dialog.dismiss();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void progress(int progress) {
        if (dialog != null) dialog.setProgress(progress);
    }

    @Override
    public void error(String msg) {
        Notify.show(msg);
        dismiss();
    }

    @Override
    public void success(File file) {
        FileUtil.openFile(file);
        dismiss();
    }
}
