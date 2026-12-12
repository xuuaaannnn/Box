package com.github.tvbox.osc.player.host;

import android.view.View;

import com.github.tvbox.osc.player.core.MediaPlayerAdapter;

/**
 * Minimal rendering surface contract attached to {@link MediaPlayerAdapter}.
 */
public interface PlayerRenderView {
    void attachToPlayer(MediaPlayerAdapter player);

    void setVideoSize(int width, int height);

    void setVideoRotation(int degrees);

    void setScaleMode(int scaleMode);

    View getView();

    void release();
}
