package com.github.tvbox.osc.ui.activity;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.util.Rational;
import android.view.KeyEvent;

import androidx.annotation.RequiresApi;
import androidx.lifecycle.ViewModelProvider;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.core.config.PlaybackConfig;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.event.PlaybackFirstFrameEvent;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.player.session.PlaybackUiPort;
import com.github.tvbox.osc.player.session.VodPlaybackEngine;
import com.github.tvbox.osc.ui.dialog.PlaybackPickerDialogs;
import com.github.tvbox.osc.viewmodel.SourceViewModel;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.List;

import me.jessyan.autosize.internal.CustomAdapt;

/**
 * Fullscreen VOD playback Activity host.
 * Delegates all playback session, media resolution, track/subtitle/danmaku, and watchdog
 * orchestration to {@link VodPlaybackEngine}, retaining only Activity lifecycle and PiP duties.
 */
public class PlayActivity extends BaseActivity {
    public static final String BROADCAST_ACTION = "VOD_CONTROL";
    public static final int BROADCAST_ACTION_PREV = 0;
    public static final int BROADCAST_ACTION_PLAYPAUSE = 1;
    public static final int BROADCAST_ACTION_NEXT = 2;

    private VodPlaybackEngine engine;
    private BroadcastReceiver pipActionReceiver;
    private boolean extPlay = false;
    private boolean onStopCalled = false;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_play;
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (engine != null) engine.handleRefreshEvent(event);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onPlaybackFirstFrame(PlaybackFirstFrameEvent event) {
        if (engine != null) engine.handleFirstFrameEvent(event);
    }

    @Override
    protected void init() {
        EventBus.getDefault().register(this);
        hideSystemUI(false);

        SourceViewModel sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
        engine = new VodPlaybackEngine(new VodPlaybackEngine.Host() {
            @Override public String ownerTag() { return "activity"; }
            @Override public Context context() { return mContext; }
            @Override public Activity activity() { return PlayActivity.this; }
            @Override public PlaybackUiPort uiPort() { return PlaybackPickerDialogs.get(); }
            @Override public CustomAdapt customAdapt() { return PlayActivity.this; }
            @Override public boolean isHostAlive() { return !isFinishing() && !isDestroyed(); }
            @Override public boolean isInPictureInPictureMode() {
                return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && PlayActivity.this.isInPictureInPictureMode();
            }
            @Override public void onFatalPlaybackError(String err) { finish(); }
            @Override public void onPlaylistExhausted(boolean inProgress) {
                if (inProgress) finish();
            }
            @Override public void onExternalPlayChanged(boolean value) { extPlay = value; }
        });
        engine.attachViews(
                findViewById(R.id.mVideoView),
                findViewById(R.id.play_load_tip),
                findViewById(R.id.play_loading),
                findViewById(R.id.play_load_error),
                sourceViewModel);

        Intent intent = getIntent();
        if (intent != null && intent.getExtras() != null) {
            Bundle bundle = intent.getExtras();
            engine.loadFromBundle(bundle);
        }
    }

    public void play(boolean reset) {
        if (engine != null) engine.play(reset);
    }

    public void playNext(boolean inProgress) {
        if (engine != null) engine.playNext(inProgress);
    }

    public void playPrevious() {
        if (engine != null) engine.playPrevious();
    }

    @Override
    public void onUserLeaveHint() {
        MyVideoView videoView = engine == null ? null : engine.videoView();
        VodController controller = engine == null ? null : engine.controller();
        if (supportsPiPMode() && !extPlay && videoView != null
                && AppGraph.get().settings().playback().backgroundPlayMode == PlaybackConfig.BG_PIP) {
            int[] size = videoView.getVideoSize();
            int vWidth = size != null && size.length >= 2 ? size[0] : 0;
            int vHeight = size != null && size.length >= 2 ? size[1] : 0;
            Rational ratio;
            if (vWidth > 0 && vHeight > 0) {
                if (((double) vWidth / (double) vHeight) > 2.39) {
                    vHeight = (int) (((double) vWidth) / 2.35);
                }
                ratio = new Rational(vWidth, Math.max(1, vHeight));
            } else {
                ratio = new Rational(16, 9);
            }

            List<android.app.RemoteAction> actions = new ArrayList<>();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                actions.add(generateRemoteAction(android.R.drawable.ic_media_previous, BROADCAST_ACTION_PREV, "Prev", "Play Previous"));
                actions.add(generateRemoteAction(android.R.drawable.ic_media_play, BROADCAST_ACTION_PLAYPAUSE, "Play/Pause", "Play or Pause"));
                actions.add(generateRemoteAction(android.R.drawable.ic_media_next, BROADCAST_ACTION_NEXT, "Next", "Play Next"));
            }
            PictureInPictureParams params = new PictureInPictureParams.Builder()
                    .setAspectRatio(ratio)
                    .setActions(actions)
                    .build();
            enterPictureInPictureMode(params);

            if (controller != null) controller.hideBottom();
            videoView.postDelayed(() -> {
                if (engine != null && engine.videoView() != null
                        && !engine.videoView().isPlaying()
                        && engine.controller() != null) {
                    engine.controller().togglePlay();
                }
            }, 400);
        }
        super.onUserLeaveHint();
    }

    @Override
    public void onBackPressed() {
        VodController controller = engine == null ? null : engine.controller();
        if (controller != null && controller.onBackPressed()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        VodController controller = engine == null ? null : engine.controller();
        if (event != null && controller != null && controller.onKeyEvent(event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        onStopCalled = false;
        if (engine != null) engine.onResume(false);
    }

    @Override
    protected void onStop() {
        super.onStop();
        onStopCalled = true;
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (engine != null) engine.onPause(false);
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private android.app.RemoteAction generateRemoteAction(int iconResId, int actionCode, String title, String desc) {
        final PendingIntent intent = PendingIntent.getBroadcast(
                PlayActivity.this,
                actionCode,
                new Intent(BROADCAST_ACTION).putExtra("action", actionCode),
                0);
        final Icon icon = Icon.createWithResource(PlayActivity.this, iconResId);
        return new android.app.RemoteAction(icon, title, desc, intent);
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode);
        if (supportsPiPMode() && isInPictureInPictureMode) {
            pipActionReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    VodController controller = engine == null ? null : engine.controller();
                    if (intent == null || !BROADCAST_ACTION.equals(intent.getAction()) || controller == null) {
                        return;
                    }
                    int currentStatus = intent.getIntExtra("action", 1);
                    if (currentStatus == BROADCAST_ACTION_PREV) {
                        playPrevious();
                    } else if (currentStatus == BROADCAST_ACTION_PLAYPAUSE) {
                        controller.togglePlay();
                    } else if (currentStatus == BROADCAST_ACTION_NEXT) {
                        playNext(false);
                    }
                }
            };
            registerReceiver(pipActionReceiver, new IntentFilter(BROADCAST_ACTION));
        } else {
            if (onStopCalled && engine != null) {
                engine.releaseForPipClose();
            }
            unregisterPipReceiverQuietly();
        }
    }

    @Override
    protected void onDestroy() {
        unregisterPipReceiverQuietly();
        if (engine != null) {
            engine.destroy("destroy");
            engine = null;
        }
        super.onDestroy();
        EventBus.getDefault().unregister(this);
    }

    private void unregisterPipReceiverQuietly() {
        if (pipActionReceiver != null) {
            try {
                unregisterReceiver(pipActionReceiver);
            } catch (IllegalArgumentException ignored) {
                // Receiver already unregistered.
            }
            pipActionReceiver = null;
        }
    }
}
