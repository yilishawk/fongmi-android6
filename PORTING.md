# FongMi/TV 上游移植清单（目标 5.9.5 / 0d3bfd6）

- 基线：yilishawk/fongmi-android6 `main` d19862c（5.6.3 / versionCode 585），升级分支 `upgrade/upstream-5.9.5`
- 范围：上游 `fongmi` 分支 2026-10-01 ~ 2026-12-18 共 247 个提交（2026-09-29 导入之后；上游 09-29~09-30 无提交）
- 分档为按标题与已知依赖的初分：A=小修复候选，B=功能/UI 需评估，C=架构/依赖/运行时整批评估，D=跳过。移植每个提交前仍须看 diff，确认不依赖 2026-10-19 的模块化运行时架构、不引入 API 24+ 调用。


## 已移植（16）

| # | 日期 | 上游 SHA | 标题 | 备注 |
|---|---|---|---|---|
| 32 | 2026-10-21 | `f405ed0` | Fix stale artwork when switching VOD playback | 2026-12-18 已进 main |
| 47 | 2026-10-23 | `2e6916b` | Fix category filters after folder navigation | 2026-12-18 已进 main |
| 76 | 2026-10-30 | `52109df` | Resolve HTTP STRM targets without filename headers | 2026-12-18 已进 main |
| 123 | 2026-11-20 | `b5bdc7b` | Separate playback artwork from history posters | 2026-12-18 已进 main |
| 131 | 2026-11-28 | `0a74906` | Disable automatic gzip in the local HTTP server | 2026-12-18 已进 main |
| 137 | 2026-12-01 | `8e8c54f` | Resolve relative VOD cover URLs | 2026-12-18 已进 main |
| 39 | 2026-10-22 | `b8f9032` | Restore per-station live channel history | 2026-12-20 核对：b6 从未引入 mRestoreChannel/findChannelPosition，已是修复后状态，无需改代码 |
| 56 | 2026-10-25 | `27f07e2` | Fix filter scroll | 2026-12-20 核对：b6 已等价（dialog_filter.xml 已是 RecyclerView 且无 nestedScrollingEnabled），无需改代码 |
| 86 | 2026-10-31 | `0c12562` | Fix folder filtering and preserve navigation state | 2026-12-20 第一批移植（取代 2e6916b 的清回退栈做法） |
| 100 | 2026-11-05 | `9aad1f0` | Restore app casting playback progress | 2026-12-20 第一批移植接收端（cast intent 带 history + takeCastHistory）；发送端 CastDialog 上游已重构为 DeviceDialog 体系，b6 结构不同，未移植该部分 |
| 103 | 2026-11-05 | `e13c4a5` | Restore browser client tracking when playback service rebinds | 2026-12-20 第一批移植 |
| 134 | 2026-11-29 | `ee8ea55` | Trim leading and trailing whitespace in VOD descriptions | 2026-12-20 第一批移植（保留 b6 的 HtmlCompat API 23 适配） |
| 202 | 2026-12-13 | `38f3dcf` | Prevent static wallpapers from starting video playback | 2026-12-20 第一批移植 |
| 34 | 2026-10-21 | `1ea1313` | Avoid copying selected files before playback | 2026-12-20 第二批部分移植：DanmakuDialog 空 API 地址防崩、字体导入前请求文件权限、Strm 支持 content:// 直读与大小写不敏感匹配（适配 b6 catvod Path 无 open/readOrThrow）。未移植：FileChooser.getUri 改为不复制原 URI、VideoActivity.push 直传、ExternalPlayback（b6 无此文件且播放链对 content:// 未验证），待文件选择/外部播放整批评估 |
| 66 | 2026-10-28 | `8ec75c1` | Restore local subtitle discovery and VTT upload support | 2026-12-20 第二批部分移植：SubtitleArchive.isSubtitle 公开化、Action 本地文件字幕扩展名统一（含 vtt/ttml/xml/dfxp）、Strm 大小写不敏感。未移植：LocalSubtitleScanner 本地字幕自动发现（b6 无此文件/SiteApi 结构不同）、网页遥控上传（b6 无 remote.js/i18n.js），待字幕/网页遥控整批评估 |
| 127 | 2026-11-24 | `2c7eab8` | Restore TV speed adjustment and remember VOD speed | 2026-12-20 第二批部分移植：TV 端 Cast/Live/Video 倍速按钮上下键 ±0.25 调速（Video 沿用 b6 全局 speed_playback 记忆）、History.getSpeed 非法值回落 NORMAL。未移植：按历史记录记倍速与 initialSpeed 贯通（依赖上游 PlaybackActivity/PlayerManager 新结构，且与 b6 全局倍速记忆冲突），待播放架构整批评估 |

## A-小修复候选（13，均为已延期）

| # | 日期 | 上游 SHA | 标题 | 备注 |
|---|---|---|---|---|
| 24 | 2026-10-20 | `edb5d75` | Stabilize playback cards and separate media headings | 延期：依赖 MediaMetadata.subtitle 标题/副标题分离贯通与网页遥控 remote.js/i18n.js/Remote.java，b6 均无，待播放元数据/网页遥控整批评估 |
| 27 | 2026-10-20 | `c344c8a` | Fix web refresh, return navigation and playback details | 延期：9 个文件 8 个在 b6 不存在（网页遥控 logs/navigation/remote/spider 等资产与 Remote.java），b6 网页 UI 为旧结构，待网页遥控整批评估 |
| 59 | 2026-10-26 | `b7fc366` | Fix shared dialog styling and D-pad scrolling | 延期：SpiderDialog.java 在 b6 不存在，依赖上游 279a74d 的 spider 对话框，须与之一起评估 |
| 70 | 2026-10-30 | `a666d5e` | Fix API 24 compatibility and share failed future creation | 延期：9 个文件里 8 个在 b6 不存在（catvod Net/Runtime/Task/PackageAbi 等属 10-19 模块化架构），b6 无对应 failedFuture 越界点，待 C 档整批评估 |
| 75 | 2026-10-30 | `346f59e` | Coalesce TV seek keys and cancel stale seek sessions | 延期：依赖上游 SeekInput/LiveInput/VodInput，b6 无此输入层，待与播放控制架构一起评估 |
| 81 | 2026-10-31 | `1687c8c` | Cancel pending TV key seeks when controls take over | 延期：同 346f59e，依赖 SeekInput |
| 84 | 2026-10-31 | `506e7cb` | Handle null cache refresh rejections | 延期：quickjs net.js 在 b6 不存在（内置 quickjs 资产结构不同），待爬虫层整批评估 |
| 93 | 2026-11-01 | `aaae92b` | Fix source resolution and native BT playback lifecycle | 延期：16 文件大改，依赖 ThunderRuntime/SourceUrl/TorrentUrl 与新版 VodPlaybackController，b6 无 SourceUrl/TorrentUrl 且迅雷为内置模块，待 BT/源解析整批评估 |
| 101 | 2026-11-05 | `b8beb5d` | Fix playback state and ownership restoration | 延期：依赖网页播放（isWebPlaybackActive）、DiscMenu、isPlaybackCurrent 等上游新播放体系，b6 均无，待播放架构整批评估 |
| 207 | 2026-12-14 | `0cd4d41` | Cancel stale seek gestures when playback sources change | 延期：依赖 BaseInput/TouchInput 输入层（同 346f59e/1687c8c），b6 无此输入层，待播放控制架构一起评估 |
| 223 | 2026-12-17 | `1b30232` | Fix VOD replay and repeat skipping | 延期：依赖新版 VodPlaybackController（onPlaybackSeek/getNativeSkipPlayer 等），b6 控制器结构已分叉 |
| 231 | 2026-12-17 | `bc8111d` | Fix TV mpv.conf directional focus | 延期：b6 设置页布局顺序与上游不同（无 output/danmaku 行），上游焦点 bug 在 b6 未确认存在 |
| 234 | 2026-12-17 | `fd69c90` | Fix fullscreen casting and DLNA discovery | 延期：上游 CastDialog 已是 DeviceDialog 体系，b6 仍是旧 BaseBottomSheetDialog 结构，待投放模块整批评估 |

## B-需评估（92）

| # | 日期 | 上游 SHA | 标题 | 备注 |
|---|---|---|---|---|
| 18 | 2026-10-20 | `97ec363` | Export playback logs as plain text | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 19 | 2026-10-20 | `38aa774` | Support video aspect ratio playback commands | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 20 | 2026-10-20 | `2812e47` | Allow mobile pinch scaling down to 50% with 100% stops | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 23 | 2026-10-20 | `593a9d2` | Share source-scoped live authentication across Exo and mpv | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 25 | 2026-10-20 | `60c7f38` | Persist refreshed device discovery results | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 26 | 2026-10-20 | `fb88e10` | Remove resolution display from TV playback overlays | 逐个评估 |
| 28 | 2026-10-20 | `ed17556` | Resolve untyped sources before ExoPlayer preparation | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 29 | 2026-10-21 | `e2e0eba` | Smooth playback page refresh transitions | 逐个评估 |
| 31 | 2026-10-21 | `0bb768b` | Honor redirect option in shared crawler requests | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 33 | 2026-10-21 | `768e36b` | Allow subtitle scaling up to 400 percent | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 37 | 2026-10-22 | `5957f47` | Place CSP selector beside jar input | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 38 | 2026-10-22 | `b4550c8` | Restrict video scaling gestures to fullscreen playback | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 40 | 2026-10-22 | `0591d49` | Extend crawler networking and live danmaku | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 41 | 2026-10-23 | `2b3396f` | Preserve QuickJS proxy response fields during shrinking | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 42 | 2026-10-23 | `442eee5` | Add shared crawler mapping and isolated JavaScript evaluation | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 43 | 2026-10-23 | `1bd36bf` | Support live timeshift in playback controls | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 44 | 2026-10-23 | `0f1ae66` | Simplify live timeshift request tracking | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 45 | 2026-10-23 | `89b5637` | Refine crawler mapping and script execution helpers | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 49 | 2026-10-24 | `7756700` | Preserve next-episode preloads across seeks | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 50 | 2026-10-24 | `f4ae8d7` | Apply VOD details from playback results | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 52 | 2026-10-25 | `6fbde3d` | Validate MPV C++ runtime before first native load | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 53 | 2026-10-25 | `279a74d` | Add shared dialogs for Java, Python and QuickJS spiders | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 54 | 2026-10-25 | `9f0bb3a` | Report native mpv audio effect application results | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 55 | 2026-10-25 | `62f993c` | Support raw binary HTTP request bodies | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 57 | 2026-10-26 | `91f8666` | Allow local ClearKey next-episode preloading | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 60 | 2026-10-26 | `399e3bc` | Allow DRM next-episode preloading | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 61 | 2026-10-26 | `81755fd` | Return 404 for missing local crawler sources | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 62 | 2026-10-26 | `988ed5e` | Add cryptography using pinned Python Android artifacts | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 63 | 2026-10-26 | `1b1ee22` | Fix Python loading errors and resource cleanup | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 65 | 2026-10-27 | `26eb236` | Remember decoder modes and disable automatic decoder retries | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 69 | 2026-10-30 | `adcad93` | Hide MPV playback engine when its module is not installed | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 71 | 2026-10-30 | `25b716b` | Align crawler APIs and simplify Python and QuickJS integration | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 72 | 2026-10-30 | `51714ce` | Simplify QuickJS proxy URL bridge | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 73 | 2026-10-30 | `b8a5ee3` | Align Python and QuickJS proxy response handling | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 74 | 2026-10-30 | `ff62809` | Fix proxy policy crash when URI host is null | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 77 | 2026-10-30 | `4006adf` | Remove redundant crawler runtime checks | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 78 | 2026-10-30 | `0db8689` | Keep playback speed and danmaku offset temporary | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 79 | 2026-10-30 | `8d90ce0` | Update crawler runtime compatibility profiles | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 82 | 2026-10-31 | `11958f5` | Unify crawler loader lifecycle and cancellation | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 83 | 2026-10-31 | `84e3b5e` | Fix crawler runtime isolation and error propagation | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 88 | 2026-10-31 | `2b5fd6c` | Remove unused QuickJS getPort binding and exports | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 92 | 2026-11-01 | `4144218` | Unify crawler lifecycle and defer destruction until app exit | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 95 | 2026-11-02 | `827ea4d` | Restore legacy spider initialization | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 97 | 2026-11-03 | `0c18cf7` | Remove axis-specific mobile pinch scaling | 逐个评估 |
| 99 | 2026-11-04 | `1bc8247` | Unify frame interpolation settings and playback controls | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 102 | 2026-11-05 | `10a1412` | Keep video sizing and danmaku updates with current playback | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 104 | 2026-11-06 | `2d0cfc7` | Support explicit episode selection from crawler lists | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 105 | 2026-11-09 | `4bbdbce` | Add decoder prewarming option for episode preload | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 106 | 2026-11-09 | `97e0f15` | Include crawler queue time in network deadlines | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 107 | 2026-11-13 | `862cf0e` | Hide TV seek previews before buffering | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 108 | 2026-11-13 | `d569990` | Refresh crawler home categories on request | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 109 | 2026-11-13 | `eec21c6` | Refine crawler dialog styling and preserve the white connection QR card | 爬虫/脚本层，须核对与现有内置 chaquo/quickjs 的接口差异 |
| 110 | 2026-11-13 | `83b6727` | Retain playback service binding across activity recreation | 逐个评估 |
| 115 | 2026-11-13 | `7fcb63c` | Apply frame interpolation changes during playback | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 116 | 2026-11-14 | `cdb8f80` | Enable video decoder fallback for Exo playback | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 117 | 2026-11-14 | `6633b20` | Add advanced playback settings for video and audio tracks | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 119 | 2026-11-15 | `a2703ee` | Refine playback output settings | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 120 | 2026-11-15 | `2d33aee` | Preserve next-episode preloads during playback changes | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 124 | 2026-11-21 | `3eff491` | Align subtitle layout and font selection | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 129 | 2026-11-25 | `d80f10f` | Add local image recognition | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 133 | 2026-11-29 | `896d7bf` | Center subtitle rows in playback browser | 逐个评估 |
| 136 | 2026-12-01 | `be69286` | Improve WebView playback startup and lifecycle | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 140 | 2026-12-02 | `c3d52d4` | Vary R8 names between TV releases | 逐个评估 |
| 143 | 2026-12-02 | `83b4a1e` | Share audio track preferences between ExoPlayer and mpv | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 144 | 2026-12-02 | `d867a95` | Enable progressive live playback for TV channels | 逐个评估 |
| 145 | 2026-12-03 | `1b1504d` | Keep legacy media browsing and media search on mobile | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 146 | 2026-12-03 | `199eb91` | Resolve verified Android lint issues | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 147 | 2026-12-03 | `683a52b` | Adjust TV playback settings layout and focus | 逐个评估 |
| 150 | 2026-12-03 | `41ac3fb` | Simplify the mobile mpv.conf dialog | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 155 | 2026-12-04 | `94a2928` | Align spacing above dialog actions | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 156 | 2026-12-04 | `0403e27` | Extend Thunder media support and refine task handoff | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 161 | 2026-12-05 | `c82f5ef` | Translate DVB and PGS subtitles during playback | 逐个评估 |
| 169 | 2026-12-05 | `3c6b8c5` | Use Trans for realtime Traditional Chinese captions | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 175 | 2026-12-06 | `f9c22cd` | Remove unused playback code and resources | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 178 | 2026-12-06 | `a4eda2e` | Reuse Matroska indexes for prefetched audio subtitles | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 183 | 2026-12-10 | `278891b` | Hide unavailable frame interpolation hint | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 184 | 2026-12-10 | `6217c24` | Configure dialog sizing, return, and fullscreen insets | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 185 | 2026-12-10 | `f483e8c` | Unify OkHttp network clients | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 187 | 2026-12-10 | `2594a67` | Preserve and schedule Cloudflare speech windows | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 188 | 2026-12-10 | `8ae46db` | Align service dialog spacing | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 192 | 2026-12-11 | `6779bf8` | Use shared player APIs for external subtitles | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 193 | 2026-12-12 | `3e78d5f` | Remove unused Thunder SDK patch tool | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 205 | 2026-12-14 | `714f336` | Isolate playback requests and cached media variants | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 206 | 2026-12-14 | `50670a2` | Preserve playback state when mpv falls back for DRM | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 214 | 2026-12-15 | `9d8017b` | Configure playback sources, renderers and media sessions | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 215 | 2026-12-15 | `df9eeb5` | Filter DLNA media URLs and isolate renderer requests | 逐个评估 |
| 217 | 2026-12-15 | `5b4399e` | Configure app unit tests and keep module test scripts optional | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 219 | 2026-12-15 | `28923f5` | Use a two-column episode grid for long titles on TV | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 227 | 2026-12-17 | `b00eaa5` | Enable mpv next-episode packet preload | 逐个评估 |
| 230 | 2026-12-17 | `d0ac4fc` | Align TV dialog action spacing | 功能/UI/行为改进，逐个评估价值与冲突面 |
| 237 | 2026-12-17 | `8744ae5` | Wrap playback settings tabs on narrow panels | 逐个评估 |
| 246 | 2026-12-18 | `0205a05` | Add HTTP screenshot capture | 功能/UI/行为改进，逐个评估价值与冲突面 |

## C-被挡（1）

| # | 日期 | 上游 SHA | 标题 | 备注 |
|---|---|---|---|---|
| 118 | 2026-11-15 | `76d3a31` | Switch mpv GPU output from advanced video settings | 依赖新版 media3-mpvplayer API，当前 AAR 不具备（据 main 提交说明） |

## C-架构/依赖（92）

| # | 日期 | 上游 SHA | 标题 | 备注 |
|---|---|---|---|---|
| 9 | 2026-10-19 | `5b92723` | Keep local tests and tooling out of published sources | 2026-10-19 大批架构提交，后续多项依赖它 |
| 10 | 2026-10-19 | `970862c` | Add modular crawler runtimes and shared network APIs | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 11 | 2026-10-19 | `e635d7d` | Refine playback controllers, tracks and TV/mobile controls | 2026-10-19 大批架构提交，后续多项依赖它 |
| 12 | 2026-10-19 | `d2b1638` | Integrate Android Auto browsing and DLNA playback | 2026-10-19 大批架构提交，后续多项依赖它 |
| 13 | 2026-10-19 | `a119e3d` | Expand web remote controls, diagnostics and spider tools | 2026-10-19 大批架构提交，后续多项依赖它 |
| 14 | 2026-10-19 | `61cfb1f` | Integrate module management, app updates and shared UI | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 16 | 2026-10-19 | `c709d52` | Improve playback log capture and Markdown reports | 2026-10-19 大批架构提交，后续多项依赖它 |
| 35 | 2026-10-22 | `e69f84c` | Remember notified runtime module versions | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 68 | 2026-10-30 | `af3edcd` | Select module ABI from packaged native libraries | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 85 | 2026-10-31 | `791ecef` | Use official pywasm wheels and validate Python native artifacts | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 87 | 2026-10-31 | `4c384bb` | Add WASM support to Java and QuickJS crawlers | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 90 | 2026-11-01 | `04cc3a4` | Use system APK installer for runtime modules | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 91 | 2026-11-01 | `274a6f2` | Refine runtime installation flow and error reporting | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 96 | 2026-11-02 | `bff404b` | Refresh paired QuickJS WASM artifacts | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 98 | 2026-11-04 | `59f0bd8` | Refresh paired QuickJS runtime artifacts | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 111 | 2026-11-13 | `cde3f5e` | Update Android build dependencies | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 112 | 2026-11-13 | `3e5e1f9` | Declare the Chaquopy Java runtime in the version catalog | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 113 | 2026-11-13 | `d938e3b` | Refresh QuickJS native runtime artifact | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 122 | 2026-11-18 | `744612f` | Refresh QuickJS native runtime artifact | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 126 | 2026-11-24 | `72f6c58` | Refresh QuickJS native runtime artifact | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 128 | 2026-11-25 | `f653787` | Package and load the standalone OCR runtime | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 130 | 2026-11-28 | `8a05e4f` | Add subtitle search and playback translation | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 132 | 2026-11-29 | `1190f79` | Align playback danmaku search with subtitle search | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 135 | 2026-12-01 | `01cc764` | Prefetch audio subtitles with Media3 and Silero | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 138 | 2026-12-02 | `99fd971` | Show module descriptions before download | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 139 | 2026-12-02 | `cbbbd4c` | Refresh QuickJS native runtime artifact | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 141 | 2026-12-02 | `478cf4f` | Configure subtitle and translation services from VOD | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 142 | 2026-12-03 | `4be2cd8` | Discover available subtitle translation models | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 148 | 2026-12-03 | `3200766` | Align service settings, dialogs and translation tabs | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 149 | 2026-12-03 | `4664cae` | Update Android build and app dependencies | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 152 | 2026-12-04 | `15bf216` | Separate subtitle and audio track translation | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 153 | 2026-12-04 | `4ed2a59` | Show configured translation credentials in service settings | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 154 | 2026-12-04 | `7253b9a` | Show complete audio translation test results | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 157 | 2026-12-04 | `c9c4a3d` | Isolate Node.js crawler request failures | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 158 | 2026-12-04 | `af72f2b` | Delegate playback operations to Media3 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 159 | 2026-12-04 | `983c53a` | Support custom subtitle and audio translation services | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 160 | 2026-12-05 | `17607a6` | Unify runtime module icons | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 164 | 2026-12-05 | `ea138c1` | Avoid duplicate annotations in Python runtime APKs | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 165 | 2026-12-05 | `738dc67` | Update QuickJS runtime to 23ecb11 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 166 | 2026-12-05 | `d1319d4` | Use stable Gemini Interactions API | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 167 | 2026-12-05 | `9d57ab0` | Tune reasoning for subtitle translation | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 168 | 2026-12-05 | `bf07a96` | Add Xunlei subtitle search | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 170 | 2026-12-05 | `d80bfd7` | Add Gemini audio translation and refine OpenAI prefetch | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 171 | 2026-12-06 | `702ea22` | Show the active translation service during playback | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 173 | 2026-12-06 | `faf70ce` | Delegate live subtitle output to Media3 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 174 | 2026-12-06 | `a010620` | Always show custom translation services | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 176 | 2026-12-06 | `bcc1203` | Refine TV translation panel spacing and sorting UI | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 177 | 2026-12-06 | `fa9c9d3` | Stabilize prefetched audio translation service switching | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 179 | 2026-12-06 | `d0007bc` | Update ONNX Runtime for Android to 1.32.0 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 180 | 2026-12-09 | `13a8582` | Show configured subtitle service tokens in settings | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 181 | 2026-12-10 | `3b9688e` | Sort subtitle services by language and token requirements | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 182 | 2026-12-10 | `53d891f` | Improve ASSRT subtitle connection fallback | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 186 | 2026-12-10 | `f56e7b3` | Batch online subtitle translation and stabilize fallback | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 189 | 2026-12-10 | `70f7efa` | Enable audio translation with inherited credentials | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 190 | 2026-12-11 | `a9adddc` | Delegate VOD ending and next-episode preloading to Media3 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 191 | 2026-12-12 | `c1c9161` | Update Gradle and streamline runtime build setup | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 194 | 2026-12-12 | `1a8376a` | Simplify and validate runtime packaging | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 195 | 2026-12-12 | `a18ddd6` | Repair Python runtime caches | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 196 | 2026-12-12 | `6cab4f6` | Read active subtitle timing from Media3 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 197 | 2026-12-12 | `17b9410` | Observe native playback skip regions with Media3 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 198 | 2026-12-12 | `23addad` | Route live timeshift seeks through Media3 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 199 | 2026-12-12 | `272a22e` | Consolidate playback handoffs through Media3 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 200 | 2026-12-12 | `96cfc9b` | Preserve YouTube audio languages and native captions | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 201 | 2026-12-13 | `279f5fb` | Delegate playback mechanics to Media3 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 203 | 2026-12-13 | `85a8430` | Delegate playback preparation and controls to Media3 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 204 | 2026-12-14 | `9782f9b` | Use Media3 for playback navigation, subtitles, and recovery | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 209 | 2026-12-14 | `a47a557` | Preload the next YouTube DASH episode | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 210 | 2026-12-14 | `efc9436` | Use gemini-transcribe-1 for audio transcription | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 211 | 2026-12-14 | `2e0e806` | Use Media3 for seeking, track selection and playback capabilities | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 212 | 2026-12-14 | `361bb2b` | Include OCR and Silero APKs in runtime cache cleanup | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 213 | 2026-12-14 | `90f3f2d` | Stream Gemini opening captions and align live subtitle prefetch with cue timing | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 216 | 2026-12-15 | `1edcd5c` | Support YouTube playback with NewPipe | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 218 | 2026-12-15 | `7b588ef` | Use Media3 for audio translation and simplify subtitle streaming | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 220 | 2026-12-16 | `14d657b` | Use Media3 seeking and keep chapter dispatch compact | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 221 | 2026-12-16 | `9fb3afd` | Use Media3 mpv script clients | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 222 | 2026-12-16 | `1c68828` | Coordinate playback status and controls with Media3 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 224 | 2026-12-17 | `a7ca7bc` | Select YouTube tracks and transport per playback request | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 225 | 2026-12-17 | `107a31e` | Use Media3 for mpv sources and live subtitle prefetch | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 226 | 2026-12-17 | `4660fdd` | Use Media3 for accepted mpv output settings | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 228 | 2026-12-17 | `2e1baea` | Play YouTube SABR with mpv | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 229 | 2026-12-17 | `edd49fd` | Use Media3 for mpv prefetch handoff | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 232 | 2026-12-17 | `dc15194` | Refine YouTube SABR playback and verification | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 233 | 2026-12-17 | `b6c1d65` | Simplify YouTube video track labels and playback info | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 236 | 2026-12-17 | `fa21eee` | Reuse compiled YouTube player scripts | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 238 | 2026-12-17 | `5d1fbef` | Narrow jUPnP R8 keep rules | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 239 | 2026-12-17 | `850a100` | Overlap YouTube next metadata with stream parsing | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 240 | 2026-12-18 | `782ffc6` | Remove unused SabrData constructor | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 241 | 2026-12-18 | `138038f` | Use bundled jUPnP consumer rules | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 242 | 2026-12-18 | `0322939` | Update QuickJS runtime to 2c12219 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 244 | 2026-12-18 | `555e235` | Align TV module and translation toolbars | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 245 | 2026-12-18 | `59c1c00` | Update jUPnP to 4.0.0 | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |
| 247 | 2026-12-18 | `0d3bfd6` | Update QuickJS runtime bytecode cache | 涉及运行时模块/新依赖/Media3 重构，须整批评估 API 23 可行性 |

## D-跳过（33）

| # | 日期 | 上游 SHA | 标题 | 备注 |
|---|---|---|---|---|
| 1 | 2026-10-01 | `966c46f` | Document shared spider APIs | 文档/网站，不影响 APK |
| 2 | 2026-10-04 | `9e06075` | Use the build base path for website preview | 文档/网站，不影响 APK |
| 3 | 2026-10-05 | `f47af4a` | Correct embedded browser navigation documentation | 文档/网站，不影响 APK |
| 4 | 2026-10-08 | `348dfad` | Document persistent WebSocket support | 文档/网站，不影响 APK |
| 5 | 2026-10-11 | `56e6b42` | Document web remote controls and diagnostics sharing | 文档/网站，不影响 APK |
| 6 | 2026-10-11 | `e0fb273` | Document web playback seeking | 文档/网站，不影响 APK |
| 7 | 2026-10-11 | `3e7d358` | Simplify website remote and spider documentation | 文档/网站，不影响 APK |
| 8 | 2026-10-18 | `651aa7c` | Update website guides and navigation | 文档/网站，不影响 APK |
| 15 | 2026-10-19 | `b92d4fc` | Refresh project and crawler network documentation | 文档/网站，不影响 APK |
| 17 | 2026-10-19 | `62734e2` | Bump app version to 5.7.8 | 版本号，b6 自有 versionCode 体系 |
| 21 | 2026-10-20 | `ae025ed` | Simplify log export documentation wording | 文档/网站，不影响 APK |
| 22 | 2026-10-20 | `716b088` | Remove txt keywords from log documentation search | 文档/网站，不影响 APK |
| 30 | 2026-10-21 | `b1ab7ea` | Bump app version to 5.7.9 | 版本号，b6 自有 versionCode 体系 |
| 36 | 2026-10-22 | `a399e53` | Bump app version to 5.8.0 | 版本号，b6 自有 versionCode 体系 |
| 46 | 2026-10-23 | `df32481` | Align crawler documentation and navigation | 文档/网站，不影响 APK |
| 48 | 2026-10-23 | `cfa39f3` | Bump app version to 5.8.1 | 版本号，b6 自有 versionCode 体系 |
| 51 | 2026-10-24 | `de5fa75` | Bump app version to 5.8.2 | 版本号，b6 自有 versionCode 体系 |
| 58 | 2026-10-26 | `e166cda` | Bump app version to 5.8.3 | 版本号，b6 自有 versionCode 体系 |
| 64 | 2026-10-26 | `4843ef6` | Bump app version to 5.8.4 | 版本号，b6 自有 versionCode 体系 |
| 67 | 2026-10-29 | `c553931` | Support Exo audio commands and organize playback documentation | 文档/网站，不影响 APK |
| 80 | 2026-10-30 | `6e74f04` | Bump app version to 5.8.5 | 版本号，b6 自有 versionCode 体系 |
| 89 | 2026-10-31 | `6cbde90` | Bump app version to 5.8.6 | 版本号，b6 自有 versionCode 体系 |
| 94 | 2026-11-01 | `386dab7` | Bump app version to 5.8.7 | 版本号，b6 自有 versionCode 体系 |
| 114 | 2026-11-13 | `ee41c19` | Bump app version to 5.8.8 | 版本号，b6 自有 versionCode 体系 |
| 121 | 2026-11-18 | `fbc2d2a` | Bump app version to 5.8.9 | 版本号，b6 自有 versionCode 体系 |
| 125 | 2026-11-22 | `16cc0d3` | Bump app version to 5.9.0 | 版本号，b6 自有 versionCode 体系 |
| 151 | 2026-12-04 | `c8168e3` | Bump app version to 5.9.1 | 版本号，b6 自有 versionCode 体系 |
| 162 | 2026-12-05 | `ff75ace` | Improve website documentation and navigation | 文档/网站，不影响 APK |
| 163 | 2026-12-05 | `eccf86c` | Bump app version to 5.9.2 | 版本号，b6 自有 versionCode 体系 |
| 172 | 2026-12-06 | `bebab11` | Bump app version to 5.9.3 | 版本号，b6 自有 versionCode 体系 |
| 208 | 2026-12-14 | `9acd21b` | Add GitHub issue form for TV bug reports | 文档/网站，不影响 APK |
| 235 | 2026-12-17 | `9a78a1f` | Bump app version to 5.9.4 | 版本号，b6 自有 versionCode 体系 |
| 243 | 2026-12-18 | `3eaf8c6` | Bump app version to 5.9.5 | 版本号，b6 自有 versionCode 体系 |
