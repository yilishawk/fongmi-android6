package com.fongmi.android.tv.player.mpv;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.mpvplayer.MpvPlayer;

import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.effect.PlayerEffect;
import com.fongmi.android.tv.player.engine.PlayerEngine;
import com.fongmi.android.tv.player.media.MediaItemFactory;
import com.fongmi.android.tv.player.media.PlaySpec;
import com.fongmi.android.tv.player.mpv.hls.HlsAdTimeline;
import com.fongmi.android.tv.player.mpv.hls.MpvHlsProxy;
import com.fongmi.android.tv.setting.Setting;
import com.github.catvod.utils.Path;

import java.util.Locale;

// 2026-09-28 —— 副字幕（secondary subtitle）在本分支的 MPV 引擎上不再支持。
//
// 原因不是设计取舍，是依赖缺口：
//   FongMi/TV 5.6.3 随包发的 app/libs/lib-*.aar（.gitignore 里是 `lib-*.aar`，未入 Git）
//   来自一个**比公开的 FongMi/media 更新的修订**。公开的
//   FongMi/media@release-1.11.0-fongmi 里，libraries/mpvplayer 的 MpvPlayer /
//   MpvSubtitleOptions 没有这套 API（已用 GitHub 原文与本地检出逐字核对，两边一致）：
//       MpvPlayer.getPrimaryTextTrackSelectionOverride()
//       MpvPlayer.getSecondaryTextTrackSelectionOverride()
//       MpvPlayer.getSecondaryTextTrackSelectionOverrides()
//       MpvPlayer.isSecondaryTextTrackSuppressed()
//       MpvPlayer.setSecondaryTextTrackSelectionOverride(TrackSelectionOverride)
//       MpvPlayer.resetSecondaryTextTrackSelection()
//       MpvPlayer.setSecondaryTextTrackAutoSelectionEnabled(boolean)
//
// 这里不写替身实现，而是让 MPV 引擎退回 PlayerEngine 的默认实现
// （getSecondarySubtitleState() -> SecondarySubtitleState.EMPTY，
//   setSecondarySubtitleSelection() -> 空操作）。接口本来就为"不支持的引擎"留了这个口子，
//   所以这是框架内的一等状态，不是临时补丁。
//
// 影响边界（说清楚）：
//   - 只影响 MPV 引擎。Exo 引擎的副字幕由 app 源码自己实现
//     （ExoSubtitleController -> androidx.media3.exoplayer.libass.LibassSubtitleController），
//     完全不受影响。
//   - 用户仍可在自己的 mpv.conf 里写 `secondary-sid` / `secondary-sub-pos`：
//     MpvUtil.getManagedOptionNames() 把这两个选项名保留在 App 管理清单里，
//     MpvConfigFile 会把它们从用户配置里透传给 mpv。
public class MpvPlayerEngine implements PlayerEngine, Player.Listener {

    private static final String TAG = "MpvPlayerEngine";

    /**
     * HLS 剥壳代理的**运行时总开关**（一个空文件就够）。
     *
     * <p>在 mpv 配置目录（`/sdcard/TV/mpv/`，与 `mpv.conf` 同级）下建一个名为
     * {@code hls-proxy.disabled} 的空文件 ⇒ 本引擎**完全不挂代理**，
     * 行为与改动前逐字节一致。删掉该文件即恢复。</p>
     *
     * <p>为什么要有这个开关：代理会插进**所有 HLS 源**的取流路径。虽然它对正常分片是
     * 原样透传（只在「188 对齐的 TS 同步字节」探测命中时才改写），但终究是新引入的一跳。
     * 有这个文件，凯哥在电视上不用重新打包就能一键对比「挂 / 不挂」。</p>
     */
    private static final String HLS_PROXY_DISABLE_FILE = "hls-proxy.disabled";

    private final MpvErrorMessageProvider provider;
    private final MpvPlayerEffect effect;
    private final MpvPlayer player;
    private PlaySpec spec;

    /** 当前 HLS 代理会话 id；null = 没挂代理。 */
    private String proxySessionId;

    /** 本源是否已因代理路径 IO 失败直连重试过（防来回切换死循环）。 */
    private boolean proxyDirectRetried;

    /** 下一次 startInternal 跳过代理挂载（直连兜底时用一次即清）。 */
    private boolean proxyBypassOnce;

    // ---------------------------------------------------------------- 智能去广
    // 保留原清单与原时间轴，位置进入代理识别出的广告区间时 seek 到区间末尾
    // （理由见 HlsAdTimeline）。media3 Player.Listener 没有周期位置回调，
    // 故用主线程 Handler 轮询；只查短区间列表，不新增解码/网络开销。
    //
    // 广告闪一下的消除：等位置进入广告才 seek，轮询间隔 + seek 生效延迟
    // 期间广告首帧已上屏。b6 的 media3 mpvplayer 没有运行时改 mpv 选项
    // （end/keep-open）的 API，上游 FongMi/TV 与 webhtv-android6 也都没有
    // MPV 去广实现可移植，故在边界前 ADBLOCK_EARLY_LEAD_MS 毫秒提前 seek
    // （按倍速缩放，代价是至多约 0.8 秒正文尾巴），且边界临近时把轮询
    // 加密到 ADBLOCK_NEAR_INTERVAL_MS，平时保持低频不耗电。
    private static final long ADBLOCK_CHECK_INTERVAL_MS = 250;
    private static final long ADBLOCK_NEAR_INTERVAL_MS = 20;
    private static final long ADBLOCK_NEAR_WINDOW_MS = 2_000;
    private static final long ADBLOCK_EARLY_LEAD_MS = 800;

    private final Handler adblockHandler = new Handler(Looper.getMainLooper());
    private final HlsAdTimeline.SkipState adblockSkipState = new HlsAdTimeline.SkipState();
    private HlsAdTimeline adblockTimelineSeen;
    /** 本引擎刚发出的去广 seek 目标；用于区分用户手动 seek。-1 = 无。 */
    private long adblockSeekTargetMs = -1;
    private boolean adblockChecking;

    private final Runnable adblockCheck = new Runnable() {
        @Override
        public void run() {
            if (!adblockChecking) return;
            adblockHandler.postDelayed(this, checkAdblock());
        }
    };

    public MpvPlayerEngine(int decode, Player.Listener listener) {
        this.player = MpvUtil.buildPlayer(decode, listener);
        this.provider = new MpvErrorMessageProvider();
        this.effect = new MpvPlayerEffect(player);
        this.player.setAudioOutputListener(effect::applyAudioEffect);
        this.player.addListener(this);
    }

    public static boolean isAvailable() {
        return MpvUtil.isAvailable();
    }

    @Override
    public Type getType() {
        return Type.MPV;
    }

    @Override
    public Player getPlayer() {
        return player;
    }

    @Override
    public int getAudioChannelCount() {
        return player.getAudioChannelCount();
    }

    @Override
    public PlayerEffect getEffect() {
        return effect;
    }

    @Override
    public void release() {
        stopAdblockCheck();
        detachHlsProxy();
        player.removeListener(this);
        player.setAudioOutputListener(null);
        player.release();
    }

    @Override
    public void applySubtitleStyle() {
        MpvUtil.applySubtitleStyle(player);
    }

    @Override
    public boolean addSubtitle(Sub sub) {
        if (sub == null || sub.isEmpty() || player.getCurrentMediaItem() == null) return false;
        if (player.getPlaybackState() == Player.STATE_IDLE || player.getPlaybackState() == Player.STATE_ENDED) return false;
        return player.addSubtitle(MediaItemFactory.buildSubConfig(sub));
    }

    @Override
    public void setDecode(int decode) {
        player.setDecode(decode);
    }

    @Override
    public void onTracksChanged(@NonNull Tracks tracks) {
        effect.applyVideoEffect();
    }

    @Override
    public void start(PlaySpec spec, long startPositionMs) {
        this.spec = spec;
        proxyDirectRetried = false;
        proxyBypassOnce = false;
        // 切源/新文件：清掉上一源的已跳记录与计划引用，旧区间不得作用到新源。
        adblockSkipState.clear();
        adblockTimelineSeen = null;
        adblockSeekTargetMs = -1;
        startInternal(startPositionMs);
        startAdblockCheck();
    }

    private void startAdblockCheck() {
        if (adblockChecking) return;
        adblockChecking = true;
        adblockHandler.post(adblockCheck);
    }

    private void stopAdblockCheck() {
        adblockChecking = false;
        adblockHandler.removeCallbacks(adblockCheck);
        adblockSkipState.clear();
        adblockTimelineSeen = null;
        adblockSeekTargetMs = -1;
    }

    /**
     * 位置命中广告区间（或播放中临近区间起点）则精确 seek 到区间末尾。
     * 起播位置/用户拖动落入广告也由这里兜住（计划就绪后首次检查即跳）。
     * 开关关闭时不跳——播放中关掉开关，后续区间恢复正常播放。暂停时不
     * 提前跳（不偷走用户停住的正文尾巴），但暂停在广告内仍跳出。
     * 任何异常静默退回正常播放。
     *
     * @return 下一次检查的间隔：边界临近时加密，平时低频
     */
    private long checkAdblock() {
        try {
            if (proxySessionId == null || !Setting.isAdblock()) return ADBLOCK_CHECK_INTERVAL_MS;
            // BUFFERING 时也查：片头广告/起播落入广告时，等 READY 才 seek
            // 首帧已经上屏（lz 源真机闪一下）；缓冲期 seek 会被播放器排队，
            // 落点仍是区间末尾。IDLE/ENDED 不查。
            int state = player.getPlaybackState();
            if (state != Player.STATE_READY && state != Player.STATE_BUFFERING) {
                return ADBLOCK_CHECK_INTERVAL_MS;
            }
            HlsAdTimeline timeline = MpvHlsProxy.adTimeline(proxySessionId);
            if (timeline != adblockTimelineSeen) {
                // 计划变化（如切码率后变体计划不同）：旧的已跳记录作废。
                adblockTimelineSeen = timeline;
                adblockSkipState.clear();
            }
            if (timeline.isEmpty()) return ADBLOCK_CHECK_INTERVAL_MS;
            long positionMs = player.getCurrentPosition();
            float speed = player.getPlaybackParameters() == null ? 1f : player.getPlaybackParameters().speed;
            long leadMs = player.getPlayWhenReady()
                    ? Math.round(ADBLOCK_EARLY_LEAD_MS * Math.max(0.25f, speed)) : 0;
            long targetMs = adblockSkipState.nextTargetMs(timeline, positionMs, leadMs);
            if (targetMs > positionMs) {
                adblockSeekTargetMs = targetMs;
                Log.i(TAG, "adblock skip " + positionMs + " -> " + targetMs
                        + " lead=" + leadMs + " reason=" + timeline.reason());
                player.seekTo(targetMs);
                return ADBLOCK_CHECK_INTERVAL_MS;
            }
            long nextStartMs = timeline.nextStartMs(positionMs);
            if (nextStartMs >= 0 && nextStartMs - positionMs <= ADBLOCK_NEAR_WINDOW_MS) {
                return ADBLOCK_NEAR_INTERVAL_MS;
            }
            return ADBLOCK_CHECK_INTERVAL_MS;
        } catch (Throwable e) {
            Log.w(TAG, "adblock check failed, keep original playback", e);
            return ADBLOCK_CHECK_INTERVAL_MS;
        }
    }

    @Override
    public void onPositionDiscontinuity(@NonNull Player.PositionInfo oldPosition,
                                        @NonNull Player.PositionInfo newPosition, int reason) {
        // 用户手动 seek（含拖回已跳过的广告）后重置已跳记录，使落入广告
        // 仍能再次跳过；本引擎自己的去广 seek 落点接近目标，不重置，
        // 否则旧位置事件会反复触发同一区间。
        if (reason != Player.DISCONTINUITY_REASON_SEEK) return;
        if (adblockSeekTargetMs >= 0 && Math.abs(newPosition.positionMs - adblockSeekTargetMs) <= 2000) {
            adblockSeekTargetMs = -1;
            return;
        }
        adblockSeekTargetMs = -1;
        adblockSkipState.clear();
    }

    private void startInternal(long startPositionMs) {
        effect.applyVideoEffect();
        effect.clearAudioEffect();
        // ⭐ HLS 剥壳代理挂载点。
        // spec.setUrl() 只在「构建 MediaItem 的那一瞬间」需要生效，随后立刻还原 ——
        // 这样 PlaySpec 对外（PlayerManager / UI）始终是**原始地址**，
        // 不会把 127.0.0.1 的代理地址泄漏出去。
        String originalUrl = spec == null ? null : spec.getUrl();
        attachHlsProxy();
        MediaItem item = MediaItemFactory.from(spec);
        if (originalUrl != null) spec.setUrl(originalUrl);
        player.setMediaItem(item, startPositionMs);
        prepareAndPlay();
    }

    // ---------------------------------------------------------------- HLS 剥壳代理

    /**
     * 把 HLS 源改道到本机代理（{@link MpvHlsProxy}），让它有机会剥掉分片上的假图片头。
     *
     * <p>任何一步失败都**静默退回直连** —— 代理是"锦上添花"，绝不允许它把本来能播的源搞坏。</p>
     */
    private void attachHlsProxy() {
        if (spec == null) return;
        String url = spec.getUrl();
        if (TextUtils.isEmpty(url)) return;
        if (MpvHlsProxy.isProxyUrl(url)) return;
        if (proxyBypassOnce) {
            proxyBypassOnce = false;
            Log.i(TAG, "hls proxy bypassed once (direct fallback) format=" + spec.getFormat());
            return;
        }
        if (!isHlsProxyEnabled()) {
            Log.i(TAG, "hls proxy disabled by " + HLS_PROXY_DISABLE_FILE);
            return;
        }
        if (!isHls(url, spec.getFormat())) {
            // 挂没挂代理真机日志要能看出来，否则播放失败无从区分直连/代理路径。
            Log.i(TAG, "hls proxy skipped (not hls) format=" + spec.getFormat());
            return;
        }
        detachHlsProxy();
        String proxyUrl = MpvHlsProxy.proxy(url, spec.getHeaders());
        if (proxyUrl == null) {
            Log.w(TAG, "hls proxy unavailable, direct url format=" + spec.getFormat());
            return;
        }
        proxySessionId = MpvHlsProxy.sessionIdOf(proxyUrl);
        spec.setUrl(proxyUrl);
        Log.i(TAG, "hls proxy attached format=" + spec.getFormat() + " -> " + proxyUrl);
    }

    private void detachHlsProxy() {
        if (proxySessionId != null) MpvHlsProxy.release(proxySessionId);
        proxySessionId = null;
    }

    /**
     * 只在明确是 HLS 时才改道；拿不准就不动（宁可少修，不可误伤）。
     *
     * <p>format 是爬虫给的，取值不止 media3 的 {@code application/x-mpegURL}，
     * 还有 {@code application/vnd.apple.mpegurl} 等变体，只精确匹配一种会漏挂
     * 代理（漏挂时 mpv 直连、去广与剥壳都失效）。URL 侧除结尾 .m3u8/.m3u 外，
     * 还认路径中间的 {@code .m3u8/}（path-info 形式）与 fragment。</p>
     */
    private static boolean isHls(String url, String format) {
        if (!TextUtils.isEmpty(format)) {
            String lowerFormat = format.toLowerCase(Locale.US);
            if (lowerFormat.contains("mpegurl") || lowerFormat.contains("m3u8")) return true;
        }
        String lower = url.toLowerCase(Locale.US);
        int query = lower.indexOf('?');
        if (query >= 0) lower = lower.substring(0, query);
        int fragment = lower.indexOf('#');
        if (fragment >= 0) lower = lower.substring(0, fragment);
        return lower.endsWith(".m3u8") || lower.endsWith(".m3u") || lower.contains(".m3u8/");
    }

    private static boolean isHlsProxyEnabled() {
        try {
            return !Path.mpv(HLS_PROXY_DISABLE_FILE).exists();
        } catch (Throwable e) {
            return true;
        }
    }

    private void prepareAndPlay() {
        player.prepare();
        player.play();
    }

    @Override
    public void stop() {
        stopAdblockCheck();
        player.stop();
    }

    @Override
    public String getErrorMessage(PlaybackException e) {
        return provider.get(e);
    }

    @Override
    public ErrorAction handleError(PlaybackException e) {
        return switch (e.errorCode) {
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED, PlaybackException.ERROR_CODE_DECODING_FAILED -> ErrorAction.DECODE;
            case PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> retryHls();
            default -> ErrorAction.FATAL;
        };
    }

    private ErrorAction retryHls() {
        if (spec == null) return ErrorAction.FATAL;
        // 代理路径 IO 失败先直连兜底一次：代理是锦上添花（剥壳/去广），
        // 它这条链路坏了（上游抓取异常等）不能把本来能直连播的源判死刑；
        // mpv/ffmpeg 自己会跟重定向并按最终 URL 解析相对分片。
        // 只兜底一次，防代理↔直连来回切换死循环。
        if (proxySessionId != null && !proxyDirectRetried) {
            proxyDirectRetried = true;
            proxyBypassOnce = true;
            detachHlsProxy();
            Log.w(TAG, "hls proxy io error, retry direct once format=" + spec.getFormat());
            startInternal(player.getCurrentPosition());
            return ErrorAction.RECOVERED;
        }
        if (MimeTypes.APPLICATION_M3U8.equals(spec.getFormat())) return ErrorAction.FATAL;
        spec.setFormat(MimeTypes.APPLICATION_M3U8);
        startInternal(player.getCurrentPosition());
        return ErrorAction.RECOVERED;
    }
}
