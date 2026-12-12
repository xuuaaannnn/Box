package com.github.tvbox.osc.player.core;

/**
 * Canonical playback lifecycle states and presentation modes decoupled from any concrete player engine.
 */
public final class PlaybackState {
    public static final int STATE_ERROR = -1;
    public static final int STATE_IDLE = 0;
    public static final int STATE_PREPARING = 1;
    public static final int STATE_PREPARED = 2;
    public static final int STATE_PLAYING = 3;
    public static final int STATE_PAUSED = 4;
    public static final int STATE_PLAYBACK_COMPLETED = 5;
    public static final int STATE_BUFFERING = 6;
    public static final int STATE_BUFFERED = 7;

    public static final int PLAYER_NORMAL = 10;
    public static final int PLAYER_FULL_SCREEN = 11;

    private PlaybackState() {}

    public static boolean isInPlaybackState(int state) {
        return state != STATE_ERROR
                && state != STATE_IDLE
                && state != STATE_PREPARING
                && state != STATE_PREPARED
                && state != STATE_PLAYBACK_COMPLETED;
    }
}
