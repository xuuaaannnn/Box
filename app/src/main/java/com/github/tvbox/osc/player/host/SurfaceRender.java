package com.github.tvbox.osc.player.host;

import android.content.Context;
import android.graphics.PixelFormat;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.core.resource.SurfaceAttachment;
import com.github.tvbox.osc.player.core.MediaPlayerAdapter;
import com.github.tvbox.osc.player.core.ScaleMode;

/**
 * SurfaceView render implementation guarded by {@link SurfaceAttachment} to guarantee
 * single-owner detach and stale-holder protection across rapid player rebinds.
 */
public final class SurfaceRender extends SurfaceView implements PlayerRenderView, SurfaceHolder.Callback {
    private final ScaleMode.MeasureHelper measureHelper = new ScaleMode.MeasureHelper();
    private final SurfaceAttachment attachment = new SurfaceAttachment();
    private MediaPlayerAdapter player;

    public SurfaceRender(@NonNull Context context) {
        super(context);
        SurfaceHolder holder = getHolder();
        holder.addCallback(this);
        holder.setFormat(PixelFormat.RGBA_8888);
    }

    @Override
    public void attachToPlayer(MediaPlayerAdapter nextPlayer) {
        Object previous = attachment.attach(nextPlayer);
        if (previous instanceof MediaPlayerAdapter) {
            ((MediaPlayerAdapter) previous).setDisplay(null);
        }
        this.player = nextPlayer;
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
        Object detached = attachment.release();
        if (detached instanceof MediaPlayerAdapter) {
            ((MediaPlayerAdapter) detached).setDisplay(null);
        }
        player = null;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int[] measured = measureHelper.measure(widthMeasureSpec, heightMeasureSpec);
        setMeasuredDimension(measured[0], measured[1]);
    }

    @Override
    public void surfaceCreated(@NonNull SurfaceHolder holder) {
        MediaPlayerAdapter current = player;
        if (current != null && attachment.attachDisplay(current, holder)) {
            current.setDisplay(holder);
        }
    }

    @Override
    public void surfaceChanged(@NonNull SurfaceHolder holder, int format, int width, int height) {
        MediaPlayerAdapter current = player;
        if (current != null && attachment.attachDisplay(current, holder)) {
            current.setDisplay(holder);
        }
    }

    @Override
    public void surfaceDestroyed(@NonNull SurfaceHolder holder) {
        Object detached = attachment.destroyed(holder);
        if (detached instanceof MediaPlayerAdapter) {
            ((MediaPlayerAdapter) detached).setDisplay(null);
        }
    }
}
