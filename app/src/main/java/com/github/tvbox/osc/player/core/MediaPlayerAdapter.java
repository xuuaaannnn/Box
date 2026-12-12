package com.github.tvbox.osc.player.core;

import android.view.Surface;
import android.view.SurfaceHolder;

import androidx.annotation.Nullable;
import androidx.media3.ui.PlayerView;

import com.github.tvbox.osc.player.TrackInfo;
import com.github.tvbox.osc.player.TrackInfoBean;

import java.util.Map;

/**
 * Narrow, engine-agnostic playback port.
 *
 * Swapping playback engines (e.g. Media3 -> MPV / VLC / System MediaPlayer) only requires
 * implementing this single adapter and registering it in {@link MediaPlayerFactory}, with
 * zero changes to PlaybackHostView, VodPlaybackEngine, SubtitleEngine, or UI controllers.
 */
public interface MediaPlayerAdapter {
    interface EventListener {
        void onPrepared();

        void onFirstFrameRendered();

        void onAudioPlaybackStarted();

        void onBufferingChanged(boolean buffering, int bufferedPercent);

        void onVideoSizeChanged(int width, int height, int rotationDegrees);

        void onCompleted();

        void onError(int code, String message);
    }

    interface AdaptiveSpeedListener {
        void onAdaptiveSpeedChanged(float newSpeed, boolean downshifted, String reason);
    }

    interface SubtitleCueListener {
        void onCueText(String text);
    }

    void initPlayer();

    void setEventListener(@Nullable EventListener listener);

    void setDataSource(String url, @Nullable Map<String, String> headers);

    void prepareAsync();

    void start();

    void pause();

    void stop();

    void reset();

    void release();

    boolean isPlaying();

    void seekTo(long positionMs);

    long getCurrentPosition();

    long getDuration();

    int getBufferedPercentage();

    default long getBufferedPositionMs() {
        long duration = getDuration();
        if (duration <= 0) return -1L;
        int pct = getBufferedPercentage();
        return pct > 0 ? (long) (duration * (Math.min(100, pct) / 100.0d)) : -1L;
    }

    void setSurface(@Nullable Surface surface);

    void setDisplay(@Nullable SurfaceHolder holder);

    default void attachPlayerView(@Nullable PlayerView playerView) {
        // Engines using a native Surface/TextureView ignore Media3 PlayerView attachment.
    }

    default boolean prefersPlayerView() {
        return false;
    }

    default boolean requiresMainThreadPositionQuery() {
        return false;
    }

    void setVolume(float leftVolume, float rightVolume);

    void setLooping(boolean looping);

    void setSpeed(float speed);

    float getSpeed();

    long getTcpSpeed();

    @Nullable
    default TrackInfo getTrackInfo() {
        return null;
    }

    default void selectTrack(@Nullable TrackInfoBean track) {
        // Optional engine capability.
    }

    default void setAdaptiveSpeedListener(@Nullable AdaptiveSpeedListener listener) {
        // Optional engine capability.
    }

    default void setSubtitleCueListener(@Nullable SubtitleCueListener listener) {
        // Optional engine capability.
    }
}
