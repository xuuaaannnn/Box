package com.github.tvbox.osc.util;

import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.core.playback.PlaybackSessionIds;
import com.github.tvbox.osc.core.playback.PlaybackTriggerTimeline;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

public final class PlaybackTrace {
    private static final String TAG = "PlaybackTrace";
    private static final AtomicLong NEXT_ID = new AtomicLong(1);
    private static final int DUMP_MAX_BYTES = 64 * 1024;
    private static final int DUMP_MAX_FILES = 20;
    private static final int TRIGGER_CAPACITY = 64;
    private static final PlaybackTriggerTimeline TRIGGERS = new PlaybackTriggerTimeline(TRIGGER_CAPACITY);

    private PlaybackTrace() {
    }

    public static String begin(String sourceKey, String playFlag, String url) {
        return begin(null, sourceKey, playFlag, url);
    }

    public static String begin(String requestedSessionId, String sourceKey, String playFlag, String url) {
        // Measurement origin and playback identity are different planes. A trigger can be retried,
        // but every play needs a fresh opaque generation/preparing ID and permanent tombstone.
        String sessionId = newSessionId();
        if (BuildConfig.PLAYBACK_TRACE_ENABLED) {
            if (requestedSessionId != null && requestedSessionId.matches("[A-Za-z0-9_-]{8,128}")) {
                TRIGGERS.link(sessionId, requestedSessionId);
            }
            event(sessionId, "PLAY_INIT", "source=" + safe(sourceKey) + " flag=" + safe(playFlag) + " url=" + type(url));
        }
        return sessionId;
    }

    public static String beginTrigger(String sourceKey, String playFlag, String url, boolean automaticPreview) {
        String sessionId = newSessionId();
        String origin = automaticPreview ? "auto-preview" : "detail-click";
        if (BuildConfig.PLAYBACK_TRACE_ENABLED) {
            TRIGGERS.start(sessionId, origin, SystemClock.elapsedRealtime());
            event(sessionId, automaticPreview ? "AUTO_PREVIEW_START" : "DETAIL_CLICK",
                    "origin=" + origin + " source=" + safe(sourceKey) + " flag=" + safe(playFlag) + " url=" + type(url));
        }
        return sessionId;
    }

    private static String newSessionId() {
        return PlaybackSessionIds.create(SystemClock.elapsedRealtime(), NEXT_ID.getAndIncrement());
    }

    public static void event(String sessionId, String event) {
        event(sessionId, event, "");
    }

    public static void event(String sessionId, String event, String detail) {
        if (!BuildConfig.PLAYBACK_TRACE_ENABLED) return;
        String timing = TRIGGERS.timing(sessionId, event, SystemClock.elapsedRealtime());
        String safeDetail = (TextUtils.isEmpty(detail) ? "" : " " + safe(detail)) + timing;
        Log.i(TAG, "session=" + safeSession(sessionId) + " event=" + safe(event) + safeDetail);
    }

    public static void error(String sessionId, String event, Throwable error) {
        if (!BuildConfig.PLAYBACK_TRACE_ENABLED) return;
        // Exception messages/stack traces can contain signed URLs or header values; log class only.
        String message = error == null ? "" : error.getClass().getSimpleName();
        Log.e(TAG, "session=" + safeSession(sessionId) + " event=" + safe(event) + " error=" + message);
    }

    /**
     * F0 证据留痕：debug 构建（PLAYBACK_TRACE_ENABLED=true）下将播放列表正文截断至 64KB
     * 落盘到 filesDir/m3u8-trace/，用于抓取含广告样本并比对净化前后差异；
     * release 构建直接返回，永不持久化正文。目录内最多保留最近 20 份，防止无限膨胀。
     */
    public static void dumpPlaylist(String sessionId, String tag, String content) {
        if (!BuildConfig.PLAYBACK_TRACE_ENABLED) return;
        if (content == null) return;
        File dir = new File(App.getInstance().getFilesDir(), "m3u8-trace");
        if (!dir.exists() && !dir.mkdirs()) {
            Log.e(TAG, "dumpPlaylist: cannot create dir " + dir.getAbsolutePath());
            return;
        }
        pruneDumpDir(dir);
        byte[] data = content.getBytes(StandardCharsets.UTF_8);
        int len = Math.min(data.length, DUMP_MAX_BYTES);
        try (FileOutputStream fos = new FileOutputStream(new File(dir, safeSession(sessionId) + "-" + tag + ".m3u8"))) {
            fos.write(data, 0, len);
            fos.flush();
        } catch (Exception e) {
            // 留痕失败不得影响播放链路，但必须显式记录，禁止静默吞错
            Log.e(TAG, "dumpPlaylist failed tag=" + tag, e);
        }
    }

    private static void pruneDumpDir(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length < DUMP_MAX_FILES) return;
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        for (int i = 0; i <= files.length - DUMP_MAX_FILES; i++) {
            if (!files[i].delete()) {
                Log.e(TAG, "pruneDumpDir: failed to delete " + files[i].getName());
            }
        }
    }

    public static String type(String url) {
        if (TextUtils.isEmpty(url)) return "empty";
        if (url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")) return "local-proxy";
        String lower = url.toLowerCase(Locale.US);
        if (lower.contains(".m3u8") || lower.contains("type=m3u8") || lower.contains("format=m3u8")) return "m3u8";
        if (lower.contains(".mpd") || lower.contains("type=mpd")) return "mpd";
        if (lower.startsWith("data:")) return "data";
        if (lower.contains("/share/")) return "share";
        if (lower.startsWith("http")) return "http";
        return "other";
    }

    private static String safeSession(String sessionId) {
        return TextUtils.isEmpty(sessionId) ? "none" : safe(sessionId);
    }

    private static String safe(String value) {
        return value == null ? "null" : value.replace('\n', ' ').replace('\r', ' ');
    }
}
