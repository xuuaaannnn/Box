package com.github.tvbox.osc.util;

import com.bumptech.glide.Glide;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.core.player.PreparingGuardCore;

/** Android effects derived exclusively from the shared preparing-ID state machine. */
public final class PlaybackResourceGuard {
    private static final PreparingGuardCore CORE = new PreparingGuardCore(pause -> {
        OkGoHelper.tuneForPlayback(pause);
        if (pause) Glide.with(App.getInstance()).pauseRequestsRecursive();
        else Glide.with(App.getInstance()).resumeRequestsRecursive();
        PlaybackTrace.event(null, "RESOURCE_GUARD", "images=" + (pause ? "paused" : "resumed"));
    });

    private PlaybackResourceGuard() {
    }

    public static void enterPlayback(String sessionId) {
        CORE.enter(sessionId);
    }

    public static void switchPlayback(String oldSessionId, String newSessionId) {
        CORE.switchSession(oldSessionId, newSessionId);
    }

    public static void onFirstFrame(String sessionId) {
        CORE.onRenderedFirstFrame(sessionId);
    }

    public static void onAudioPlaybackStarted(String sessionId) {
        // Audio has no video first frame; real start releases preparing without an OBS first-frame event.
        CORE.leave(sessionId);
    }

    public static void leavePlayback(String sessionId, String reason) {
        CORE.leave(sessionId);
        PlaybackTrace.event(sessionId, "RESOURCE_GUARD_LEAVE", "reason=" + PlaybackTrace.type(reason));
    }
}
