package com.github.tvbox.osc.player.host;

/**
 * Unified control bridge exposed by {@link PlaybackHostView} to attached HUD controllers.
 * Replaces Doikki's ControlWrapper + MediaPlayerControl + IVideoController triad.
 */
public interface PlaybackControlPort {
    void start();

    void pause();

    long getDuration();

    long getCurrentPosition();

    void seekTo(long positionMs);

    boolean isPlaying();

    int getBufferedPercentage();

    void setScreenScaleType(int scaleMode);

    void setSpeed(float speed);

    float getSpeed();

    long getTcpSpeed();

    int[] getVideoSize();

    void replay(boolean resetPosition);

    void setMute(boolean isMute);

    boolean isMute();

    void togglePlay();

    void toggleShowState();

    void show();

    void hide();

    boolean isShowing();

    void startFadeOut();

    void stopFadeOut();

    void startProgress();

    void stopProgress();

    void setLocked(boolean locked);

    boolean isLocked();
}
