package com.github.tvbox.osc.player.system;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.TrafficStats;
import android.net.Uri;
import android.os.Build;
import android.view.Surface;
import android.view.SurfaceHolder;

import androidx.annotation.Nullable;

import com.github.tvbox.osc.player.TrackInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.player.core.MediaPlayerAdapter;
import com.github.tvbox.osc.player.host.PlaybackFormatUtil;

import java.util.Map;

/**
 * Fallback Android platform MediaPlayer implementing {@link MediaPlayerAdapter}.
 * Never synthesizes first-frame rendering from onPrepared; waits for native
 * MEDIA_INFO_VIDEO_RENDERING_START and separates audio-only liveness cleanly.
 */
public final class SystemMediaPlayerAdapter implements MediaPlayerAdapter,
        MediaPlayer.OnErrorListener, MediaPlayer.OnCompletionListener,
        MediaPlayer.OnInfoListener, MediaPlayer.OnBufferingUpdateListener,
        MediaPlayer.OnPreparedListener, MediaPlayer.OnVideoSizeChangedListener {

    private final Context appContext;
    private MediaPlayer mediaPlayer;
    private EventListener eventListener;
    private int bufferedPercent;
    private boolean isPreparing;

    public SystemMediaPlayerAdapter(Context context) {
        this.appContext = context.getApplicationContext();
    }

    @Override
    public void initPlayer() {
        mediaPlayer = new MediaPlayer();
        mediaPlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mediaPlayer.setOnErrorListener(this);
        mediaPlayer.setOnCompletionListener(this);
        mediaPlayer.setOnInfoListener(this);
        mediaPlayer.setOnBufferingUpdateListener(this);
        mediaPlayer.setOnPreparedListener(this);
        mediaPlayer.setOnVideoSizeChangedListener(this);
    }

    @Override
    public void setEventListener(@Nullable EventListener listener) {
        this.eventListener = listener;
    }

    @Override
    public void setDataSource(String url, @Nullable Map<String, String> headers) {
        if (mediaPlayer == null) return;
        try {
            mediaPlayer.setDataSource(appContext, Uri.parse(url), headers);
        } catch (Exception e) {
            if (eventListener != null) {
                eventListener.onError(-1, e.getMessage());
            }
        }
    }

    @Override
    public void prepareAsync() {
        if (mediaPlayer == null) return;
        try {
            isPreparing = true;
            mediaPlayer.prepareAsync();
        } catch (IllegalStateException e) {
            if (eventListener != null) eventListener.onError(-1, e.getMessage());
        }
    }

    @Override
    public void start() {
        if (mediaPlayer == null) return;
        try {
            mediaPlayer.start();
        } catch (IllegalStateException e) {
            if (eventListener != null) eventListener.onError(-1, e.getMessage());
        }
    }

    @Override
    public void pause() {
        if (mediaPlayer == null) return;
        try {
            mediaPlayer.pause();
        } catch (IllegalStateException ignored) {
            // Non-fatal state transition.
        }
    }

    @Override
    public void stop() {
        if (mediaPlayer == null) return;
        try {
            mediaPlayer.stop();
        } catch (IllegalStateException ignored) {
            // Non-fatal state transition.
        }
    }

    @Override
    public void reset() {
        if (mediaPlayer == null) return;
        mediaPlayer.reset();
        mediaPlayer.setSurface(null);
        mediaPlayer.setDisplay(null);
        mediaPlayer.setVolume(1f, 1f);
        isPreparing = false;
    }

    @Override
    public void release() {
        if (mediaPlayer == null) return;
        mediaPlayer.setOnErrorListener(null);
        mediaPlayer.setOnCompletionListener(null);
        mediaPlayer.setOnInfoListener(null);
        mediaPlayer.setOnBufferingUpdateListener(null);
        mediaPlayer.setOnPreparedListener(null);
        mediaPlayer.setOnVideoSizeChangedListener(null);
        final MediaPlayer toRelease = mediaPlayer;
        mediaPlayer = null;
        isPreparing = false;
        new Thread(() -> {
            try {
                toRelease.release();
            } catch (Throwable ignored) {
                // Best-effort async platform MediaPlayer release.
            }
        }, "sys-player-release").start();
    }

    @Override
    public boolean isPlaying() {
        try {
            return mediaPlayer != null && mediaPlayer.isPlaying();
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    @Override
    public void seekTo(long positionMs) {
        if (mediaPlayer == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                mediaPlayer.seekTo(positionMs, MediaPlayer.SEEK_CLOSEST);
            } else {
                mediaPlayer.seekTo((int) positionMs);
            }
        } catch (IllegalStateException ignored) {
            // Non-fatal seek on unprepared instance.
        }
    }

    @Override
    public long getCurrentPosition() {
        try {
            return mediaPlayer == null ? 0L : Math.max(0L, mediaPlayer.getCurrentPosition());
        } catch (IllegalStateException ignored) {
            return 0L;
        }
    }

    @Override
    public long getDuration() {
        try {
            return mediaPlayer == null ? 0L : Math.max(0L, mediaPlayer.getDuration());
        } catch (IllegalStateException ignored) {
            return 0L;
        }
    }

    @Override
    public int getBufferedPercentage() {
        return bufferedPercent;
    }

    @Override
    public void setSurface(@Nullable Surface surface) {
        if (mediaPlayer == null) return;
        try {
            mediaPlayer.setSurface(surface);
        } catch (Throwable ignored) {
            // Surface already detached.
        }
    }

    @Override
    public void setDisplay(@Nullable SurfaceHolder holder) {
        if (mediaPlayer == null) return;
        try {
            mediaPlayer.setDisplay(holder);
        } catch (Throwable ignored) {
            // Holder already detached.
        }
    }

    @Override
    public void setVolume(float leftVolume, float rightVolume) {
        if (mediaPlayer != null) {
            try {
                mediaPlayer.setVolume(leftVolume, rightVolume);
            } catch (IllegalStateException ignored) {
                // Ignore volume change on released instance.
            }
        }
    }

    @Override
    public void setLooping(boolean looping) {
        if (mediaPlayer != null) {
            mediaPlayer.setLooping(looping);
        }
    }

    @Override
    public void setSpeed(float speed) {
        if (mediaPlayer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                mediaPlayer.setPlaybackParams(mediaPlayer.getPlaybackParams().setSpeed(speed));
            } catch (Throwable ignored) {
                // Device MediaPlayer may reject extreme speed values.
            }
        }
    }

    @Override
    public float getSpeed() {
        if (mediaPlayer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                float s = mediaPlayer.getPlaybackParams().getSpeed();
                return s > 0f ? s : 1f;
            } catch (Throwable ignored) {
                return 1f;
            }
        }
        return 1f;
    }

    @Override
    public long getTcpSpeed() {
        if (TrafficStats.getUidRxBytes(appContext.getApplicationInfo().uid) == TrafficStats.UNSUPPORTED) {
            return 0L;
        }
        return PlaybackFormatUtil.getNetSpeed(appContext);
    }

    @Nullable
    @Override
    public TrackInfo getTrackInfo() {
        if (mediaPlayer == null) return null;
        TrackInfo data = new TrackInfo();
        try {
            MediaPlayer.TrackInfo[] tracks = mediaPlayer.getTrackInfo();
            if (tracks != null) {
                for (int i = 0; i < tracks.length; i++) {
                    MediaPlayer.TrackInfo info = tracks[i];
                    if (info.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                        TrackInfoBean bean = new TrackInfoBean();
                        bean.name = "音轨 " + (data.getAudio().size() + 1);
                        bean.language = info.getLanguage() == null ? "" : info.getLanguage();
                        bean.trackId = i;
                        data.addAudio(bean);
                    }
                }
            }
        } catch (Throwable ignored) {
            // Optional track discovery.
        }
        return data;
    }

    @Override
    public void selectTrack(@Nullable TrackInfoBean track) {
        if (mediaPlayer == null || track == null) return;
        try {
            mediaPlayer.selectTrack(track.trackId);
        } catch (Throwable ignored) {
            // Optional track selection.
        }
    }

    @Override
    public void onPrepared(MediaPlayer mp) {
        isPreparing = false;
        if (eventListener != null) {
            eventListener.onPrepared();
        }
        start();
        if (!hasVideoTrack() && eventListener != null) {
            eventListener.onAudioPlaybackStarted();
        }
    }

    private boolean hasVideoTrack() {
        if (mediaPlayer == null) return false;
        try {
            MediaPlayer.TrackInfo[] tracks = mediaPlayer.getTrackInfo();
            for (MediaPlayer.TrackInfo info : tracks) {
                if (info.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            return mediaPlayer.getVideoWidth() > 0 && mediaPlayer.getVideoHeight() > 0;
        }
        return false;
    }

    @Override
    public boolean onInfo(MediaPlayer mp, int what, int extra) {
        EventListener listener = eventListener;
        if (listener == null) return true;
        if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
            listener.onFirstFrameRendered();
        } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
            listener.onBufferingChanged(true, bufferedPercent);
        } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
            listener.onBufferingChanged(false, bufferedPercent);
        }
        return true;
    }

    @Override
    public void onBufferingUpdate(MediaPlayer mp, int percent) {
        bufferedPercent = percent;
    }

    @Override
    public void onVideoSizeChanged(MediaPlayer mp, int width, int height) {
        if (eventListener != null && width > 0 && height > 0) {
            eventListener.onVideoSizeChanged(width, height, 0);
        }
    }

    @Override
    public void onCompletion(MediaPlayer mp) {
        if (eventListener != null) eventListener.onCompleted();
    }

    @Override
    public boolean onError(MediaPlayer mp, int what, int extra) {
        if (eventListener != null) {
            eventListener.onError(what, "MediaPlayer error extra=" + extra);
        }
        return true;
    }
}
