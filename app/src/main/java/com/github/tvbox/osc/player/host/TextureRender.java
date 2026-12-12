package com.github.tvbox.osc.player.host;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.player.core.MediaPlayerAdapter;
import com.github.tvbox.osc.player.core.ScaleMode;

/**
 * TextureView render implementation for non-PlayerView engines (e.g. System MediaPlayer, MPV).
 */
public final class TextureRender extends TextureView implements PlayerRenderView, TextureView.SurfaceTextureListener {
    private final ScaleMode.MeasureHelper measureHelper = new ScaleMode.MeasureHelper();
    private SurfaceTexture savedTexture;
    private Surface surface;
    private MediaPlayerAdapter player;

    public TextureRender(@NonNull Context context) {
        super(context);
        setSurfaceTextureListener(this);
    }

    @Override
    public void attachToPlayer(MediaPlayerAdapter player) {
        this.player = player;
        if (surface != null && player != null) {
            player.setSurface(surface);
        }
    }

    @Override
    public void setVideoSize(int width, int height) {
        if (width > 0 && height > 0) {
            measureHelper.setVideoSize(width, height);
            requestLayout();
        }
    }

    @Override
    public void setVideoRotation(int degrees) {
        measureHelper.setVideoRotation(degrees);
        setRotation(degrees);
    }

    @Override
    public void setScaleMode(int scaleMode) {
        measureHelper.setScaleMode(scaleMode);
        requestLayout();
    }

    @Override
    public View getView() {
        return this;
    }

    @Override
    public void release() {
        if (player != null) {
            player.setSurface(null);
            player = null;
        }
        if (surface != null) {
            surface.release();
            surface = null;
        }
        if (savedTexture != null) {
            savedTexture.release();
            savedTexture = null;
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int[] measured = measureHelper.measure(widthMeasureSpec, heightMeasureSpec);
        setMeasuredDimension(measured[0], measured[1]);
    }

    @Override
    public void onSurfaceTextureAvailable(@NonNull SurfaceTexture surfaceTexture, int width, int height) {
        if (savedTexture != null) {
            setSurfaceTexture(savedTexture);
        } else {
            savedTexture = surfaceTexture;
            surface = new Surface(surfaceTexture);
            if (player != null) {
                player.setSurface(surface);
            }
        }
    }

    @Override
    public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture surface, int width, int height) {
    }

    @Override
    public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surface) {
        return false;
    }

    @Override
    public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surface) {
    }
}
