package com.github.tvbox.osc.player.host;

import android.app.Activity;
import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.widget.FrameLayout;

import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.github.tvbox.osc.player.core.PlaybackState;

/**
 * Lean base controller container replacing Doikki's 650-line BaseVideoController + ControlWrapper.
 * Owns fade-out timer, 1-second progress loop, lock state, and lifecycle hooks cleanly.
 */
public abstract class PlaybackControllerHost extends FrameLayout {
    protected PlaybackControlPort mControlWrapper;
    @Nullable
    protected Activity mActivity;
    protected boolean mShowing;
    protected boolean mIsLocked;
    protected int mDefaultTimeout = 4000;
    private boolean mIsStartProgress;

    private final Runnable mFadeOut = this::hide;
    private final Runnable mShowProgress = new Runnable() {
        @Override
        public void run() {
            int pos = syncProgress();
            if (mControlWrapper != null && mControlWrapper.isPlaying()) {
                postDelayed(this, (long) ((1000 - pos % 1000) / Math.max(0.25f, mControlWrapper.getSpeed())));
            } else {
                mIsStartProgress = false;
            }
        }
    };

    public PlaybackControllerHost(@NonNull Context context) {
        this(context, null);
    }

    public PlaybackControllerHost(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public PlaybackControllerHost(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        initView();
    }

    protected void initView() {
        if (getLayoutId() != 0) {
            LayoutInflater.from(getContext()).inflate(getLayoutId(), this, true);
        }
        mActivity = PlaybackFormatUtil.scanForActivity(getContext());
    }

    @LayoutRes
    protected abstract int getLayoutId();

    public void attachControlPort(@NonNull PlaybackControlPort port) {
        this.mControlWrapper = port;
    }

    public void setPlayState(int playState) {
        onPlayStateChanged(playState);
    }

    public void setPlayerState(int playerState) {
        onPlayerStateChanged(playerState);
    }

    protected void onPlayStateChanged(int playState) {
        switch (playState) {
            case PlaybackState.STATE_IDLE:
            case PlaybackState.STATE_PLAYBACK_COMPLETED:
                mIsLocked = false;
                mShowing = false;
                stopProgress();
                stopFadeOut();
                break;
            case PlaybackState.STATE_PLAYING:
                startProgress();
                break;
            case PlaybackState.STATE_PAUSED:
            case PlaybackState.STATE_ERROR:
                stopProgress();
                break;
            default:
                break;
        }
    }

    protected void onPlayerStateChanged(int playerState) {
    }

    public void show() {
        if (!mShowing) {
            mShowing = true;
            onVisibilityChanged(true);
            startFadeOut();
        }
    }

    public void hide() {
        if (mShowing) {
            stopFadeOut();
            mShowing = false;
            onVisibilityChanged(false);
        }
    }

    protected void onVisibilityChanged(boolean isVisible) {
    }

    public boolean isShowing() {
        return mShowing;
    }

    public void toggleShowState() {
        if (isShowing()) hide();
        else show();
    }

    public void startFadeOut() {
        stopFadeOut();
        postDelayed(mFadeOut, mDefaultTimeout);
    }

    public void stopFadeOut() {
        removeCallbacks(mFadeOut);
    }

    public void startProgress() {
        if (mIsStartProgress) return;
        post(mShowProgress);
        mIsStartProgress = true;
    }

    public void stopProgress() {
        if (!mIsStartProgress) return;
        removeCallbacks(mShowProgress);
        mIsStartProgress = false;
    }

    private int syncProgress() {
        if (mControlWrapper == null) return 0;
        int position = (int) mControlWrapper.getCurrentPosition();
        int duration = (int) mControlWrapper.getDuration();
        setProgress(duration, position);
        return position;
    }

    protected void setProgress(int duration, int position) {
    }

    public void setLocked(boolean locked) {
        this.mIsLocked = locked;
        onLockStateChanged(locked);
    }

    public boolean isLocked() {
        return mIsLocked;
    }

    protected void onLockStateChanged(boolean isLocked) {
    }

    public void togglePlay() {
        if (mControlWrapper == null) return;
        if (mControlWrapper.isPlaying()) {
            mControlWrapper.pause();
        } else {
            mControlWrapper.start();
        }
    }

    public boolean onBackPressed() {
        return false;
    }

    public void destroy() {
        stopProgress();
        stopFadeOut();
    }
}
