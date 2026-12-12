package com.github.tvbox.osc.util;

import android.os.Handler;
import android.os.SystemClock;

import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.player.core.PlaybackState;
import com.github.tvbox.osc.event.PlaybackFirstFrameEvent;

import org.greenrobot.eventbus.EventBus;

public final class PlaybackWatchdog {
    private static final long FIRST_FRAME_TIMEOUT_MS = 15000;
    private static final long STALL_TIMEOUT_MS = 25000;
    private static final long CHECK_INTERVAL_MS = 5000;
    private static final long MIN_PROGRESS_MS = 1000;

    private final Handler handler;
    private final PlayerProvider playerProvider;
    private final Callback callback;

    private String sessionId;
    private String playerOrigin = "unknown";
    private boolean active;
    private boolean paused;
    private boolean recovered;
    private boolean firstFrameSeen;
    private boolean audioPlaybackStarted;
    private long lastPosition;
    private long lastProgressAt;
    private long bufferingStartedAt;
    private long bufferingPosition;

    private final Runnable firstFrameCheck = new Runnable() {
        @Override
        public void run() {
            checkFirstFrame();
        }
    };

    private final Runnable stallCheck = new Runnable() {
        @Override
        public void run() {
            checkStall();
        }
    };

    public PlaybackWatchdog(Handler handler, PlayerProvider playerProvider, Callback callback) {
        this.handler = handler;
        this.playerProvider = playerProvider;
        this.callback = callback;
    }

    public void start(String sessionId, String url, String playerOrigin) {
        boolean sameSession = sessionId != null && sessionId.equals(this.sessionId);
        stop("restart");
        this.sessionId = sessionId;
        this.playerOrigin = playerOrigin == null ? "unknown" : playerOrigin;
        active = true;
        paused = false;
        if (!sameSession) {
            recovered = false;
        }
        firstFrameSeen = false;
        audioPlaybackStarted = false;
        bufferingStartedAt = -1L;
        bufferingPosition = 0L;
        lastPosition = readPosition();
        lastProgressAt = SystemClock.elapsedRealtime();

        PlaybackTrace.event(sessionId, "WATCHDOG_START", "origin=" + this.playerOrigin + " url=" + PlaybackTrace.type(url));
        handler.postDelayed(firstFrameCheck, FIRST_FRAME_TIMEOUT_MS);
        handler.postDelayed(stallCheck, CHECK_INTERVAL_MS);
    }

    public void stop(String reason) {
        handler.removeCallbacks(firstFrameCheck);
        handler.removeCallbacks(stallCheck);
        if (active) {
            PlaybackTrace.event(sessionId, "WATCHDOG_STOP", "reason=" + reason);
        }
        active = false;
        paused = false;
        bufferingStartedAt = -1L;
    }

    public void pause() {
        if (!active) return;
        paused = true;
        handler.removeCallbacks(firstFrameCheck);
        handler.removeCallbacks(stallCheck);
    }

    public void resume() {
        if (!active) return;
        paused = false;
        lastProgressAt = SystemClock.elapsedRealtime();
        lastPosition = readPosition();
        if (!firstFrameSeen && !audioPlaybackStarted) {
            handler.postDelayed(firstFrameCheck, FIRST_FRAME_TIMEOUT_MS);
        }
        handler.postDelayed(stallCheck, CHECK_INTERVAL_MS);
    }

    public void onPlayStateChanged(int playState) {
        if (!active) return;
        if (playState == PlaybackState.STATE_BUFFERING) {
            beginBufferingWindow();
            return;
        }
        if (playState == PlaybackState.STATE_PLAYING) {
            endBufferingWindow("playing");
            PlaybackTrace.event(sessionId, "WATCHDOG_LIVENESS", "state=playing");
            touchProgress();
            return;
        }
        if (playState == PlaybackState.STATE_BUFFERED) {
            endBufferingWindow("buffered");
            touchProgress();
            return;
        }
        if (playState == PlaybackState.STATE_ERROR
                || playState == PlaybackState.STATE_IDLE
                || playState == PlaybackState.STATE_PLAYBACK_COMPLETED) {
            stop("state-" + playState);
        }
    }

    private void checkFirstFrame() {
        if (!active || paused || firstFrameSeen || audioPlaybackStarted) return;
        MyVideoView player = playerProvider.get();
        if (player == null) return;

        int state = player.getCurrentPlayState();
        if (state == PlaybackState.STATE_PLAYING || player.getCurrentPosition() > 0) {
            // Position/play state proves liveness only; only native rendering-info can complete first frame.
            PlaybackTrace.event(sessionId, "WATCHDOG_LIVENESS", "state=" + state + " position=" + player.getCurrentPosition());
            touchProgress();
        }
        if (state == PlaybackState.STATE_ERROR
                || state == PlaybackState.STATE_IDLE
                || state == PlaybackState.STATE_PLAYBACK_COMPLETED) {
            stop("state-" + state);
            return;
        }

        recover("first-frame-timeout", state, player.getTcpSpeed());
    }

    private void checkStall() {
        if (!active || paused) return;
        MyVideoView player = playerProvider.get();
        if (player == null) return;

        int state = player.getCurrentPlayState();
        long position = player.getCurrentPosition();
        if (position > lastPosition + MIN_PROGRESS_MS) {
            touchProgress(position);
        }

        boolean waitingForData = state == PlaybackState.STATE_BUFFERING || player.getTcpSpeed() > 0;
        long stalledFor = SystemClock.elapsedRealtime() - lastProgressAt;
        if ((firstFrameSeen || audioPlaybackStarted) && waitingForData && stalledFor >= STALL_TIMEOUT_MS) {
            recover("position-stalled", state, player.getTcpSpeed());
            return;
        }

        handler.postDelayed(stallCheck, CHECK_INTERVAL_MS);
    }

    private void recover(String reason, int state, long tcpSpeed) {
        if (recovered) {
            // 同会话已恢复过一次仍再次卡死：不再无限黑屏，显式上抛终态由 UI 层报错/换源
            PlaybackTrace.event(sessionId, "WATCHDOG_GIVEUP", "reason=" + reason + " state=" + state);
            stop("giveup");
            callback.giveUp(reason, readPosition(), state, tcpSpeed);
            return;
        }
        recovered = true;
        active = false;
        handler.removeCallbacks(firstFrameCheck);
        handler.removeCallbacks(stallCheck);

        long position = readPosition();
        PlaybackTrace.event(sessionId, "WATCHDOG_RECOVER", "reason=" + reason + " state=" + state + " position=" + position + " speed=" + tcpSpeed);
        callback.recover(reason, position, state, tcpSpeed);
    }

    private void beginBufferingWindow() {
        if (bufferingStartedAt >= 0L) return;
        bufferingStartedAt = SystemClock.elapsedRealtime();
        bufferingPosition = readPosition();
        PlaybackTrace.event(sessionId, "PLAYER_BUFFERING_START", "origin=" + playerOrigin + " position=" + bufferingPosition);
    }

    private void endBufferingWindow(String outcome) {
        if (bufferingStartedAt < 0L) return;
        long duration = Math.max(0L, SystemClock.elapsedRealtime() - bufferingStartedAt);
        PlaybackTrace.event(sessionId, "PLAYER_BUFFERING_END", "origin=" + playerOrigin + " outcome=" + outcome
                + " durationMs=" + duration + " fromPosition=" + bufferingPosition
                + " position=" + readPosition());
        bufferingStartedAt = -1L;
    }

    /** Pure-audio start is liveness/resource restoration only, never rendered-first-frame. */
    public void onAudioPlaybackStarted() {
        if (!active || firstFrameSeen || audioPlaybackStarted) return;
        audioPlaybackStarted = true;
        handler.removeCallbacks(firstFrameCheck);
        PlaybackTrace.event(sessionId, "WATCHDOG_LIVENESS", "state=audio-started");
        PlaybackResourceGuard.onAudioPlaybackStarted(sessionId);
    }

    public void onRenderedFirstFrame() {
        if (!active) return;
        markFirstFrame();
    }

    private void markFirstFrame() {
        if (firstFrameSeen) return;
        firstFrameSeen = true;
        handler.removeCallbacks(firstFrameCheck);
        PlaybackTrace.event(sessionId, "PLAYER_FIRST_FRAME", "origin=" + playerOrigin + " signal=rendered-first-frame");
        PlaybackResourceGuard.onFirstFrame(sessionId);
        EventBus.getDefault().post(new PlaybackFirstFrameEvent(sessionId));
    }

    private void touchProgress() {
        touchProgress(readPosition());
    }

    private void touchProgress(long position) {
        lastPosition = Math.max(position, 0);
        lastProgressAt = SystemClock.elapsedRealtime();
    }

    private long readPosition() {
        MyVideoView player = playerProvider.get();
        return player == null ? 0 : Math.max(player.getCurrentPosition(), 0);
    }

    public interface PlayerProvider {
        MyVideoView get();
    }

    public interface Callback {
        void recover(String reason, long position, int playState, long tcpSpeed);

        /** 单次自动恢复后仍在同位置卡死：终态上报，UI 层必须给出明确错误而非无限黑屏 */
        void giveUp(String reason, long position, int playState, long tcpSpeed);
    }
}
