package com.github.tvbox.osc.util;

import com.bumptech.glide.Glide;
import com.github.tvbox.osc.base.App;
import com.github.catvod.crawler.JsLoader;
import com.github.tvbox.osc.core.player.PlaybackExclusivityCore;
import com.lzy.okgo.OkGo;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Suspends replaceable background work from playback preparation until session teardown. */
public final class PlaybackResourceGuard {
    public interface BackgroundListener {
        void onPlaybackExclusiveChanged(boolean exclusive);
    }

    private static final Set<BackgroundListener> LISTENERS = ConcurrentHashMap.newKeySet();
    private static volatile String playbackSourceKey = "";
    private static final PlaybackExclusivityCore CORE = new PlaybackExclusivityCore(exclusive -> {
        if (exclusive) {
            OkGo.getInstance().cancelTag("search");
            OkGo.getInstance().cancelTag("quick_search");
            OkGo.getInstance().cancelTag("fenci");
        } else {
            JsLoader.resume();
        }
        for (BackgroundListener listener : LISTENERS) listener.onPlaybackExclusiveChanged(exclusive);
        if (exclusive) Glide.with(App.getInstance()).pauseRequestsRecursive();
        else Glide.with(App.getInstance()).resumeRequestsRecursive();
        PlaybackTrace.event(null, "PLAYBACK_EXCLUSIVE", "active=" + exclusive);
    });

    private PlaybackResourceGuard() {
    }

    public static void enterPlayback(String sessionId, String sourceKey) {
        playbackSourceKey = sourceKey == null ? "" : sourceKey;
        CORE.enter(sessionId);
        if (CORE.isExclusive()) JsLoader.suspendExcept(playbackSourceKey);
    }

    public static void switchPlayback(String oldSessionId, String newSessionId, String sourceKey) {
        playbackSourceKey = sourceKey == null ? "" : sourceKey;
        CORE.switchSession(oldSessionId, newSessionId);
        if (CORE.isExclusive()) JsLoader.suspendExcept(playbackSourceKey);
    }

    public static void onFirstFrame(String sessionId) {
        CORE.onPlaybackReady(sessionId);
    }

    public static void onAudioPlaybackStarted(String sessionId) {
        CORE.onPlaybackReady(sessionId);
    }

    public static boolean isExclusive() {
        return CORE.isExclusive();
    }

    public static void addBackgroundListener(BackgroundListener listener) {
        if (listener == null) return;
        LISTENERS.add(listener);
        if (isExclusive()) listener.onPlaybackExclusiveChanged(true);
    }

    public static void removeBackgroundListener(BackgroundListener listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    public static void leavePlayback(String sessionId, String reason) {
        CORE.leave(sessionId);
        if (!CORE.isExclusive()) playbackSourceKey = "";
        PlaybackTrace.event(sessionId, "RESOURCE_GUARD_LEAVE", "reason=" + PlaybackTrace.type(reason));
    }
}
