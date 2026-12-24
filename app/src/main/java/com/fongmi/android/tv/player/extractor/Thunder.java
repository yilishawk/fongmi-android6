package com.fongmi.android.tv.player.extractor;

import android.net.Uri;
import android.os.SystemClock;

import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.exception.ExtractException;
import com.fongmi.android.tv.utils.Download;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Crypto;
import com.github.catvod.utils.Path;
import com.xunlei.downloadlib.XLTaskHelper;
import com.xunlei.downloadlib.parameter.GetTaskId;
import com.xunlei.downloadlib.parameter.TorrentFileInfo;
import com.xunlei.downloadlib.parameter.XLTaskInfo;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

public class Thunder implements Source.Extractor {

    private GetTaskId taskId;

    @Override
    public boolean match(Uri uri) {
        return List.of("magnet", "ed2k").contains(UrlUtil.scheme(uri));
    }

    @Override
    public String fetch(String url) throws Exception {
        return url.startsWith("magnet") ? addTorrentTask(UrlUtil.uri(url)) : addThunderTask(url);
    }

    private String addTorrentTask(Uri uri) throws Exception {
        File torrent = new File(uri.getPath());
        File parent = torrent.getParentFile();
        String name = uri.getQueryParameter("name");
        int index = Integer.parseInt(uri.getQueryParameter("index"));
        taskId = XLTaskHelper.get().addTorrentTask(torrent, parent, index);
        long start = SystemClock.elapsedRealtime();
        XLTaskInfo info = null;
        while (SystemClock.elapsedRealtime() - start < Constant.TIMEOUT_VOD) {
            info = XLTaskHelper.get().getBtSubTaskInfo(taskId, index).mTaskInfo;
            if (info.mTaskStatus == 3) {
                log("subtask", start, info, torrent);
                throw new ExtractException(info.getErrorMsg());
            }
            if (info.mTaskStatus != 0) {
                log("subtask", start, info, torrent);
                return XLTaskHelper.get().getLocalUrl(new File(parent, name));
            }
            SystemClock.sleep(100);
        }
        log("subtask-timeout", start, info, torrent);
        throw new ExtractException(ResUtil.getString(R.string.error_play_timeout));
    }

    private static void log(String stage, long start, XLTaskInfo info, File saveFile) {
        SpiderDebug.log("thunder", "stage=%s cost=%dms status=%d errorCode=%d downloadSize=%d saveFileExists=%s",
                stage, SystemClock.elapsedRealtime() - start,
                info == null ? -1 : info.mTaskStatus,
                info == null ? -1 : info.mErrorCode,
                info == null ? -1 : info.mDownloadSize,
                saveFile != null && saveFile.exists());
    }

    private String addThunderTask(String url) {
        File folder = Path.thunder(Crypto.md5(url));
        taskId = XLTaskHelper.get().addThunderTask(url, folder);
        return XLTaskHelper.get().getLocalUrl(taskId.getSaveFile());
    }

    @Override
    public void stop() {
        if (taskId == null) return;
        XLTaskHelper.get().deleteTask(taskId);
        XLTaskHelper.get().release();
        taskId = null;
    }

    @Override
    public void exit() {
        XLTaskHelper.get().release();
    }

    public record Parser(String url) implements Callable<List<Episode>> {

        private static final Pattern PATTERN = Pattern.compile("(magnet|thunder|ed2k):.*");

        public static boolean match(String url) {
            return PATTERN.matcher(url).find() || isTorrent(url);
        }

        public static Parser get(String url) {
            return new Parser(url);
        }

        private static boolean isTorrent(String url) {
            return !url.startsWith("magnet") && url.split(";")[0].toLowerCase().endsWith(".torrent");
        }

        private Episode create(GetTaskId taskId) {
            return Episode.create(taskId.getFileName(), taskId.getRealUrl());
        }

        private Episode create(TorrentFileInfo info) {
            return Episode.create(info.getFileName(), info.getSize(), info.getPlayUrl());
        }

        @Override
        public List<Episode> call() throws Exception {
            boolean torrent = isTorrent(url);
            GetTaskId taskId = XLTaskHelper.get().parse(url, Path.thunder(Crypto.md5(url)));
            if (!torrent && !taskId.getRealUrl().startsWith("magnet")) return Arrays.asList(create(taskId));
            if (torrent && url.startsWith("http")) Download.create(url, taskId.getSaveFile()).get();
            try {
                if (!torrent) waitDone(taskId);
                return XLTaskHelper.get().getTorrentInfo(taskId.getSaveFile()).getMedias().stream().map(this::create).toList();
            } finally {
                XLTaskHelper.get().stopTask(taskId);
            }
        }

        private void waitDone(GetTaskId taskId) throws Exception {
            long start = SystemClock.elapsedRealtime();
            XLTaskInfo info = null;
            while (SystemClock.elapsedRealtime() - start < Constant.TIMEOUT_VOD) {
                info = XLTaskHelper.get().getTaskInfo(taskId);
                if (info.getTaskStatus() == 3) {
                    log("metadata", start, info, taskId.getSaveFile());
                    throw new ExtractException(info.getErrorMsg());
                }
                if (info.getTaskStatus() == 2) {
                    log("metadata", start, info, taskId.getSaveFile());
                    return;
                }
                SystemClock.sleep(100);
            }
            log("metadata-timeout", start, info, taskId.getSaveFile());
            throw new ExtractException(ResUtil.getString(R.string.error_play_timeout));
        }
    }
}
