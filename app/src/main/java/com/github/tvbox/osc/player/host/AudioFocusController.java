package com.github.tvbox.osc.player.host;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;

/**
 * Lightweight AudioManager focus helper for {@link PlaybackHostView}.
 */
public final class AudioFocusController implements AudioManager.OnAudioFocusChangeListener {
    public interface Listener {
        boolean isPlaying();
        void pause();
        void start();
        void setVolume(float left, float right);
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AudioManager audioManager;
    private final WeakReference<Listener> listenerRef;
    private boolean pausedForLoss;
    private int currentFocus = AudioManager.AUDIOFOCUS_LOSS;

    public AudioFocusController(Context context, Listener listener) {
        this.audioManager = (AudioManager) context.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
        this.listenerRef = new WeakReference<>(listener);
    }

    public void requestFocus() {
        if (audioManager == null || currentFocus == AudioManager.AUDIOFOCUS_GAIN) return;
        int result = audioManager.requestAudioFocus(
                this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            currentFocus = AudioManager.AUDIOFOCUS_GAIN;
        }
    }

    public void abandonFocus() {
        if (audioManager == null) return;
        audioManager.abandonAudioFocus(this);
        currentFocus = AudioManager.AUDIOFOCUS_LOSS;
        pausedForLoss = false;
    }

    @Override
    public void onAudioFocusChange(int focusChange) {
        if (currentFocus == focusChange) return;
        currentFocus = focusChange;
        mainHandler.post(() -> {
            Listener listener = listenerRef.get();
            if (listener == null) return;
            switch (focusChange) {
                case AudioManager.AUDIOFOCUS_GAIN:
                case AudioManager.AUDIOFOCUS_GAIN_TRANSIENT:
                    if (pausedForLoss) {
                        listener.start();
                        pausedForLoss = false;
                    }
                    listener.setVolume(1.0f, 1.0f);
                    break;
                case AudioManager.AUDIOFOCUS_LOSS:
                case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                    if (listener.isPlaying()) {
                        pausedForLoss = true;
                        listener.pause();
                    }
                    break;
                case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                    if (listener.isPlaying()) {
                        listener.setVolume(0.2f, 0.2f);
                    }
                    break;
                default:
                    break;
            }
        });
    }
}
