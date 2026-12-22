package com.fongmi.android.tv.player.mpv;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.mpvplayer.MpvPlayer;
import androidx.media3.ui.PlayerView;

import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.effect.PlayerEffect;
import com.fongmi.android.tv.player.engine.PlayerEngine;
import com.fongmi.android.tv.player.media.MediaItemFactory;
import com.fongmi.android.tv.player.media.PlaySpec;
import com.fongmi.android.tv.player.mpv.hls.HlsAdTimeline;
import com.fongmi.android.tv.player.mpv.hls.MpvHlsProxy;
import com.fongmi.android.tv.setting.Setting;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Path;

import java.lang.ref.WeakReference;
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
    // （按倍速缩放，代价是至多约 0.4 秒正文尾巴），且边界临近时把轮询
    // 加密到 ADBLOCK_NEAR_INTERVAL_MS，平时保持低频不耗电。
    //
    // 提前量本身治不了闪：2026-12-22 用 lzcdn 真实清单核对，检测区间
    // 精确（两段 25.76 秒中插，起点与 EXTINF 累积一致），闪是 seek 落地
    // 竞态——跳过目标分片在广告之后、未被预缓冲，seek 需现取分片，落地
    // 耗时超过提前量时广告首帧先上屏；xgplay 同为中插但落地快于提前量
    // 故完美。加大提前量只是拿正文尾巴换概率（800ms 版即猜测，已撤回）。
    // 确定性修法是冻结帧：边界前触发 seek 时先暂停，画面停在正文尾帧，
    // seek 真正落地再恢复播放，落地多慢都不会露广告；超时未落地则恢复
    // 播放并有限重试，绝不把用户冻在暂停态。
    //
    // 解冻判据不能用位置：2026-12-22 -3 包真机日志实证，seek 发出后
    // 2-7ms onPositionDiscontinuity 就报告 pos=目标（pending seek 目标），
    // 而 mpv hr-seek 36ms 后才开始、目标首帧约 390ms 后才上屏；按位置
    // 解冻等于没冻结，播放继续越过边界、广告帧上屏。轮询
    // getCurrentPosition 同理报告 pending 目标。故解冻只认能证明目标帧
    // 已就绪的信号（见 checkAdblock 待落地段）：首帧回调、BUFFERING->
    // READY 且缓冲越过目标、或 seek 已确认且缓冲越过目标后留足解码
    // 重启宽限。discontinuity 只作 seek 已受理的记录，不解冻。
    //
    // 冻结仍挡不住已入队帧：2026-12-22 -4 包真机日志实证，触发/暂停/
    // seek/首帧/解冻时序全对（landed by=state+buffered cost~390ms），
    // 用户仍看到广告闪一帧。触发时距广告起点约 400ms，解码/surface
    // 队列里已排入广告首帧，pause 挡不住已入队帧上屏，restart 首帧
    // 才覆盖。加大提前量猜队列深度不可靠，确定性修法是遮盖：skip
    // 发出时同步在播放器上方盖不透明黑层（触发点距边界约 400ms，
    // 遮盖下一帧即上屏，早于广告帧呈现时刻），landed 解冻时撤下。
    // 代价是跳过期间约 0.4 秒黑画面，换广告帧绝不上屏。
    private static final long ADBLOCK_CHECK_INTERVAL_MS = 250;
    private static final long ADBLOCK_NEAR_INTERVAL_MS = 20;
    private static final long ADBLOCK_NEAR_WINDOW_MS = 2_000;
    private static final long ADBLOCK_EARLY_LEAD_MS = 400;
    /** 冻结等待 seek 落地的上限；超时恢复播放，防 seek 丢失时卡死暂停。 */
    private static final long ADBLOCK_FREEZE_TIMEOUT_MS = 4_000;
    /** 同一区间 seek 未落地时的最大尝试次数（含首次）。 */
    private static final int ADBLOCK_MAX_SKIP_ATTEMPTS = 2;
    /**
     * 无 BUFFERING 转换（目标已在缓存）时，seek 受理后解冻前的最短冻结。
     * 真机日志中 in-cache seek 到目标首帧上屏约 390ms（解码器重配），
     * 600ms 宽限覆盖之；冻结期间暂停不越界，代价只是多停一瞬。
     */
    private static final long ADBLOCK_LAND_GRACE_MS = 600;
    /**
     * 缓冲位置不可信（始终未越过目标）时的兜底宽限：seek 受理且状态
     * 持续 READY 达此时长，seek 必已执行完毕。仍远小于冻结超时。
     */
    private static final long ADBLOCK_LAND_GRACE_LONG_MS = 1_500;

    private final Handler adblockHandler = new Handler(Looper.getMainLooper());
    private final HlsAdTimeline.SkipState adblockSkipState = new HlsAdTimeline.SkipState();
    private HlsAdTimeline adblockTimelineSeen;
    /** 本引擎刚发出的去广 seek 目标；用于区分用户手动 seek。-1 = 无。 */
    private long adblockSeekTargetMs = -1;
    private boolean adblockChecking;
    /** 已发出、尚未确认落地的去广 seek 目标与发出时刻。-1 = 无。 */
    private long adblockPendingTargetMs = -1;
    private long adblockPendingFromMs;
    private long adblockPendingSinceMs;
    /** 本引擎为冻结帧暂停了播放，落地/超时后须恢复。 */
    private boolean adblockFrozen;
    /** 当前区间已尝试的去广 seek 次数，落地或手动 seek 后清零。 */
    private int adblockSkipAttempts;
    /** 去广 seek 已被播放器受理（discontinuity 报告目标）；不等于已落地。 */
    private boolean adblockPendingSeekAck;
    /** 待落地期间观察到 BUFFERING（目标需现取分片）。 */
    private boolean adblockPendingSawBuffering;
    /** 待落地期间收到首帧渲染回调（目标帧已上屏的最强证据）。 */
    private boolean adblockPendingFirstFrame;
    /** 播放器宿主 View（弱引用，Activity 销毁后自动失效）。 */
    private WeakReference<PlayerView> adblockPlayerView;
    /** 去广遮盖层：skip 期间盖住已入队广告帧，落地/超时/手动操作撤下。 */
    private View adblockCover;
    private boolean adblockCoverShown;
    /** 超时重试跨段保持遮盖，避免撤下再盖的间隙露帧。 */
    private boolean adblockCoverPinned;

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
    public void bindPlayerView(PlayerView playerView) {
        // PlaybackActivity.syncPlayerView 在 leanback/mobile 两端都会调
        // 到这里（经 PlayerManager 转发），是引擎拿到播放器宿主的唯一
        // 入口。遮盖插在 PlayerView 之上、同级 widget/control 之下，
        // 只盖视频画面不盖控制层。EXO 引擎不走本类，不受影响。
        removeAdblockCover();
        adblockPlayerView = playerView == null ? null : new WeakReference<>(playerView);
        if (playerView == null) return;
        ViewGroup parent = playerView.getParent() instanceof ViewGroup
                ? (ViewGroup) playerView.getParent() : null;
        if (parent == null) return;
        View cover = new View(playerView.getContext());
        cover.setBackgroundColor(Color.BLACK);
        cover.setVisibility(View.GONE);
        cover.setFocusable(false);
        cover.setClickable(false);
        int index = parent.indexOfChild(playerView);
        parent.addView(cover, index + 1,
                new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
        adblockCover = cover;
        // 绑定时正待落地（如切全屏重绑）：遮盖立即恢复显示。
        if (adblockPendingTargetMs >= 0) showAdblockCover("bind");
    }

    private void removeAdblockCover() {
        if (adblockCover != null && adblockCover.getParent() instanceof ViewGroup) {
            ((ViewGroup) adblockCover.getParent()).removeView(adblockCover);
        }
        adblockCover = null;
        adblockCoverShown = false;
        adblockCoverPinned = false;
    }

    private void showAdblockCover(String reason) {
        if (adblockCover == null || adblockCoverShown) return;
        adblockCoverShown = true;
        adblockCover.setVisibility(View.VISIBLE);
        adblockCover.invalidate();
        adblockLog("adblock cover show reason=" + reason
                + " cost=" + Math.max(0, System.currentTimeMillis() - adblockPendingSinceMs) + "ms");
    }

    private void hideAdblockCover(String reason) {
        if (!adblockCoverShown || adblockCoverPinned) return;
        adblockCoverShown = false;
        if (adblockCover != null) adblockCover.setVisibility(View.GONE);
        adblockLog("adblock cover hide reason=" + reason
                + " cost=" + Math.max(0, System.currentTimeMillis() - adblockPendingSinceMs) + "ms");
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
        removeAdblockCover();
        adblockPlayerView = null;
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
        resetAdblockPending(false);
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
        // 停止/释放时不恢复播放，只清冻结标记。
        resetAdblockPending(false);
    }

    /** 清除待落地 seek 状态；resume=true 且正冻结时恢复播放。 */
    private void resetAdblockPending(boolean resume) {
        if (resume && adblockFrozen) player.setPlayWhenReady(true);
        // 所有结束待落地的路径（落地/超时/手动 seek/关去广/切源/停止/
        // 异常）都经这里，遮盖在此统一撤下，绝不残留挡画面。超时重试
        // 时 adblockCoverPinned 为 true，跨段保持到下一次 skip。
        hideAdblockCover(resume ? "reset-resume" : "reset");
        adblockFrozen = false;
        adblockPendingTargetMs = -1;
        adblockSkipAttempts = 0;
        adblockPendingSeekAck = false;
        adblockPendingSawBuffering = false;
        adblockPendingFirstFrame = false;
    }

    @Override
    public void onRenderedFirstFrame() {
        if (adblockPendingTargetMs < 0) return;
        adblockPendingFirstFrame = true;
        adblockLog("adblock firstFrame target=" + adblockPendingTargetMs
                + " cost=" + (System.currentTimeMillis() - adblockPendingSinceMs) + "ms");
    }

    @Override
    public void onPlaybackStateChanged(int playbackState) {
        if (adblockPendingTargetMs < 0) return;
        if (playbackState == Player.STATE_BUFFERING) adblockPendingSawBuffering = true;
        adblockLog("adblock state=" + playbackState + " target=" + adblockPendingTargetMs
                + " cost=" + (System.currentTimeMillis() - adblockPendingSinceMs) + "ms"
                + " sawBuffering=" + adblockPendingSawBuffering);
    }

    /** 去广计时日志进调试日志（SpiderDebug），供真机核对 seek 落地耗时。 */
    private static void adblockLog(String message) {
        Log.i(TAG, message);
        if (SpiderDebug.isEnabled()) SpiderDebug.log(TAG, message);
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
            if (proxySessionId == null || !Setting.isAdblock()) {
                // 开关中途关闭/代理摘除时若正冻结，必须恢复播放。
                if (adblockFrozen) resetAdblockPending(true);
                return ADBLOCK_CHECK_INTERVAL_MS;
            }
            // BUFFERING 时也查：片头广告/起播落入广告时，等 READY 才 seek
            // 首帧已经上屏。IDLE/ENDED 不查（冻结标记直接清，不恢复）。
            int state = player.getPlaybackState();
            if (state != Player.STATE_READY && state != Player.STATE_BUFFERING) {
                if (adblockFrozen) resetAdblockPending(false);
                return ADBLOCK_CHECK_INTERVAL_MS;
            }
            HlsAdTimeline timeline = MpvHlsProxy.adTimeline(proxySessionId);
            if (timeline != adblockTimelineSeen) {
                // 计划变化（如切码率后变体计划不同、seek 时清单重取生成新
                // 计划对象）：旧的已跳记录作废；但待落地 seek 期间不得解除
                // 冻结，否则 seek 还没落地播放先恢复，广告帧照样上屏。
                adblockTimelineSeen = timeline;
                adblockSkipState.clear();
                if (adblockPendingTargetMs < 0) resetAdblockPending(true);
            }
            // 计划变空时待落地逻辑仍须运行，否则冻结无人解除（超时也到不了）。
            if (timeline.isEmpty() && adblockPendingTargetMs < 0) return ADBLOCK_CHECK_INTERVAL_MS;
            long positionMs = player.getCurrentPosition();
            long nowMs = System.currentTimeMillis();

            // 待落地 seek：落地确认、超时恢复/有限重试，期间加密轮询。
            // 落地判据只认目标帧就绪的证据，绝不用 positionMs：它报告的
            // 是 pending seek 目标，seek 未执行就等于目标（真机日志实证）。
            // 容差下限一律不进广告区间：缓冲须越过目标本身。
            if (adblockPendingTargetMs >= 0) {
                if (state == Player.STATE_BUFFERING) adblockPendingSawBuffering = true;
                long elapsedMs = nowMs - adblockPendingSinceMs;
                long bufferedMs = player.getBufferedPosition();
                String landedBy = null;
                if (adblockPendingFirstFrame && (adblockPendingSeekAck || elapsedMs >= 100)) {
                    landedBy = "firstFrame";
                } else if (adblockPendingSawBuffering && state == Player.STATE_READY
                        && bufferedMs >= adblockPendingTargetMs) {
                    landedBy = "state+buffered";
                } else if (adblockPendingSeekAck && state == Player.STATE_READY
                        && bufferedMs >= adblockPendingTargetMs
                        && elapsedMs >= ADBLOCK_LAND_GRACE_MS) {
                    landedBy = "buffered+grace";
                } else if (adblockPendingSeekAck && state == Player.STATE_READY
                        && elapsedMs >= ADBLOCK_LAND_GRACE_LONG_MS) {
                    landedBy = "ready+graceLong";
                }
                if (landedBy != null) {
                    adblockLog("adblock landed by=" + landedBy + " pos=" + positionMs
                            + " buffered=" + bufferedMs + " target=" + adblockPendingTargetMs
                            + " cost=" + elapsedMs + "ms frozen=" + adblockFrozen);
                    adblockSeekTargetMs = -1;
                    resetAdblockPending(true);
                    return ADBLOCK_CHECK_INTERVAL_MS;
                }
                if (nowMs - adblockPendingSinceMs < ADBLOCK_FREEZE_TIMEOUT_MS) {
                    return ADBLOCK_NEAR_INTERVAL_MS;
                }
                // 超时未落地：先恢复播放；位置仍在广告内且次数未满则重试一次
                // （SkipState 单次触发防重复，但 seek 丢失/落短时须能再跳，
                // 否则整段广告播完）。重试时已在广告内，不冻结。
                adblockLog("adblock seek timeout pos=" + positionMs
                        + " buffered=" + player.getBufferedPosition()
                        + " target=" + adblockPendingTargetMs
                        + " state=" + state + " ack=" + adblockPendingSeekAck
                        + " sawBuffering=" + adblockPendingSawBuffering
                        + " firstFrame=" + adblockPendingFirstFrame
                        + " attempts=" + adblockSkipAttempts);
                boolean retry = !timeline.isEmpty() && timeline.skipTargetMs(positionMs) > positionMs
                        && adblockSkipAttempts < ADBLOCK_MAX_SKIP_ATTEMPTS;
                int attempts = adblockSkipAttempts;
                if (retry) adblockCoverPinned = true;
                resetAdblockPending(true);
                if (!retry) return ADBLOCK_CHECK_INTERVAL_MS;
                adblockSkipAttempts = attempts;
                adblockSkipState.clear();
            }

            float speed = player.getPlaybackParameters() == null ? 1f : player.getPlaybackParameters().speed;
            long leadMs = player.getPlayWhenReady()
                    ? Math.round(ADBLOCK_EARLY_LEAD_MS * Math.max(0.25f, speed)) : 0;
            long nextStartMs = timeline.nextStartMs(positionMs);
            long targetMs = adblockSkipState.nextTargetMs(timeline, positionMs, leadMs);
            if (targetMs > positionMs) {
                adblockSkipAttempts++;
                // 遮盖先于 pause/seek 显示：已入队广告帧的呈现时刻在边界
                // （约 400ms 后），遮盖下一帧上屏即可确定性盖住。已在广告
                // 内触发时同样遮盖，剩余广告帧不再露。
                adblockPendingSinceMs = nowMs;
                adblockCoverPinned = false;
                showAdblockCover("skip");
                // 冻结帧：仅当还在广告起点之前且正在播放时先暂停，画面停在
                // 正文尾帧等 seek 落地；已在广告内（手动拖入/起播）不冻结，
                // 免得把广告帧冻在屏上。落地/超时由上方待落地逻辑恢复。
                if (player.getPlayWhenReady() && nextStartMs > positionMs) {
                    player.setPlayWhenReady(false);
                    adblockFrozen = true;
                }
                adblockSeekTargetMs = targetMs;
                adblockPendingTargetMs = targetMs;
                adblockPendingFromMs = positionMs;
                adblockPendingSinceMs = nowMs;
                adblockPendingSeekAck = false;
                adblockPendingSawBuffering = state == Player.STATE_BUFFERING;
                adblockPendingFirstFrame = false;
                adblockLog("adblock skip " + positionMs + " -> " + targetMs
                        + " lead=" + leadMs + " frozen=" + adblockFrozen
                        + " buffered=" + player.getBufferedPosition() + " state=" + state
                        + " attempt=" + adblockSkipAttempts + " reason=" + timeline.reason());
                player.seekTo(targetMs);
                return ADBLOCK_NEAR_INTERVAL_MS;
            }
            // 超时重试却未再触发 skip（位置已出广告）：解除跨段保持并撤盖。
            if (adblockCoverPinned) {
                adblockCoverPinned = false;
                hideAdblockCover("retry-missed");
            }
            if (nextStartMs >= 0 && nextStartMs - positionMs <= ADBLOCK_NEAR_WINDOW_MS) {
                return ADBLOCK_NEAR_INTERVAL_MS;
            }
            return ADBLOCK_CHECK_INTERVAL_MS;
        } catch (Throwable e) {
            Log.w(TAG, "adblock check failed, keep original playback", e);
            // 异常时若正冻结，恢复播放，绝不把用户留在暂停态。
            try {
                if (adblockFrozen) resetAdblockPending(true);
            } catch (Throwable ignored) {
            }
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
        if (adblockSeekTargetMs >= 0 && Math.abs(newPosition.positionMs - adblockSeekTargetMs) <= 1000) {
            // 本引擎去广 seek 的受理回执：报告的是请求目标，seek 尚未执行，
            // 只记录、不解冻。解冻由 checkAdblock 的帧就绪判据负责。
            adblockPendingSeekAck = true;
            adblockLog("adblock seek-ack(discontinuity) pos=" + newPosition.positionMs
                    + " target=" + adblockSeekTargetMs + " frozen=" + adblockFrozen
                    + " cost=" + (System.currentTimeMillis() - adblockPendingSinceMs) + "ms");
            return;
        }
        adblockSeekTargetMs = -1;
        adblockSkipState.clear();
        // 用户手动 seek：恢复冻结前的播放状态，清待落地状态。
        resetAdblockPending(true);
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
