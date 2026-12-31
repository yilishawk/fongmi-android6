# FongMi TV b6（Android 6 适配版）

基于 [FongMi/TV](https://github.com/FongMi/TV) 的个人适配分支，最低支持 **Android 6.0（API 23）**，包名带 `.b6` 后缀（`com.fongmi.android.tv.b6`），可与原版共存安装。主要在电视上使用，也提供手机版。

**App 本身不内置或提供任何内容来源。** 外部内容需自行配置订阅，也可打开本地媒体文件或推送媒体网址。配置格式与 Spider 接口见上游文档：[使用与开发指南](https://fongmi.github.io/TV/)。

当前正式版：**5.6.3 (597)**。

## 安装

从 [Releases](https://github.com/yilishawk/fongmi-android6/releases) 下载对应 APK：

| 设备 | APK |
| --- | --- |
| 电视（64 位） | `leanback-arm64_v8a-b6.apk` |
| 电视（32 位，如小米 MiTV4 等老电视） | `leanback-armeabi_v7a-b6.apk` |
| 手机（64 位） | `mobile-arm64_v8a-b6.apk` |
| 手机（32 位） | `mobile-armeabi_v7a-b6.apk` |

装错 ABI 会安装失败，按设备实际支持的 ABI 选择。正式版可通过应用内更新升级；点按设置里的版本号手动检查更新时，会同时列出最新正式版与最新测试包（Pre-release）供选择安装，不用再去 GitHub 手动下载。测试包与当前正式版同 versionCode，可覆盖安装；下一正式版 versionCode 更高，装了测试包也能通过更新切回正式版。

## b6 新增功能

### 首页与分类

- **合并首页**：启动即进入合并首页，顶部一排「首页 + 全部分类」页签，带爬虫名与时钟；左右移动预览分类，点「首页」或爬虫名打开爬虫列表，工具栏在分类页自动隐藏。爬虫列表快速弹出。
- **首页内展开筛选**：停在分类页签（如电视剧）按一次 OK，筛选直接在首页内展开，首页/分类页签保留，左移即可回首页，不用跳页再返回；再按 OK、菜单键或返回键收起。筛选选择按分类保留，切走再回来不丢失，翻页带已选条件。
- **分类页一排布局**：完整分类页的爬虫名与分类标题同一排；从首页进分类页落到当前分类并直接呼出筛选。
- **隐藏站点**：设置 → 点播首页站点弹窗里可隐藏某个爬虫（电视版点眼睛图标进入隐藏模式后勾选，手机版点站点旁眼睛图标）；隐藏后站点列表不显示、不参与全局搜索与换源，需要时在同一弹窗恢复显示。当前首页站点不能隐藏，需先切换站点。

### 线路：渐进补充、测速与排序

- **渐进补线路**：支持该协议的融合爬虫先返回主线路开始播放，其余来源的线路在后台陆续追加，不打断播放、不抢焦点。普通爬虫/jar 不受影响，仍按原方式一次性出线路。
- **线路测速开关**（设置 → 播放设置 → 线路测速，默认关）：开启时每条线路旁显示速度；需要解析/解密的地址会先走正常播放解析链再测速，只有 WebView 嗅探类线路显示「-」。关闭后不测速、不显示速度。
- **自动按速度排序**：测速开启时才显示该开关（默认关）。开启后线路按速度从快到慢自动重排；关闭时保持自定义顺序。
- **自定义线路顺序**：按站点保存、跨片子记忆。电视版在详情页长按线路进入排序模式（线路名前出现 ↕），方向键移动位置，OK 或返回保存；手机版长按拖动。排第一的线路默认播放，融合爬虫还会用它做主搜索源；手动切换线路后不会被自动跳回。

### 播放

- **MPV 智能去广**：MPV 引擎通过本地代理删除检测到的插播广告段（通用结构检测，不针对特定域名）；无法安全删除时退到快进跳过。每集提示一次「智能去广：已剔除 N 段插播」，可在设置中关闭提示。
- **弹幕**：设置 → 播放设置 → 弹幕，含弹幕加载、搜索接口、自动搜索、爬虫优先；搜索接口支持 `{name}`/`{episode}` 占位符的 GET 地址（或 POST 参数），返回 `[{name,url}]` 列表。字号、透明度、密度、显示类型等外观在播放页弹幕面板里调整，实时生效。
- **屏显设置（OSD）**：标题、分辨率、时间、进度、网速五项可单独开关，默认全关；控制栏显示时常驻屏显自动隐藏。
- **磁力/迅雷**：元数据与子任务等待延长到 30 秒，超时明确报错。
- 播放引擎为 EXO 与 MPV 两种。
- **外部播放器**：播放时选「其它」会弹出应用内播放器列表（图标+名称），电视遥控上下移动、OK 直接调用所选外部播放器（如 mpv-android）播放同一地址，不再依赖系统选择器（部分电视的系统选择器遥控无反应）。

### 嗅探规则（rules）

爬虫返回 `parse: 1`（非直链）时，壳子开 WebView 嗅探，默认只认带 `.m3u8/.mp4/.mkv/.flv/.mp3/.m4a/.aac/.mpd` 等特征的链接。嗅探链接没有这些特征时，在**订阅配置顶层**加 `rules`（不在 jar 代码里），改完手动更新配置即生效，不用发版。例如嗅探链接形如 `https://cdn.xxx.com/play/abc123?token=...`：

```json
"rules": [
  {"name": "某某站", "hosts": ["cdn.xxx.com"], "regex": ["/play/"], "exclude": [".js", ".css"]}
]
```

- `hosts`：嗅探链接的域名，按域名匹配规则；同一域名只取第一条命中的规则，`regex`/`exclude`/`script` 要写在同一条里。
- `regex`：链接里能区分视频的那一段（子串或正则均可），命中即认定为视频直链，不再看后缀。
- `exclude`：排除项，链接带 `.js`/`.css` 等就直接排除，防止误嗅到脚本、样式文件。
- `script`（可选）：给该域名注入脚本辅助嗅探。

jar 侧只决定要不要嗅探：返回 `parse: 1` 触发嗅探；若爬虫能自己解析出真实地址，返回 `parse: 0` + 直链即可绕过嗅探。

### 配置与缓存

- **本地配置缓存**：订阅配置缓存在本地，启动先读缓存快速进入，后台静默检查更新，有变化时提示「配置有更新，下次启动生效」；断网也能用缓存启动。缓存不在缓存目录里，清理缓存不会删配置。
- **手动更新配置**：设置里的「更新配置」强制拉取最新配置，并强制刷新 Spider jar（即使配置内容没变、订阅里没写 jar 校验值），显示「已更新/已是最新」、jar 短哈希与上次检查时间，方便确认新 jar 是否真的加载。
- **自动清理缓存**：启动时后台按白名单清理（迅雷下载、EPG、旧 jar、字幕、调试日志等），阈值可设关/512MB/1GB/2GB，默认 1GB；不碰历史、收藏、配置与登录状态。

### 版本识别

- 设置中显示完整版本号（如 `5.6.3 (597)`），点按版本号立即反馈是否为最新；更新弹窗显示新旧版本与更新内容，每个正式版都填写更新说明。

## 线路融合 jar 怎么写（渐进补线路协议）

普通爬虫不用改。只有想把多个来源融合成一个站点、先出主线路再陆续补其余线路时，才需要实现本协议；不支持的壳子/jar 仍按原方式一次性返回全部线路。

### 壳子与 jar 的约定

1. **探测支持**：jar 反射调用爬虫基类的 `b6ProgressiveSupported()`，返回 `true` 才启用渐进模式；方法不存在或返回 false 时，等待全部来源（设总时限）后一次性返回。
2. **主线路先行**：`detailContent` 先用展示源（或用户自定义顺序排第一的来源）搜索并返回详情，vod 对象带 `"b6_progressive":"<token>"`，当次 `vod_play_from`/`vod_play_url` 只放主线路组。展示源自己的线路必须保留并默认排第一，不能只做展示、不能被副源挤掉；主源无结果时按顺序落到下一个来源。
3. **后台补线路**：其余来源后台并行搜索（按片名+年份+类型匹配，避免同名错片），完成一组就入队。每个副源设单独时限，首个搜索页失败就放弃该源，不要串行重试拖住详情。
4. **轮询取增量**：壳子详情显示后约每 500ms（上限约 30s）反射调用爬虫的 `public String progressiveLines(String token)`。每次只返回本次新到的线路组，格式：

   ```json
   {"done":false,"vod_play_from":"组A$$$组B","vod_play_url":"第1集$地址#第2集$地址$$$第1集$地址"}
   ```

   全部补完（或超时放弃慢源）时返回 `{"done":true}` 停止轮询。token 状态建议放静态注册表，不要只绑实例字段；带 token 的详情不要缓存。
5. **自定义顺序**：壳子在 `detailContent` 前反射调用 `public void b6SetFlagOrder(String json)`（json 为用户保存的线路名顺序数组）。排第一的来源做主搜索源；没有该方法的爬虫会被静默跳过。线路名匹配要兼容纯名与带装饰的名。
6. **播放分发**：融合爬虫的集数 id 带来源前缀（如 `DB|`、`CZ|`），`playerContent` 按前缀委托回原来源爬虫解析，不要复制各来源的搜索/域名逻辑——原爬虫改域名，融合线路与原站点同时生效。
7. **测速兼容**：带前缀的集数 id 不是直链，壳子测速会先走该爬虫正常的 `playerContent` 解析链再测，jar 侧不用为测速做特殊处理。

### 最小骨架（伪代码）

```java
public class FusionSpider extends Spider {
    private volatile List<String> flagOrder = Collections.emptyList();
    private static final Map<String, Queue<String[]>> PENDING = new ConcurrentHashMap<>();
    private static final Set<String> DONE = ConcurrentHashMap.newKeySet();

    public void b6SetFlagOrder(String json) { /* 解析线路名顺序存 flagOrder */ }

    private boolean progressiveSupported() {
        try {
            Method m = Spider.class.getDeclaredMethod("b6ProgressiveSupported");
            return Boolean.TRUE.equals(m.invoke(this));
        } catch (Throwable e) { return false; }
    }

    public String detailContent(List<String> ids) {
        // 1) 按 flagOrder 选主源（无顺序时展示源第一），搜索匹配片名+年份
        // 2) 不支持渐进：等全部副源（总时限内）一次性拼 vod_play_from/url 返回
        // 3) 支持渐进：生成 token，后台并行跑副源，完成一组入 PENDING 队列
        //    返回主线路 vod，并带 "b6_progressive": token
    }

    public String progressiveLines(String token) {
        // 取出队列中已完成的组拼成 {done, vod_play_from, vod_play_url} 返回；
        // 队列空且未完成返回 {"done":false}，全部完成返回 {"done":true}
    }

    public String playerContent(String flag, String id, List<String> vipFlags) {
        // 按 id 前缀委托给对应来源爬虫的 playerContent
    }
}
```

## 与上游的关系

本仓库与上游 FongMi/TV 无共同祖先，上游更新按需选择性移植、逐项在真机验证后合入，不做整体合并。上游原有功能（分类筛选、搜索、播放记录、收藏、直播列表、DLNA、画中画等）保留，实际能力依配置、媒体、播放引擎与设备而异。

开发约定：修复与新功能先走分支、打包测试包真机验证，通过后再合入 `main` 发正式版。

## 构建

正式版与测试包由 GitHub Actions 手动触发构建，一次产出 leanback/mobile × arm64_v8a/armeabi_v7a 共 4 个 APK 及应用内更新用的 `leanback.json`/`mobile.json`。本地构建需要 JDK、Android SDK 及 `app/libs/` 下的配套 AAR（未全部纳入 Git），单纯 clone 不保证可直接编译出完整播放器。

`app/src/main/` 为共用逻辑，`app/src/leanback/`、`app/src/mobile/` 为各自的 UI。
