package com.github.tvbox.osc.player.host;

import static androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL;
import static androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT;
import static androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.XmlResourceParser;
import android.util.AttributeSet;
import android.util.Xml;
import android.view.View;
import android.view.ViewParent;

import androidx.appcompat.view.ContextThemeWrapper;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.SubtitleView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.player.core.MediaPlayerAdapter;
import com.github.tvbox.osc.player.core.ScaleMode;

/**
 * Media3 PlayerView surface/texture render implementation.
 */
@SuppressLint("ViewConstructor")
public final class PlayerViewRender extends PlayerView implements PlayerRenderView {

    public static PlayerViewRender create(Context context, boolean useSurfaceView) {
        ContextThemeWrapper themeWrapper = new ContextThemeWrapper(
                context, useSurfaceView ? R.style.surfaceType_surface : R.style.surfaceType_texture);
        try {
            XmlResourceParser xml = themeWrapper.getResources().getXml(R.xml.exo_play_view);
            AttributeSet attrs = Xml.asAttributeSet(xml);
            return new PlayerViewRender(themeWrapper, attrs);
        } catch (Throwable ignored) {
            return new PlayerViewRender(themeWrapper, null);
        }
    }

    @androidx.annotation.OptIn(markerClass = UnstableApi.class)
    private PlayerViewRender(Context context, AttributeSet attrs) {
        super(context, attrs, 0);
        setUseController(false);
        SubtitleView subtitleView = getSubtitleView();
        if (subtitleView != null) {
            subtitleView.setAlpha(0f);
        }
    }

    @Override
    public void attachToPlayer(MediaPlayerAdapter player) {
        if (player != null) {
            player.attachPlayerView(this);
        }
    }

    @Override
    public void setVideoSize(int width, int height) {
    }

    @Override
    public void setVideoRotation(int degrees) {
    }

    @UnstableApi
    @Override
    public void setScaleMode(int scaleMode) {
        try {
            switch (scaleMode) {
                case ScaleMode.MATCH_PARENT:
                    setResizeMode(RESIZE_MODE_ZOOM);
                    break;
                case ScaleMode.ORIGINAL:
                    setResizeMode(RESIZE_MODE_FILL);
                    break;
                case ScaleMode.RATIO_16_9:
                    applyAspectRatio(16.0f / 9.0f, RESIZE_MODE_FIT);
                    break;
                case ScaleMode.RATIO_4_3:
                    applyAspectRatio(4.0f / 3.0f, RESIZE_MODE_FIT);
                    break;
                case ScaleMode.CENTER_CROP:
                    if (getHeight() > 0) {
                        applyAspectRatio((float) getWidth() / (float) getHeight(), RESIZE_MODE_ZOOM);
                    } else {
                        setResizeMode(RESIZE_MODE_ZOOM);
                    }
                    break;
                case ScaleMode.DEFAULT:
                default:
                    setResizeMode(RESIZE_MODE_FIT);
                    break;
            }
        } catch (Throwable ignored) {
            // Non-fatal resize fallback.
        }
    }

    @UnstableApi
    private void applyAspectRatio(float ratio, int resizeMode) {
        View surfaceView = getVideoSurfaceView();
        if (surfaceView != null) {
            ViewParent parent = surfaceView.getParent();
            if (parent instanceof AspectRatioFrameLayout) {
                onContentAspectRatioChanged((AspectRatioFrameLayout) parent, ratio);
                setResizeMode(resizeMode);
            }
        }
    }

    @Override
    public View getView() {
        return this;
    }

    @Override
    public void release() {
        setPlayer(null);
    }
}
