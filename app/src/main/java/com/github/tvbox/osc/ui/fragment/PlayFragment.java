package com.github.tvbox.osc.ui.fragment;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;

import androidx.lifecycle.ViewModelProvider;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.event.PlaybackFirstFrameEvent;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.player.session.PlaybackUiPort;
import com.github.tvbox.osc.player.session.VodPlaybackEngine;
import com.github.tvbox.osc.ui.activity.DetailActivity;
import com.github.tvbox.osc.ui.dialog.PlaybackPickerDialogs;
import com.github.tvbox.osc.viewmodel.SourceViewModel;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import me.jessyan.autosize.internal.CustomAdapt;

/**
 * Embedded VOD preview Fragment host used by {@link DetailActivity}.
 * Delegates all playback session, media resolution, track/subtitle/danmaku, and watchdog
 * orchestration to {@link VodPlaybackEngine}, retaining only Fragment lifecycle and preview wiring.
 */
public class PlayFragment extends BaseLazyFragment {
    public MyVideoView mVideoView;
    public boolean extPlay;

    private VodPlaybackEngine engine;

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
        mVideoView = findViewById(R.id.mVideoView);
        SourceViewModel sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);

        engine = new VodPlaybackEngine(new VodPlaybackEngine.Host() {
            @Override public String ownerTag() { return "fragment"; }
            @Override public Context context() { return requireContext(); }
            @Override public Activity activity() { return getActivity(); }
            @Override public PlaybackUiPort uiPort() { return PlaybackPickerDialogs.get(); }
            @Override public CustomAdapt customAdapt() { return PlayFragment.this; }
            @Override public boolean isHostAlive() {
                return isAdded() && getActivity() != null && !getActivity().isFinishing();
            }
            @Override public boolean isInPictureInPictureMode() {
                return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                        && mActivity != null
                        && mActivity.isInPictureInPictureMode();
            }
            @Override public void onFatalPlaybackError(String err) {
                // Keep DetailActivity alive when embedded preview fails.
            }
            @Override public void onPlaylistExhausted(boolean inProgress) {
                if (inProgress && mActivity instanceof DetailActivity) {
                    DetailActivity detail = (DetailActivity) mActivity;
                    if (detail.fullWindows) {
                        detail.toggleFullPreview();
                    }
                }
            }
            @Override public void onExternalPlayChanged(boolean value) { extPlay = value; }
        });
        engine.attachViews(
                mVideoView,
                findViewById(R.id.play_load_tip),
                findViewById(R.id.play_loading),
                findViewById(R.id.play_load_error),
                sourceViewModel);
    }

    public VodController getVodController() {
        return engine == null ? null : engine.controller();
    }

    public MyVideoView getPlayer() {
        return mVideoView;
    }

    public void setData(Bundle bundle) {
        if (engine != null) engine.loadFromBundle(bundle);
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

    public void setPlayTitle(boolean show) {
        if (engine != null) engine.setPlayTitleVisible(show);
    }

    public boolean onBackPressed() {
        VodController controller = getVodController();
        return controller != null && controller.onBackPressed();
    }

    public boolean dispatchKeyEvent(KeyEvent event) {
        VodController controller = getVodController();
        return event != null && controller != null && controller.onKeyEvent(event);
    }

    @Override
    public void onPause() {
        super.onPause();
        if (engine != null) engine.onPause(true);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (engine != null) engine.onResume(true);
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (engine != null) engine.onHiddenChanged(hidden);
        super.onHiddenChanged(hidden);
    }

    @Override
    public void onDestroyView() {
        if (engine != null) {
            engine.destroy("destroy-view");
            engine = null;
        }
        mVideoView = null;
        super.onDestroyView();
        EventBus.getDefault().unregister(this);
    }
}
