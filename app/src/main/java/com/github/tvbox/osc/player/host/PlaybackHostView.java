package com.github.tvbox.osc.player.host;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.player.core.MediaPlayerAdapter;
import com.github.tvbox.osc.player.core.PlaybackState;
import com.github.tvbox.osc.player.core.ProgressStore;
import com.github.tvbox.osc.player.core.ScaleMode;
import com.github.tvbox.osc.util.PlayerHelper;

import java.util.Map;

/**
 * Clean, engine-agnostic video host container replacing Doikki's 1,050-line BaseVideoView + VideoView.
 *
 * Guarantees:
 * - Engine events are guarded by active instance identity (`mMediaPlayer == eventPlayer`).
 * - Saved resume position (`mResumePosition` / `mResumePending`) is strictly independent from
 *   live position updates and applied exactly once on `onPrepared()`.
 * - Native first-frame rendering and audio-only playback start are cleanly separated callbacks.
 */
public class PlaybackHostView extends FrameLayout implements PlaybackControlPort {
    public interface OnRenderedFirstFrameListener {
        void onRenderedFirstFrame();
    }

    public interface OnAudioPlaybackStartedListener {
        void onAudioPlaybackStarted();
    }

    public interface OnPlaybackErrorListener {
        void onPlaybackError(int code, String message);
    }

    protected MediaPlayerAdapter mMediaPlayer;
    protected PlaybackControllerHost mVideoController;
    protected FrameLayout mPlayerContainer;
    protected PlayerRenderView mRenderView;

    protected int mEngineType = PlayerHelper.PLAYER_EXO;
    protected int mRenderType = 0; // 0 = TextureView, 1 = SurfaceView
    protected int mCurrentScreenScaleType = ScaleMode.DEFAULT;
    protected int[] mVideoSize = {0, 0};

    protected String mUrl;
    protected Map<String, String> mHeaders;
    protected String mProgressKey;
    protected long mCurrentPosition;
    protected long mResumePosition;
    protected boolean mResumePending;
    protected boolean mPlayFromZeroOnce;
    protected boolean mIsMute;
    protected boolean mIsLooping;

    protected int mCurrentPlayState = PlaybackState.STATE_IDLE;
    protected int mCurrentPlayerState = PlaybackState.PLAYER_NORMAL;

    @Nullable
    protected ProgressStore mProgressStore;
    @Nullable
    private AudioFocusController mAudioFocus;
    @Nullable
    private OnRenderedFirstFrameListener renderedFirstFrameListener;
    @Nullable
    private OnAudioPlaybackStartedListener audioPlaybackStartedListener;
    @Nullable
    private OnPlaybackErrorListener playbackErrorListener;

    public PlaybackHostView(@NonNull Context context) {
        this(context, null);
    }

    public PlaybackHostView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public PlaybackHostView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mPlayerContainer = new FrameLayout(context);
        mPlayerContainer.setBackgroundColor(Color.BLACK);
        addView(mPlayerContainer, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mAudioFocus = new AudioFocusController(context, new AudioFocusController.Listener() {
            @Override public boolean isPlaying() { return PlaybackHostView.this.isPlaying(); }
            @Override public void pause() { PlaybackHostView.this.pause(); }
            @Override public void start() { PlaybackHostView.this.start(); }
            @Override public void setVolume(float l, float r) {
                if (mMediaPlayer != null && !mIsMute) mMediaPlayer.setVolume(l, r);
            }
        });
    }

    public void setEngineConfig(int engineType, int renderType, int scaleMode) {
        this.mEngineType = engineType;
        this.mRenderType = renderType;
        setScreenScaleType(scaleMode);
    }

    public void setVideoController(@Nullable PlaybackControllerHost controller) {
        if (mVideoController != null) {
            mPlayerContainer.removeView(mVideoController);
        }
        mVideoController = controller;
        if (controller != null) {
            controller.attachControlPort(this);
            mPlayerContainer.addView(controller, new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            controller.setPlayerState(mCurrentPlayerState);
            controller.setPlayState(mCurrentPlayState);
        }
    }

    public void setProgressStore(@Nullable ProgressStore store) {
        this.mProgressStore = store;
    }

    public void setProgressKey(String progressKey) {
        this.mProgressKey = progressKey;
    }

    public void setPlayFromZeroPositionOnce(boolean fromZeroOnce) {
        this.mPlayFromZeroOnce = fromZeroOnce;
    }

    public void setRenderedFirstFrameListener(@Nullable OnRenderedFirstFrameListener listener) {
        this.renderedFirstFrameListener = listener;
    }

    public void setAudioPlaybackStartedListener(@Nullable OnAudioPlaybackStartedListener listener) {
        this.audioPlaybackStartedListener = listener;
    }

    public void setPlaybackErrorListener(@Nullable OnPlaybackErrorListener listener) {
        this.playbackErrorListener = listener;
    }

    public void setUrl(String url) {
        setUrl(url, null);
    }

    public void setUrl(String url, @Nullable Map<String, String> headers) {
        this.mUrl = url;
        this.mHeaders = headers;
    }

    public void setPlayerState(int playerState) {
        mCurrentPlayerState = playerState;
        if (mVideoController != null) {
            mVideoController.setPlayerState(playerState);
        }
    }

    @Nullable
    public MediaPlayerAdapter getMediaPlayer() {
        return mMediaPlayer;
    }

    public int getCurrentPlayState() {
        return mCurrentPlayState;
    }

    @Override
    public int[] getVideoSize() {
        return mVideoSize;
    }

    @Override
    public void start() {
        if (mCurrentPlayState == PlaybackState.STATE_IDLE) {
            startPlay();
        } else if (PlaybackState.isInPlaybackState(mCurrentPlayState) && mMediaPlayer != null) {
            mMediaPlayer.start();
            setPlayState(PlaybackState.STATE_PLAYING);
            if (mAudioFocus != null) mAudioFocus.requestFocus();
            mPlayerContainer.setKeepScreenOn(true);
        }
    }

    private void startPlay() {
        if (TextUtils.isEmpty(mUrl)) return;
        initPlayer();
        addDisplay();
        if (mPlayFromZeroOnce) {
            mResumePosition = 0L;
            mResumePending = false;
            mPlayFromZeroOnce = false;
        } else if (mProgressStore != null && !TextUtils.isEmpty(mProgressKey)) {
            long saved = mProgressStore.getSavedProgress(mProgressKey);
            mResumePosition = Math.max(0L, saved);
            mResumePending = mResumePosition > 0L;
        } else {
            mResumePosition = 0L;
            mResumePending = false;
        }
        mCurrentPosition = 0L;
        if (mAudioFocus != null) mAudioFocus.requestFocus();
        mPlayerContainer.setKeepScreenOn(true);
        setPlayState(PlaybackState.STATE_PREPARING);
        mMediaPlayer.setDataSource(mUrl, mHeaders);
        mMediaPlayer.prepareAsync();
    }

    private void initPlayer() {
        if (mMediaPlayer != null) {
            mMediaPlayer.setEventListener(null);
            mMediaPlayer.release();
        }
        final MediaPlayerAdapter adapter = AppGraph.get().playerFactory().create(getContext(), mEngineType);
        mMediaPlayer = adapter;
        adapter.setEventListener(new MediaPlayerAdapter.EventListener() {
            @Override
            public void onPrepared() {
                if (mMediaPlayer != adapter) return;
                PlaybackHostView.this.onPrepared();
            }

            @Override
            public void onFirstFrameRendered() {
                if (mMediaPlayer != adapter) return;
                PlaybackHostView.this.onFirstFrameRendered();
            }

            @Override
            public void onAudioPlaybackStarted() {
                if (mMediaPlayer != adapter) return;
                PlaybackHostView.this.onAudioPlaybackStarted();
            }

            @Override
            public void onBufferingChanged(boolean buffering, int bufferedPercent) {
                if (mMediaPlayer != adapter) return;
                setPlayState(buffering ? PlaybackState.STATE_BUFFERING : PlaybackState.STATE_BUFFERED);
            }

            @Override
            public void onVideoSizeChanged(int width, int height, int rotationDegrees) {
                if (mMediaPlayer != adapter) return;
                mVideoSize[0] = width;
                mVideoSize[1] = height;
                if (mRenderView != null) {
                    mRenderView.setScaleMode(mCurrentScreenScaleType);
                    mRenderView.setVideoSize(width, height);
                    if (rotationDegrees > 0) mRenderView.setVideoRotation(rotationDegrees);
                }
            }

            @Override
            public void onCompleted() {
                if (mMediaPlayer != adapter) return;
                mPlayerContainer.setKeepScreenOn(false);
                mCurrentPosition = 0L;
                if (mProgressStore != null && !TextUtils.isEmpty(mProgressKey)) {
                    mProgressStore.saveProgress(mProgressKey, 0L);
                }
                setPlayState(PlaybackState.STATE_PLAYBACK_COMPLETED);
            }

            @Override
            public void onError(int code, String message) {
                if (mMediaPlayer != adapter) return;
                mPlayerContainer.setKeepScreenOn(false);
                setPlayState(PlaybackState.STATE_ERROR);
                OnPlaybackErrorListener errListener = playbackErrorListener;
                if (errListener != null && message != null) {
                    errListener.onPlaybackError(code, message);
                }
            }
        });
        adapter.initPlayer();
        adapter.setLooping(mIsLooping);
        if (mIsMute) adapter.setVolume(0f, 0f);
    }

    private void addDisplay() {
        if (mRenderView != null) {
            mPlayerContainer.removeView(mRenderView.getView());
            mRenderView.release();
            mRenderView = null;
        }
        boolean useSurface = mRenderType == 1;
        if (mMediaPlayer != null && mMediaPlayer.prefersPlayerView()) {
            mRenderView = PlayerViewRender.create(getContext(), useSurface);
        } else {
            mRenderView = useSurface ? new SurfaceRender(getContext()) : new TextureRender(getContext());
        }
        mRenderView.setScaleMode(mCurrentScreenScaleType);
        mRenderView.attachToPlayer(mMediaPlayer);
        LayoutParams lp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER);
        mPlayerContainer.addView(mRenderView.getView(), 0, lp);
    }

    public void onPrepared() {
        setPlayState(PlaybackState.STATE_PREPARED);
        if (mResumePending && mResumePosition > 0) {
            seekTo(mResumePosition);
        }
        mResumePending = false;
        mResumePosition = 0L;
        if (mMediaPlayer != null) {
            mMediaPlayer.start();
            setPlayState(PlaybackState.STATE_PLAYING);
        }
    }

    public void onFirstFrameRendered() {
        OnRenderedFirstFrameListener listener = renderedFirstFrameListener;
        if (listener != null) {
            listener.onRenderedFirstFrame();
        }
    }

    public void onAudioPlaybackStarted() {
        OnAudioPlaybackStartedListener listener = audioPlaybackStartedListener;
        if (listener != null) {
            listener.onAudioPlaybackStarted();
        }
    }

    @Override
    public void pause() {
        if (PlaybackState.isInPlaybackState(mCurrentPlayState) && mMediaPlayer != null && mMediaPlayer.isPlaying()) {
            mMediaPlayer.pause();
            setPlayState(PlaybackState.STATE_PAUSED);
            if (mAudioFocus != null) mAudioFocus.abandonFocus();
            mPlayerContainer.setKeepScreenOn(false);
        }
    }

    public void resume() {
        if (PlaybackState.isInPlaybackState(mCurrentPlayState) && mMediaPlayer != null && !mMediaPlayer.isPlaying()) {
            mMediaPlayer.start();
            setPlayState(PlaybackState.STATE_PLAYING);
            if (mAudioFocus != null) mAudioFocus.requestFocus();
            mPlayerContainer.setKeepScreenOn(true);
        }
    }

    public void release() {
        if (mCurrentPlayState == PlaybackState.STATE_IDLE && mMediaPlayer == null) return;
        saveProgressSnapshot();
        if (mMediaPlayer != null) {
            mMediaPlayer.setEventListener(null);
            mMediaPlayer.release();
            mMediaPlayer = null;
        }
        if (mRenderView != null) {
            mPlayerContainer.removeView(mRenderView.getView());
            mRenderView.release();
            mRenderView = null;
        }
        if (mAudioFocus != null) mAudioFocus.abandonFocus();
        mPlayerContainer.setKeepScreenOn(false);
        mCurrentPosition = 0L;
        mResumePosition = 0L;
        mResumePending = false;
        mVideoSize[0] = 0;
        mVideoSize[1] = 0;
        setPlayState(PlaybackState.STATE_IDLE);
    }

    @Override
    public void replay(boolean resetPosition) {
        if (resetPosition) {
            mPlayFromZeroOnce = true;
            mCurrentPosition = 0L;
        }
        release();
        start();
    }

    @Override
    public long getDuration() {
        return mMediaPlayer != null && PlaybackState.isInPlaybackState(mCurrentPlayState)
                ? mMediaPlayer.getDuration() : 0L;
    }

    @Override
    public long getCurrentPosition() {
        if (mMediaPlayer != null && PlaybackState.isInPlaybackState(mCurrentPlayState)) {
            mCurrentPosition = mMediaPlayer.getCurrentPosition();
            return mCurrentPosition;
        }
        return 0L;
    }

    @Override
    public void seekTo(long positionMs) {
        if (mMediaPlayer != null && (PlaybackState.isInPlaybackState(mCurrentPlayState)
                || mCurrentPlayState == PlaybackState.STATE_PREPARED)) {
            mMediaPlayer.seekTo(Math.max(0L, positionMs));
        }
    }

    @Override
    public boolean isPlaying() {
        return mMediaPlayer != null && mMediaPlayer.isPlaying();
    }

    @Override
    public int getBufferedPercentage() {
        return mMediaPlayer == null ? 0 : mMediaPlayer.getBufferedPercentage();
    }

    @Override
    public void setScreenScaleType(int scaleMode) {
        mCurrentScreenScaleType = scaleMode;
        if (mRenderView != null) {
            mRenderView.setScaleMode(scaleMode);
        }
    }

    @Override
    public void setSpeed(float speed) {
        if (mMediaPlayer != null && PlaybackState.isInPlaybackState(mCurrentPlayState)) {
            mMediaPlayer.setSpeed(speed);
        }
    }

    @Override
    public float getSpeed() {
        return mMediaPlayer != null && PlaybackState.isInPlaybackState(mCurrentPlayState)
                ? mMediaPlayer.getSpeed() : 1.0f;
    }

    @Override
    public long getTcpSpeed() {
        return mMediaPlayer == null ? 0L : mMediaPlayer.getTcpSpeed();
    }

    @Override
    public void setMute(boolean isMute) {
        mIsMute = isMute;
        if (mMediaPlayer != null) {
            float v = isMute ? 0f : 1f;
            mMediaPlayer.setVolume(v, v);
        }
    }

    @Override
    public boolean isMute() {
        return mIsMute;
    }

    @Override
    public void togglePlay() {
        if (isPlaying()) pause();
        else start();
    }

    @Override
    public void toggleShowState() {
        if (mVideoController != null) mVideoController.toggleShowState();
    }

    @Override
    public void show() {
        if (mVideoController != null) mVideoController.show();
    }

    @Override
    public void hide() {
        if (mVideoController != null) mVideoController.hide();
    }

    @Override
    public boolean isShowing() {
        return mVideoController != null && mVideoController.isShowing();
    }

    @Override
    public void startFadeOut() {
        if (mVideoController != null) mVideoController.startFadeOut();
    }

    @Override
    public void stopFadeOut() {
        if (mVideoController != null) mVideoController.stopFadeOut();
    }

    @Override
    public void startProgress() {
        if (mVideoController != null) mVideoController.startProgress();
    }

    @Override
    public void stopProgress() {
        if (mVideoController != null) mVideoController.stopProgress();
    }

    @Override
    public void setLocked(boolean locked) {
        if (mVideoController != null) mVideoController.setLocked(locked);
    }

    @Override
    public boolean isLocked() {
        return mVideoController != null && mVideoController.isLocked();
    }

    private void saveProgressSnapshot() {
        if (mProgressStore == null || TextUtils.isEmpty(mProgressKey)) return;
        long pos = getCurrentPosition();
        if (pos > 0L) {
            mProgressStore.saveProgress(mProgressKey, pos);
        }
    }

    private void setPlayState(int playState) {
        mCurrentPlayState = playState;
        if (mVideoController != null) {
            mVideoController.setPlayState(playState);
        }
    }
}
