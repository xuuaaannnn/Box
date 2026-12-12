package com.github.tvbox.osc.player.controller;

import android.app.Activity;
import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.github.tvbox.osc.player.core.PlaybackState;
import com.github.tvbox.osc.player.host.PlaybackControllerHost;
import com.github.tvbox.osc.player.host.PlaybackFormatUtil;

/**
 * Shared touch/gesture (seek, brightness, volume) and status-overlay base controller built on
 * {@link PlaybackControllerHost} with zero Doikki dependencies.
 */
public abstract class BaseController extends PlaybackControllerHost
        implements GestureDetector.OnGestureListener, GestureDetector.OnDoubleTapListener, View.OnTouchListener {

    private GestureDetector mGestureDetector;
    private AudioManager mAudioManager;
    private boolean mIsGestureEnabled = true;
    private int mStreamVolume;
    private float mBrightness;
    private int mSeekPosition;
    private boolean mFirstTouch;
    private boolean mChangePosition;
    private boolean mChangeBrightness;
    private boolean mChangeVolume;
    private boolean mCanChangePosition = true;
    private boolean mEnableInNormal;
    private boolean mCanSlide;
    private int mCurPlayState;
    private boolean mIsDoubleTapTogglePlayEnabled = true;

    protected Handler mHandler;
    protected HandlerCallback mHandlerCallback;

    protected interface HandlerCallback {
        void callback(Message msg);
    }

    private TextView mSlideInfo;
    private ProgressBar mLoading;
    private ProgressBar mLoadingHide;
    private ViewGroup mPauseRoot;
    private TextView mPauseTime;
    private TextView mSpeedTextTop;
    private TextView mSpeedTextTopr;
    private TextView mSpeedTextHide;
    private LinearLayout mSpeedTop;

    private LinearLayout mDialogVolume;
    private LinearLayout mDialogBrightness;
    private ProgressBar mDialogVolumeProgressBar;
    private ProgressBar mDialogBrightnessProgressBar;
    private ProgressBar mDialogVideoProgressBar;
    private ProgressBar mDialogVideoPauseBar;

    private final Runnable mSpeedRunnable = new Runnable() {
        @Override
        public void run() {
            if (mControlWrapper != null) {
                String format = String.format("%.2f", (float) mControlWrapper.getTcpSpeed() / 1024.0 / 1024.0);
                if (mSpeedTextTop != null) mSpeedTextTop.setText(format);
                if (mSpeedTextTopr != null) mSpeedTextTopr.setText(format);
                if (mSpeedTextHide != null) mSpeedTextHide.setText(format);
            }
            mHandler.postDelayed(this, 1000);
        }
    };

    public BaseController(@NonNull Context context) {
        super(context);
        mHandler = new Handler(Looper.getMainLooper(), msg -> {
            switch (msg.what) {
                case 100:
                    if (mSlideInfo != null) {
                        mSlideInfo.setVisibility(VISIBLE);
                        mSlideInfo.setText(String.valueOf(msg.obj));
                    }
                    break;
                case 101:
                    if (mSlideInfo != null) mSlideInfo.setVisibility(GONE);
                    break;
                case 201:
                    if (mDialogVolume != null) mDialogVolume.setVisibility(VISIBLE);
                    break;
                case 202:
                    if (mDialogVolume != null) mDialogVolume.setVisibility(GONE);
                    break;
                case 203:
                    if (mDialogBrightness != null) mDialogBrightness.setVisibility(VISIBLE);
                    break;
                case 204:
                    if (mDialogBrightness != null) mDialogBrightness.setVisibility(GONE);
                    break;
                default:
                    if (mHandlerCallback != null) mHandlerCallback.callback(msg);
                    break;
            }
            return false;
        });
        mHandler.post(mSpeedRunnable);
    }

    public BaseController(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public BaseController(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void initView() {
        super.initView();
        mAudioManager = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        mGestureDetector = new GestureDetector(getContext(), this);
        setOnTouchListener(this);
        mSlideInfo = findViewWithTag("vod_control_slide_info");
        mLoading = findViewWithTag("vod_control_loading");
        mLoadingHide = findViewWithTag("vod_control_loading_hide");
        mPauseRoot = findViewWithTag("vod_control_pause");
        mPauseTime = findViewWithTag("vod_control_pause_t");
        mSpeedTextTop = findViewWithTag("play_speed_top");
        mSpeedTextTopr = findViewWithTag("play_speed_topr");
        mSpeedTextHide = findViewWithTag("play_speed_top_hide");
        mSpeedTop = findViewWithTag("top_container_hide");

        mDialogVolume = findViewWithTag("dialog_volume");
        mDialogBrightness = findViewWithTag("dialog_brightness");
        mDialogVolumeProgressBar = findViewWithTag("progressbar_volume");
        mDialogBrightnessProgressBar = findViewWithTag("progressbar_brightness");
        mDialogVideoProgressBar = findViewWithTag("progressbar_video");
        mDialogVideoPauseBar = findViewWithTag("pausebar_video");
    }

    @Override
    protected void setProgress(int duration, int position) {
        super.setProgress(duration, position);
        if (mPauseTime != null) {
            mPauseTime.setText(PlaybackFormatUtil.stringForTime(position) + " / " + PlaybackFormatUtil.stringForTime(duration));
        }
        int percent = duration > 0 ? (int) (((double) position / (double) duration) * 100) : 0;
        if (mDialogVideoProgressBar != null) mDialogVideoProgressBar.setProgress(percent);
        if (mDialogVideoPauseBar != null) mDialogVideoPauseBar.setProgress(percent);
    }

    @Override
    protected void onPlayStateChanged(int playState) {
        super.onPlayStateChanged(playState);
        switch (playState) {
            case PlaybackState.STATE_IDLE:
            case PlaybackState.STATE_PREPARED:
            case PlaybackState.STATE_ERROR:
            case PlaybackState.STATE_BUFFERED:
                setLoadingVisible(false);
                break;
            case PlaybackState.STATE_PLAYING:
                if (mPauseRoot != null) mPauseRoot.setVisibility(GONE);
                setLoadingVisible(false);
                break;
            case PlaybackState.STATE_PAUSED:
                if (mPauseRoot != null) mPauseRoot.setVisibility(VISIBLE);
                setLoadingVisible(false);
                break;
            case PlaybackState.STATE_PREPARING:
            case PlaybackState.STATE_BUFFERING:
                setLoadingVisible(true);
                break;
            case PlaybackState.STATE_PLAYBACK_COMPLETED:
                setLoadingVisible(false);
                if (mPauseRoot != null) mPauseRoot.setVisibility(GONE);
                break;
            default:
                break;
        }
    }

    private void setLoadingVisible(boolean visible) {
        int vis = visible ? VISIBLE : GONE;
        if (mLoading != null) mLoading.setVisibility(vis);
        if (mLoadingHide != null) mLoadingHide.setVisibility(vis);
        if (mSpeedTop != null) mSpeedTop.setVisibility(vis);
    }

    public void setCanChangePosition(boolean canChangePosition) {
        mCanChangePosition = canChangePosition;
    }

    public void setEnableInNormal(boolean enableInNormal) {
        mEnableInNormal = enableInNormal;
    }

    public void setGestureEnabled(boolean gestureEnabled) {
        mIsGestureEnabled = gestureEnabled;
    }

    public void setDoubleTapTogglePlayEnabled(boolean enabled) {
        mIsDoubleTapTogglePlayEnabled = enabled;
    }

    @Override
    public void setPlayerState(int playerState) {
        super.setPlayerState(playerState);
        if (playerState == PlaybackState.PLAYER_NORMAL) {
            mCanSlide = mEnableInNormal;
        } else if (playerState == PlaybackState.PLAYER_FULL_SCREEN) {
            mCanSlide = true;
        }
    }

    @Override
    public void setPlayState(int playState) {
        mCurPlayState = playState;
        super.setPlayState(playState);
    }

    protected boolean isInPlaybackState() {
        return mControlWrapper != null && PlaybackState.isInPlaybackState(mCurPlayState);
    }

    @Override
    public boolean onTouch(View v, MotionEvent event) {
        return mGestureDetector.onTouchEvent(event);
    }

    @Override
    public boolean onDown(MotionEvent e) {
        if (!isInPlaybackState() || !mIsGestureEnabled || PlaybackFormatUtil.isEdge(getContext(), e)) {
            return true;
        }
        mStreamVolume = mAudioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        Activity activity = PlaybackFormatUtil.scanForActivity(getContext());
        mBrightness = activity == null ? 0f : activity.getWindow().getAttributes().screenBrightness;
        mFirstTouch = true;
        mChangePosition = false;
        mChangeBrightness = false;
        mChangeVolume = false;
        return true;
    }

    @Override
    public boolean onSingleTapConfirmed(MotionEvent e) {
        if (isInPlaybackState()) {
            mControlWrapper.toggleShowState();
        }
        return true;
    }

    @Override
    public boolean onDoubleTap(MotionEvent e) {
        if (mIsDoubleTapTogglePlayEnabled && !isLocked() && isInPlaybackState()) {
            togglePlay();
        }
        return true;
    }

    @Override
    public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
        if (!isInPlaybackState() || !mIsGestureEnabled || !mCanSlide || isLocked()
                || PlaybackFormatUtil.isEdge(getContext(), e1)) {
            return true;
        }
        float deltaX = e1.getX() - e2.getX();
        float deltaY = e1.getY() - e2.getY();
        if (mFirstTouch) {
            mChangePosition = Math.abs(distanceX) >= Math.abs(distanceY);
            if (!mChangePosition) {
                int halfScreen = PlaybackFormatUtil.getScreenWidth(getContext()) / 2;
                if (e2.getX() > halfScreen) mChangeVolume = true;
                else mChangeBrightness = true;
            }
            if (mChangePosition) mChangePosition = mCanChangePosition;
            mFirstTouch = false;
        }
        if (mChangePosition) slideToChangePosition(deltaX);
        else if (mChangeBrightness) slideToChangeBrightness(deltaY);
        else if (mChangeVolume) slideToChangeVolume(deltaY);
        return true;
    }

    protected void slideToChangePosition(float deltaX) {
        deltaX = -deltaX;
        int width = Math.max(1, getMeasuredWidth());
        int duration = (int) mControlWrapper.getDuration();
        int currentPosition = (int) mControlWrapper.getCurrentPosition();
        int position = (int) (deltaX / width * 120000 + currentPosition);
        if (position > duration) position = duration;
        if (position < 0) position = 0;
        updateSeekUI(currentPosition, position, duration);
        mSeekPosition = position;
    }

    protected void updateSeekUI(int curr, int seekTo, int duration) {
    }

    protected void slideToChangeBrightness(float deltaY) {
        Activity activity = PlaybackFormatUtil.scanForActivity(getContext());
        if (activity == null) return;
        Window window = activity.getWindow();
        WindowManager.LayoutParams attributes = window.getAttributes();
        int height = Math.max(1, getMeasuredHeight());
        if (mBrightness <= 0.00f) mBrightness = 0.50f;
        else if (mBrightness < 0.01f) mBrightness = 0.01f;
        float brightness = Math.max(0.01f, Math.min(1.0f, deltaY * 2f / height + mBrightness));
        int percent = (int) (brightness * 100);
        attributes.screenBrightness = brightness;
        window.setAttributes(attributes);
        if (mDialogBrightnessProgressBar != null) mDialogBrightnessProgressBar.setProgress(percent);
        Message msg = Message.obtain();
        msg.what = 203;
        msg.obj = "亮度 " + percent + "%";
        mHandler.sendMessage(msg);
        mHandler.removeMessages(204);
        mHandler.sendEmptyMessageDelayed(204, 600);
    }

    protected void slideToChangeVolume(float deltaY) {
        int streamMaxVolume = mAudioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int height = Math.max(1, getMeasuredHeight());
        float index = Math.max(0f, Math.min(streamMaxVolume, mStreamVolume + (deltaY * 2f / height * streamMaxVolume)));
        int percent = streamMaxVolume > 0 ? (int) (index / streamMaxVolume * 100) : 0;
        mAudioManager.setStreamVolume(AudioManager.STREAM_MUSIC, (int) index, 0);
        if (mDialogVolumeProgressBar != null) mDialogVolumeProgressBar.setProgress(percent);
        Message msg = Message.obtain();
        msg.what = 201;
        msg.obj = "音量 " + percent + "%";
        mHandler.sendMessage(msg);
        mHandler.removeMessages(202);
        mHandler.sendEmptyMessageDelayed(202, 600);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!mGestureDetector.onTouchEvent(event)) {
            int action = event.getAction();
            if (action == MotionEvent.ACTION_UP) {
                if (mSeekPosition > 0 && mControlWrapper != null) {
                    mControlWrapper.seekTo(mSeekPosition);
                    mSeekPosition = 0;
                }
            } else if (action == MotionEvent.ACTION_CANCEL) {
                mSeekPosition = 0;
            }
        }
        return super.onTouchEvent(event);
    }

    @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) { return false; }
    @Override public void onLongPress(MotionEvent e) {}
    @Override public void onShowPress(MotionEvent e) {}
    @Override public boolean onDoubleTapEvent(MotionEvent e) { return false; }
    @Override public boolean onSingleTapUp(MotionEvent e) { return false; }

    public boolean onKeyEvent(KeyEvent event) {
        return false;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (mHandler != null) mHandler.removeCallbacksAndMessages(null);
    }
}
