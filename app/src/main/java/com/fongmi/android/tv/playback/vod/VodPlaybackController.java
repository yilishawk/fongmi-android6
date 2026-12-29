package com.fongmi.android.tv.playback.vod;

import androidx.media3.common.C;
import androidx.media3.common.MediaMetadata;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.bean.Parse;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.playback.PlaybackResult;
import com.fongmi.android.tv.setting.PlayerSetting;
import com.github.catvod.crawler.SpiderDebug;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public class VodPlaybackController {

    private static final String PUSH_PREFIX = "push://";
    private static final String SEARCH_PREFIX = "msearch:";

    private final VodPlaybackHost host;
    private final VodDataSource dataSource;
    private final VodPlaybackState state;
    private final VodHistoryPolicy historyPolicy;
    private final VodFallbackPolicy fallbackPolicy;
    private final VodPreloader preloader;
    private final ProgressiveLines progressive;
    private final LineSpeedTester speedTester;
    private History lastHistory;
    private int lineGeneration;
    private int pendingSpeed;
    /** 当前显示是否已按速度排（手动临时/自动）：补线路时不回滚到自定义顺序。 */
    private boolean speedSorted;
    /** 用户已在本详情页手动换过线：补线路/排序不得跳回排第一的线路。 */
    private boolean manualFlagSelected;

    public VodPlaybackController(VodPlaybackHost host, VodDataSource dataSource, VodPlaybackState state) {
        this.host = host;
        this.dataSource = dataSource;
        this.state = state;
        this.historyPolicy = new VodHistoryPolicy();
        this.fallbackPolicy = new VodFallbackPolicy(this, state, host, dataSource);
        this.preloader = new VodPreloader(host, dataSource, state);
        this.progressive = new ProgressiveLines();
        this.speedTester = new LineSpeedTester();
    }

    /** 页面销毁：停补线路轮询与测速，不再回调。 */
    public void destroy() {
        stopLineEnhancements();
    }

    public void reset() {
        stopLineEnhancements();
        manualFlagSelected = false;
        preloader.clear();
        state.reset();
    }

    public void checkId() {
        String id = resolveVodId();
        if (id.isEmpty() || id.startsWith(SEARCH_PREFIX)) detailEmpty(false);
        else if (!state.isDetailRequested(host.getVodKey(), id)) requestDetail();
    }

    private String resolveVodId() {
        String id = host.getVodId();
        if (!id.startsWith(PUSH_PREFIX)) return id;
        host.usePushId(id.substring(PUSH_PREFIX.length()));
        return host.getVodId();
    }

    public void requestDetail() {
        stopLineEnhancements();
        manualFlagSelected = false;
        String key = host.getVodKey();
        String id = host.getVodId();
        state.setDetailRequest(key, id);
        dataSource.detailContent(key, id);
    }

    public void onDetailResult(VodDetailResult detail) {
        if (detail == null || !detail.matches(host.getVodKey(), host.getVodId())) return;
        Result result = detail.result();
        if (result.getList().isEmpty()) detailEmpty(result.hasMsg());
        else detailLoaded(result.getVod());
        host.showDetailMessage(result.getMsg());
    }

    public void updateVod(Vod item) {
        if (preloader.isRequestPending()) return;
        History history = state.getHistory();
        replaceVodId(history, item.getId());
        mergeFlags(item.getFlags());
        updateHistory(history, item);
        host.renderVodUpdate(item);
        publishActivePlaybackMetadata();
    }

    private void updateHistory(History history, Vod item) {
        String pic = item.getPic();
        String name = item.getName();
        boolean hasPic = !pic.isEmpty();
        boolean hasName = !name.isEmpty();
        if (hasPic) history.setVodPic(pic);
        if (hasName) history.setVodName(name);
        if (hasName || hasPic) historyPolicy.saveCurrent(history);
    }

    private void publishActivePlaybackMetadata() {
        Episode episode = findEpisode(state.getActiveRequest());
        if (episode != null) publishPlaybackMetadata(episode);
    }

    private void replaceVodId(History history, String id) {
        if (id.isEmpty() || id.equals(host.getVodId())) return;
        String oldKey = host.getHistoryKey();
        host.setVodId(id);
        String newKey = host.getHistoryKey();
        history.replace(newKey);
        Keep.replace(oldKey, newKey);
    }

    public void onPlaybackResult(PlaybackResult<VodPlayRequest> playback) {
        if (playback == null || cannotApply(playback)) return;
        applyPlaybackResult(playback.result(), playback.request());
    }

    private void applyPlaybackResult(Result result, VodPlayRequest request) {
        Episode episode = findEpisode(request);
        if (episode == null) return;
        applyPlaybackState(result, request);
        renderPlaybackResult(result);
        updatePlaybackPosition(result);
        host.loadDanmaku(result, state.getHistory(), episode);
        startPlayback(result, startPositionMs(), episode);
        preloader.update(result);
    }

    private void applyPlaybackState(Result result, VodPlayRequest request) {
        state.setQuality(result);
        state.setPlayingRequest(request);
        state.setUseParse(result.isUseParse());
        result.getUrl().set(state.getQualityPosition());
    }

    private void renderPlaybackResult(Result result) {
        host.renderUseParse(state.isUseParse());
        host.renderQuality(result, result.getUrl().isMulti());
        if (result.hasDesc()) host.renderDescription(result.getDesc());
        host.renderArtwork(VodPlaybackMedia.artwork(state.getHistory(), result));
    }

    private void updatePlaybackPosition(Result result) {
        if (result.hasPosition()) state.getHistory().setPosition(result.getPosition());
    }

    private void startPlayback(Result result, long startPositionMs, Episode episode) {
        MediaMetadata metadata = publishPlaybackMetadata(episode);
        host.startPlayback(result, state.isUseParse(), startPositionMs, metadata);
    }

    public void onSearchResult(Result result) {
        fallbackPolicy.onSearchResult(result);
    }

    /**
     * 用户手动换线（UI 入口）：真正切到另一条线才记下手动选择，之后补
     * 线路/排序不跳回。TV 焦点落在已选中行也会回调这里，那不算手动换线。
     */
    public void selectFlag(Flag item) {
        if (item != null && !item.isSelected()) manualFlagSelected = true;
        selectFlag(item, false);
    }

    private void selectFlag(Flag item, boolean force) {
        if (!state.hasFlags()) return;
        Flag selected = resolveFlag(item);
        if (!force && selected.isSelected()) return;
        preloader.clear();
        for (Flag flag : state.getFlags()) flag.setSelected(selected);
        host.renderFlagSelection(selected);
        host.renderEpisodes(selected.getEpisodes());
        host.renderQualityVisible(false);
        seamless(selected);
    }

    public void selectEpisode(Episode item) {
        if (!state.hasFlags()) return;
        saveCurrentHistory();
        Flag selected = state.getFlag();
        for (Flag flag : state.getFlags()) flag.toggle(flag == selected, item);
        historyPolicy.updateEpisode(state.getHistory(), state.getFlag(), item);
        host.renderEpisodeSelection(item);
        if (host.isFullscreenForPlayback()) host.showEpisodeReady(item);
        playEpisode(item);
    }

    private void playEpisode(Episode item) {
        Result result = preloader.consume(item);
        host.stopPlaybackForRefresh();
        if (result == null) requestSelectedEpisode();
        else applyPlaybackResult(result, VodPlayRequest.create(host.getVodKey(), state.getFlag(), item));
    }

    public void selectQuality(Result result) {
        if (!state.hasEpisode()) return;
        state.setQuality(result);
        state.setQualityPosition(result.getUrl().getPosition());
        preloader.clear();
        startPlayback(result, host.getPlayerPosition(), state.getEpisode());
        preloader.preloadNext();
    }

    public void selectParse(Parse item) {
        VodConfig.get().setParse(item);
        refresh();
    }

    private void mergeFlags(List<Flag> items) {
        if (items.isEmpty()) return;
        List<Flag> added = new ArrayList<>();
        if (state.hasFlags()) {
            Flag activated = state.getFlag();
            for (Flag item : items) if (mergeFlag(activated, item)) added.add(item);
            if (!speedSorted) FlagOrder.apply(host.getVodKey(), state.getFlags());
            host.renderFlags(state.getFlags());
        } else {
            state.setFlags(items);
            if (!speedSorted) FlagOrder.apply(host.getVodKey(), state.getFlags());
            host.renderFlags(state.getFlags());
        }
        maybeSwitchToFirstFlag(added);
        for (Flag flag : state.getFlags()) if (flag.getSpeed() < 0) testSpeed(lineGeneration, flag);
    }

    public void selectSource(Vod item) {
        switchSource(item, false);
    }

    void fallbackSource(Vod item) {
        switchSource(item, true);
    }

    private void switchSource(Vod item, boolean autoFallback) {
        state.setAutoFallback(autoFallback);
        saveCurrentHistory();
        preloader.clear();
        state.clearPlayRequest();
        host.prepareSource(item);
        requestDetail();
    }

    public void search(String keyword) {
        fallbackPolicy.search(keyword, false);
    }

    public void manualSwitchSource() {
        fallbackPolicy.manualSwitchSource();
    }

    public void playbackError(String msg) {
        preloader.clear();
        host.resetPlaybackForError(msg);
        fallbackPolicy.playbackError();
    }

    public void playbackEnded() {
        nextEpisode(true);
    }

    public void replay() {
        if (state.getHistory() != null) state.getHistory().setPosition(C.TIME_UNSET);
        if (host.isPlayerEmpty()) refresh();
        else host.replay(startPositionMs());
    }

    public void refresh() {
        saveCurrentHistory();
        preloader.clear();
        host.stopPlaybackForRefresh();
        restorePlaybackSelection(state.getPlayingRequest());
        requestSelectedEpisode();
    }

    public void onPlaybackServiceReady() {
        MediaMetadata metadata = state.getPlaybackMetadata();
        if (metadata != null) host.renderPlaybackMetadata(metadata);
        VodPlayRequest request = state.getPlayingRequest();
        if (request == null || host.hasPlaybackSession()) return;
        restorePlaybackSelection(request);
        requestSelectedEpisode();
    }

    private void requestSelectedEpisode() {
        if (state.hasEpisode()) requestPlayer(state.getFlag(), state.getEpisode());
    }

    public void nextEpisode(boolean notify) {
        boolean reversed = state.getHistory() != null && state.getHistory().isRevPlay();
        moveEpisode(reversed ? -1 : 1, notify, reversed);
    }

    public void prevEpisode(boolean notify) {
        boolean reversed = state.getHistory() != null && state.getHistory().isRevPlay();
        moveEpisode(reversed ? 1 : -1, notify, reversed);
    }

    private void moveEpisode(int offset, boolean notify, boolean reversed) {
        if (!state.hasEpisode()) return;
        Episode item = state.getRelativeEpisode(offset);
        if (!item.isSelected()) selectEpisode(item);
        else if (notify && offset > 0) host.showNoNext(reversed);
        else if (notify) host.showNoPrev(reversed);
    }

    public void reverseEpisode(boolean scroll) {
        if (!state.hasFlags()) return;
        for (Flag flag : state.getFlags()) reverseEpisodes(flag);
        host.renderReverseEpisodes(state.getFlag().getEpisodes(), scroll);
    }

    private void reverseEpisodes(Flag flag) {
        List<Episode> episodes = flag.getEpisodes();
        int position = flag.getPosition();
        Collections.reverse(episodes);
        if (position >= 0 && position < episodes.size()) flag.setPosition(episodes.size() - position - 1);
    }

    private void saveCurrentHistory() {
        if (state.getPlayingRequest() == null || !host.canTrackPlaybackProgress()) historyPolicy.save(currentHistory());
        else saveHistory(false, System.currentTimeMillis(), host.getPlayerPosition(), host.getPlayerDuration());
    }

    public void saveHistory(boolean exit, long time, long position, long duration) {
        History history = exit ? historyForExit() : currentHistory();
        if (host.isLivePlayback()) historyPolicy.saveVisit(history, exit, time);
        else historyPolicy.saveProgress(history, exit, time, position, duration);
    }

    public void onTimeChanged(long time, long position, long duration) {
        History history = currentHistory();
        historyPolicy.updateProgress(history, time, position, duration);
        if (history != null && history.getEnding() > 0 && history.getEnding() + position >= duration) nextEpisode(false);
    }

    public long startPositionMs() {
        return historyPolicy.startPositionMs(state.getHistory());
    }

    private History currentHistory() {
        History history = state.getHistory();
        if (history != null) lastHistory = history;
        return history;
    }

    private History historyForExit() {
        History history = currentHistory();
        return history == null ? lastHistory : history;
    }

    public void onPreloadResult(PlaybackResult<VodPlayRequest> preload) {
        preloader.onResult(preload);
    }

    public void setOpening(long opening) {
        if (state.getHistory() != null) state.getHistory().setOpening(opening);
    }

    public void setEnding(long ending) {
        if (state.getHistory() != null) state.getHistory().setEnding(ending);
    }

    public void setScale(int scale) {
        if (state.getHistory() != null) state.getHistory().setScale(scale);
    }

    public void setRevSort(boolean revSort) {
        if (state.getHistory() != null) state.getHistory().setRevSort(revSort);
    }

    public void setRevPlay(boolean revPlay) {
        if (state.getHistory() != null) state.getHistory().setRevPlay(revPlay);
    }

    private void detailEmpty(boolean shouldFinish) {
        if (shouldFinish || host.isFromCollect()) {
            host.finishVod();
            return;
        }
        String name = host.getVodName();
        if (name.isEmpty()) {
            host.renderEmptyDetail();
        } else {
            host.renderFallbackName(name);
            host.onDetailFallbackScheduled();
            fallbackPolicy.emptyDetail();
        }
    }

    private void detailLoaded(Vod item) {
        VodPlayRequest activeRequest = state.getActiveRequest();
        History history = applyDetail(item);
        if (state.hasFlags()) restoreDetail(activeRequest, history);
        else fallbackPolicy.emptyFlag();
        startLineEnhancements(item);
    }

    /**
     * 详情二次刷新补线路 + 线路测速：详情显示后启动，不阻塞播放。
     * 有 b6_progressive token 才轮询补组；测速开关开时对每组都跑。
     * 换片（requestDetail/reset）即停，旧回调靠代次校验丢弃。
     */
    private void startLineEnhancements(Vod item) {
        stopLineEnhancements();
        int gen = lineGeneration;
        for (Flag flag : new ArrayList<>(state.getFlags())) testSpeed(gen, flag);
        String token = item.getB6Progressive();
        if (!token.isEmpty()) {
            progressive.start(host.getVodKey(), token, new ProgressiveLines.Callback() {
                @Override
                public void onNewFlags(List<Flag> flags) {
                    App.post(() -> {
                        if (gen == lineGeneration) appendProgressiveFlags(gen, flags);
                    });
                }

                @Override
                public void onDone(String reason) {
                    App.post(() -> {
                        if (gen == lineGeneration) maybeAutoSort("progressive-" + reason);
                    });
                }
            });
        }
    }

    private void stopLineEnhancements() {
        lineGeneration++;
        pendingSpeed = 0;
        progressive.stop();
        speedTester.cancel();
    }

    private void appendProgressiveFlags(int gen, List<Flag> items) {
        List<Flag> added = new ArrayList<>();
        for (Flag item : items) {
            Flag target = findFlag(item);
            if (target == null) {
                state.getFlags().add(item);
                added.add(item);
            } else {
                target.mergeEpisodes(item.getEpisodes(), state.getHistory() != null && state.getHistory().isRevSort());
                if (target.equals(state.getFlag())) host.renderEpisodes(target.getEpisodes());
            }
        }
        if (added.isEmpty()) return;
        if (!speedSorted && !(PlayerSetting.isLineSpeedTest() && PlayerSetting.isAutoSortSpeed())) FlagOrder.apply(host.getVodKey(), state.getFlags());
        SpiderDebug.log("B6", "[B6] progressive appended total=%d", state.getFlags().size());
        host.renderFlags(state.getFlags());
        maybeSwitchToFirstFlag(added);
        for (Flag flag : added) testSpeed(gen, flag);
        maybeAutoSort("progressive-append");
    }

    private void testSpeed(int gen, Flag flag) {
        if (!PlayerSetting.isLineSpeedTest()) return;
        pendingSpeed++;
        speedTester.test(host.getVodKey(), flag, speed -> App.post(() -> {
            if (gen != lineGeneration) return;
            flag.setSpeed(speed);
            pendingSpeed = Math.max(0, pendingSpeed - 1);
            host.renderFlagSpeed();
            if (pendingSpeed == 0) maybeAutoSort("speed-done");
        }));
    }

    private void maybeAutoSort(String reason) {
        if (PlayerSetting.isLineSpeedTest() && PlayerSetting.isAutoSortSpeed()) sortFlagsBySpeed(reason);
    }

    /**
     * 自定义排序模式移动一条线路（TV 上下/左右键）：立即重排显示，
     * 不切换播放线路；保存由 {@link #saveFlagOrder()} 在确认时做。
     */
    public void moveFlag(Flag item, int delta) {
        if (!state.hasFlags()) return;
        List<Flag> flags = state.getFlags();
        int from = flags.indexOf(item);
        int to = from + delta;
        if (from < 0 || to < 0 || to >= flags.size()) return;
        flags.remove(from);
        flags.add(to, item);
        speedSorted = false;
        host.renderFlagsSorted(flags, item);
    }

    /** 手机拖拽后同步新顺序并保存（按站点记）。 */
    public void applyFlagOrder(List<Flag> ordered) {
        if (!state.hasFlags() || ordered == null || ordered.isEmpty()) return;
        List<Flag> flags = state.getFlags();
        flags.clear();
        flags.addAll(ordered);
        speedSorted = false;
        saveFlagOrder();
        host.renderFlagsSorted(flags, state.getFlag());
    }

    /** 保存当前显示顺序为该站点的自定义线路顺序。 */
    public void saveFlagOrder() {
        if (state.hasFlags()) FlagOrder.save(host.getVodKey(), state.getFlags());
    }

    /**
     * 按测速降序排线路组（未测/失败垫底，同速保持原序）。
     * 只重排列表，不打断播放，当前选中组保持不变。
     */
    private void sortFlagsBySpeed(String reason) {
        if (!state.hasFlags() || state.getFlags().size() < 2) return;
        speedSorted = true;
        List<Flag> before = new ArrayList<>(state.getFlags());
        state.getFlags().sort(Comparator.comparingDouble((Flag flag) -> flag.getSpeed() > 0 ? flag.getSpeed() : -1).reversed());
        if (before.equals(state.getFlags())) {
            SpiderDebug.log("B6", "[B6] speed sort reason=%s unchanged", reason);
            return;
        }
        StringBuilder order = new StringBuilder();
        for (Flag flag : state.getFlags()) {
            if (order.length() > 0) order.append(" > ");
            order.append(flag.getFlag()).append('(').append(flag.getSpeedText().isEmpty() ? "?" : flag.getSpeedText()).append(')');
        }
        SpiderDebug.log("B6", "[B6] speed sort reason=%s order=%s", reason, order);
        host.renderFlagsSorted(state.getFlags(), state.getFlag());
    }

    private History applyDetail(Vod item) {
        item.checkPic(host.getVodPic());
        item.checkName(host.getVodName());
        List<Flag> flags = item.getFlags();
        speedSorted = false;
        FlagOrder.apply(host.getVodKey(), flags);
        state.setFlags(flags);
        History history = historyPolicy.findOrCreate(host.getHistoryKey(), host.getVodMark(), item);
        state.setHistory(history);
        lastHistory = history;
        host.renderDetail(item, history);
        host.renderFlags(flags);
        host.renderHistory(history);
        host.onDetailFallbackCancelled();
        return history;
    }

    private void restoreDetail(VodPlayRequest activeRequest, History history) {
        if (restorePlaybackSelection(activeRequest)) publishPlaybackMetadata(state.getEpisode());
        else selectFlag(defaultFlag(history), true);
        if (history.isRevSort()) reverseEpisode(true);
        if (state.getPlayingRequest() != null && !host.hasPlaybackSession()) requestSelectedEpisode();
    }

    /**
     * 详情默认选中线路：自定义顺序生效时（已保存顺序且排序后第一条在
     * 已保存顺序内）默认播排序后第一条——谁排第一谁做主线路，不被上次
     * 历史线路盖过（集数/进度仍按历史恢复）；无自定义顺序时沿用历史
     * 线路（resolveFlag 找不到则回退第一条）。已在播/待播的 active
     * request 走 restorePlaybackSelection，不经这里，不会被跳线。
     */
    private Flag defaultFlag(History history) {
        List<String> order = FlagOrder.load(host.getVodKey());
        if (!order.isEmpty() && state.hasFlags() && order.contains(state.getFlags().get(0).getFlag())) {
            Flag first = state.getFlags().get(0);
            SpiderDebug.log("B6", "[B6] flag order default select site=%s flag=%s historyFlag=%s", host.getVodKey(), first.getFlag(), history.getFlag().getFlag());
            return first;
        }
        return history.getFlag();
    }

    /**
     * 渐进补线路（或详情刷新合并）时排第一的线路后补上：尚未开始播放
     * （无 playing request、无播放会话；仅待播请求不算已播）且用户没
     * 手动换过线时切过去播同一集；已在播或已手动换线则不打断、不跳回。
     * 主线路机制正常时排第一先随详情返回，此处只是兜底。
     */
    private void maybeSwitchToFirstFlag(List<Flag> added) {
        if (added.isEmpty() || !state.hasFlags()) return;
        List<String> order = FlagOrder.load(host.getVodKey());
        if (order.isEmpty()) return;
        Flag first = null;
        for (Flag flag : added) if (flag.getFlag().equals(order.get(0))) first = flag;
        if (first == null || first.isSelected()) return;
        boolean playing = state.getPlayingRequest() != null || host.hasPlaybackSession();
        History history = state.getHistory();
        Episode episode = history == null ? null : first.find(history.getVodRemarks(), host.getVodMark().isEmpty());
        if (manualFlagSelected || playing || episode == null || episode.isSelected()) {
            SpiderDebug.log("B6", "[B6] flag order first flag arrived, keep current site=%s flag=%s current=%s manual=%s playing=%s", host.getVodKey(), first.getFlag(), state.getFlag().getFlag(), manualFlagSelected, playing);
            return;
        }
        SpiderDebug.log("B6", "[B6] flag order first flag arrived before playback, switch site=%s flag=%s", host.getVodKey(), first.getFlag());
        selectFlag(first, false);
    }

    private boolean restorePlaybackSelection(VodPlayRequest request) {
        Flag flag = state.findFlag(host.getVodKey(), request);
        Episode episode = state.findEpisode(host.getVodKey(), flag, request);
        if (flag == null || episode == null) return false;
        for (Flag item : state.getFlags()) item.setSelected(flag);
        for (Flag item : state.getFlags()) item.toggle(item == flag, episode);
        historyPolicy.updateEpisode(state.getHistory(), flag, episode);
        host.renderFlagSelection(flag);
        host.renderEpisodes(flag.getEpisodes());
        host.renderEpisodeSelection(episode);
        host.renderQualityVisible(state.getQuality().getUrl().isMulti());
        return true;
    }

    private void requestPlayer(Flag flag, Episode episode) {
        historyPolicy.updateEpisode(state.getHistory(), flag, episode);
        VodPlayRequest request = VodPlayRequest.create(host.getVodKey(), flag, episode);
        state.setPendingRequest(request);
        publishPlaybackMetadata(episode);
        dataSource.playerContent(request);
        host.onPlaybackRequested();
    }

    private Episode findEpisode(VodPlayRequest request) {
        return state.findEpisode(host.getVodKey(), request);
    }

    private MediaMetadata publishPlaybackMetadata(Episode episode) {
        History history = state.getHistory();
        Result result = state.getPlayingRequest() == null ? null : state.getQuality();
        MediaMetadata metadata = VodPlaybackMedia.metadata(history, episode, result);
        state.setPlaybackMetadata(metadata);
        host.renderPlaybackMetadata(metadata);
        return metadata;
    }

    private void seamless(Flag flag) {
        History history = state.getHistory();
        Episode episode = history == null ? null : flag.find(history.getVodRemarks(), host.getVodMark().isEmpty());
        host.renderQualityVisible(episode != null && episode.isSelected() && state.getQuality().getUrl().isMulti());
        if (episode == null || episode.isSelected()) return;
        history.setVodRemarks(episode.getName());
        selectEpisode(episode);
    }

    /** @return 是否为新补上的线路组（已存在只合并集数）。 */
    private boolean mergeFlag(Flag activated, Flag item) {
        Flag target = findFlag(item);
        if (target == null) {
            state.getFlags().add(item);
            return true;
        }
        target.mergeEpisodes(item.getEpisodes(), state.getHistory() != null && state.getHistory().isRevSort());
        if (target.equals(activated)) host.renderEpisodes(target.getEpisodes());
        return false;
    }

    private Flag resolveFlag(Flag item) {
        Flag flag = findFlag(item);
        if (flag != null) return flag;
        return state.getFlags().get(0);
    }

    private Flag findFlag(Flag item) {
        if (item != null) for (Flag flag : state.getFlags()) if (flag.equals(item)) return flag;
        return null;
    }

    private boolean cannotApply(PlaybackResult<VodPlayRequest> playback) {
        VodPlayRequest pending = state.getPendingRequest();
        VodPlayRequest request = playback.request();
        if (host.isHostFinishing() || pending == null || request == null) return true;
        return !pending.matches(request) || findEpisode(request) == null || !request.accepts(playback.result());
    }
}
