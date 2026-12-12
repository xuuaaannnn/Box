package com.github.tvbox.osc.player.media3;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.TrafficStats;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.MappingTrackSelector;
import androidx.media3.ui.PlayerView;

import com.github.tvbox.osc.core.config.PlaybackConfig;
import com.github.tvbox.osc.core.config.SettingsStore;
import com.github.tvbox.osc.core.playback.PlaybackBufferPolicy;
import com.github.tvbox.osc.core.playback.PlaybackSpeedPolicy;
import com.github.tvbox.osc.network.HttpClientFactory;
import com.github.tvbox.osc.player.TrackInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.player.core.MediaPlayerAdapter;
import com.github.tvbox.osc.player.host.PlaybackFormatUtil;
import com.github.tvbox.osc.util.LowEndProfile;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Primary Media3 (ExoPlayer) engine implementing {@link MediaPlayerAdapter}.
 * Owns LowEndProfile LoadControl, adaptive speed downshifting, track discovery/selection,
 * internal subtitle cues, and isolated proxy fallback.
 */
public final class Media3PlayerAdapter implements MediaPlayerAdapter, Player.Listener {
    private static final String TAG = "Media3PlayerAdapter";

    private final Context appContext;
    private final SettingsStore settings;
    private final Media3SourceBuilder sourceBuilder;

    private ExoPlayer player;
    private MediaSource mediaSource;
    private DefaultTrackSelector trackSelector;
    private ExoTrackNameProvider trackNameProvider;
    private PlaybackParameters speedParams;
    private EventListener eventListener;
    private AdaptiveSpeedListener adaptiveSpeedListener;
    private SubtitleCueListener subtitleCueListener;

    private boolean isPreparing;
    private String sourceUrl;
    private Map<String, String> sourceHeaders;
    private String proxyHost;
    private int proxyPort = -1;
    private int retriedTimes = 0;

    private final PlaybackSpeedPolicy speedPolicy = new PlaybackSpeedPolicy();
    private final AnalyticsListener analyticsListener = new AnalyticsListener() {
        @Override
        public void onDroppedVideoFrames(@NonNull EventTime eventTime, int droppedFrames, long elapsedMs) {
            applyAdaptiveSpeed(speedPolicy.onDroppedFrames(droppedFrames, SystemClock.elapsedRealtime()));
        }

        @Override
        public void onVideoFrameProcessingOffset(@NonNull EventTime eventTime, long totalProcessingOffsetUs,
                                                 int frameCount) {
            applyAdaptiveSpeed(speedPolicy.onRenderedFrames(frameCount, SystemClock.elapsedRealtime()));
        }
    };

    public Media3PlayerAdapter(Context context, HttpClientFactory http, SettingsStore settings) {
        this.appContext = context.getApplicationContext();
        this.settings = settings;
        this.sourceBuilder = new Media3SourceBuilder(appContext, http);
    }

    @SuppressLint("UnsafeOptInUsageError")
    @Override
    public void initPlayer() {
        DefaultRenderersFactory renderersFactory = new DefaultRenderersFactory(appContext);
        int exoExtMode = settings.playback().exoRendererMode;
        int rendererModeValue = exoExtMode == PlaybackConfig.EXO_EXT_ON
                ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                : (exoExtMode == PlaybackConfig.EXO_EXT_OFF
                ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        renderersFactory.setExtensionRendererMode(rendererModeValue);
        renderersFactory.setEnableDecoderFallback(true);

        trackSelector = new DefaultTrackSelector(appContext);
        trackSelector.setParameters(trackSelector.getParameters().buildUpon()
                .setPreferredTextLanguage(Locale.getDefault().getISO3Language())
                .setTunnelingEnabled(false));

        PlaybackBufferPolicy bufferPolicy = LowEndProfile.bufferPolicy(appContext);
        LoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                        bufferPolicy.minBufferMs,
                        bufferPolicy.maxBufferMs,
                        bufferPolicy.bufferForPlaybackMs,
                        bufferPolicy.bufferForPlaybackAfterRebufferMs)
                .setTargetBufferBytes(bufferPolicy.targetBufferBytes)
                .setBackBuffer(bufferPolicy.backBufferDurationMs, false)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();

        player = new ExoPlayer.Builder(appContext)
                .setLoadControl(loadControl)
                .setRenderersFactory(renderersFactory)
                .setTrackSelector(trackSelector)
                .build();
        player.setPlayWhenReady(true);
        player.addListener(this);
        player.addAnalyticsListener(analyticsListener);
        proxyHost = null;
        proxyPort = -1;
        retriedTimes = 0;
    }

    @Override
    public void setEventListener(@Nullable EventListener listener) {
        this.eventListener = listener;
    }

    @Override
    public void setAdaptiveSpeedListener(@Nullable AdaptiveSpeedListener listener) {
        this.adaptiveSpeedListener = listener;
    }

    @Override
    public void setSubtitleCueListener(@Nullable SubtitleCueListener listener) {
        this.subtitleCueListener = listener;
    }

    @Override
    public void setDataSource(String url, @Nullable Map<String, String> headers) {
        this.sourceUrl = url;
        this.sourceHeaders = headers;
        this.mediaSource = sourceBuilder.build(url, headers, -1, proxyHost, proxyPort);
    }

    @SuppressLint("UnsafeOptInUsageError")
    @Override
    public void prepareAsync() {
        if (player == null || mediaSource == null) return;
        if (speedParams != null) {
            player.setPlaybackParameters(speedParams);
        }
        isPreparing = true;
        player.setMediaSource(mediaSource);
        player.prepare();
    }

    @Override
    public void start() {
        if (player != null) player.setPlayWhenReady(true);
    }

    @Override
    public void pause() {
        if (player != null) player.setPlayWhenReady(false);
    }

    @Override
    public void stop() {
        if (player != null) player.stop();
    }

    @Override
    public void reset() {
        if (player != null) {
            player.stop();
            player.clearMediaItems();
            player.setVideoSurface(null);
            isPreparing = false;
        }
    }

    @Override
    public void release() {
        if (player != null) {
            player.removeListener(this);
            player.removeAnalyticsListener(analyticsListener);
            player.release();
            player = null;
        }
        isPreparing = false;
        speedParams = null;
        speedPolicy.reset(SystemClock.elapsedRealtime());
    }

    @Override
    public boolean isPlaying() {
        if (player == null) return false;
        int state = player.getPlaybackState();
        return (state == Player.STATE_BUFFERING || state == Player.STATE_READY) && player.getPlayWhenReady();
    }

    @Override
    public void seekTo(long positionMs) {
        if (player != null) player.seekTo(positionMs);
    }

    @Override
    public long getCurrentPosition() {
        return player == null ? 0L : Math.max(0L, player.getCurrentPosition());
    }

    @Override
    public long getDuration() {
        return player == null ? 0L : Math.max(0L, player.getDuration());
    }

    @Override
    public int getBufferedPercentage() {
        return player == null ? 0 : player.getBufferedPercentage();
    }

    @Override
    public long getBufferedPositionMs() {
        return player == null ? 0L : Math.max(0L, player.getBufferedPosition());
    }

    @Override
    public void setSurface(@Nullable Surface surface) {
        if (player != null) player.setVideoSurface(surface);
    }

    @Override
    public void setDisplay(@Nullable SurfaceHolder holder) {
        setSurface(holder == null ? null : holder.getSurface());
    }

    @Override
    public void attachPlayerView(@Nullable PlayerView playerView) {
        if (playerView != null && player != null) {
            playerView.setPlayer(player);
        }
    }

    @Override
    public boolean prefersPlayerView() {
        return true;
    }

    @Override
    public boolean requiresMainThreadPositionQuery() {
        return true;
    }

    @Override
    public void setVolume(float leftVolume, float rightVolume) {
        if (player != null) player.setVolume((leftVolume + rightVolume) * 0.5f);
    }

    @Override
    public void setLooping(boolean looping) {
        if (player != null) {
            player.setRepeatMode(looping ? Player.REPEAT_MODE_ALL : Player.REPEAT_MODE_OFF);
        }
    }

    @Override
    public void setSpeed(float speed) {
        speedPolicy.setUserSpeed(speed, SystemClock.elapsedRealtime());
        speedParams = new PlaybackParameters(speed);
        if (player != null) player.setPlaybackParameters(speedParams);
    }

    @Override
    public float getSpeed() {
        return speedParams != null ? speedParams.speed : 1.0f;
    }

    @Override
    public long getTcpSpeed() {
        if (TrafficStats.getUidRxBytes(appContext.getApplicationInfo().uid) == TrafficStats.UNSUPPORTED) {
            return 0L;
        }
        return PlaybackFormatUtil.getNetSpeed(appContext);
    }

    @SuppressLint("UnsafeOptInUsageError")
    @Nullable
    @Override
    public TrackInfo getTrackInfo() {
        if (trackSelector == null || player == null) return null;
        TrackInfo data = new TrackInfo();
        MappingTrackSelector.MappedTrackInfo mapped = trackSelector.getCurrentMappedTrackInfo();
        if (mapped == null) return data;
        if (trackNameProvider == null) {
            trackNameProvider = new ExoTrackNameProvider(appContext.getResources());
        }
        String selectedAudioId = "";
        String selectedSubtitleId = "";
        for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
            if (!group.isSelected()) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSelected(i)) continue;
                Format fmt = group.getTrackFormat(i);
                if (MimeTypes.isAudio(fmt.sampleMimeType)) selectedAudioId = fmt.id;
                if (MimeTypes.isText(fmt.sampleMimeType)) selectedSubtitleId = fmt.id;
            }
        }
        for (int renderIdx = 0; renderIdx < mapped.getRendererCount(); renderIdx++) {
            TrackGroupArray groupArray = mapped.getTrackGroups(renderIdx);
            for (int groupIdx = 0; groupIdx < groupArray.length; groupIdx++) {
                TrackGroup group = groupArray.get(groupIdx);
                for (int fmtIdx = 0; fmtIdx < group.length; fmtIdx++) {
                    Format format = group.getFormat(fmtIdx);
                    if (MimeTypes.isAudio(format.sampleMimeType)) {
                        TrackInfoBean bean = new TrackInfoBean();
                        bean.name = (data.getAudio().size() + 1) + "："
                                + trackNameProvider.getTrackName(format) + "[" + format.codecs + "]";
                        bean.language = "";
                        bean.trackId = fmtIdx;
                        bean.selected = !StringUtils.isEmpty(selectedAudioId) && selectedAudioId.equals(format.id);
                        bean.trackGroupId = groupIdx;
                        bean.renderId = renderIdx;
                        data.addAudio(bean);
                    } else if (MimeTypes.isText(format.sampleMimeType)) {
                        TrackInfoBean bean = new TrackInfoBean();
                        bean.name = (data.getSubtitle().size() + 1) + "：" + trackNameProvider.getTrackName(format);
                        bean.language = "";
                        bean.trackId = fmtIdx;
                        bean.selected = !StringUtils.isEmpty(selectedSubtitleId) && selectedSubtitleId.equals(format.id);
                        bean.trackGroupId = groupIdx;
                        bean.renderId = renderIdx;
                        data.addSubtitle(bean);
                    }
                }
            }
        }
        return data;
    }

    @SuppressLint("UnsafeOptInUsageError")
    @Override
    public void selectTrack(@Nullable TrackInfoBean track) {
        if (trackSelector == null) return;
        MappingTrackSelector.MappedTrackInfo mapped = trackSelector.getCurrentMappedTrackInfo();
        if (mapped == null) return;
        if (track == null) {
            for (int renderIdx = 0; renderIdx < mapped.getRendererCount(); renderIdx++) {
                if (mapped.getRendererType(renderIdx) == C.TRACK_TYPE_TEXT) {
                    trackSelector.setParameters(trackSelector.getParameters().buildUpon()
                            .setRendererDisabled(renderIdx, true));
                    break;
                }
            }
        } else {
            TrackGroupArray groups = mapped.getTrackGroups(track.renderId);
            DefaultTrackSelector.SelectionOverride override =
                    new DefaultTrackSelector.SelectionOverride(track.trackGroupId, track.trackId);
            trackSelector.setParameters(trackSelector.buildUponParameters()
                    .setRendererDisabled(track.renderId, false)
                    .setSelectionOverride(track.renderId, groups, override));
        }
    }

    @Override
    public void onTracksChanged(@NonNull Tracks tracks) {
        if (trackNameProvider == null) {
            trackNameProvider = new ExoTrackNameProvider(appContext.getResources());
        }
    }

    @Override
    public void onCues(@NonNull CueGroup cueGroup) {
        SubtitleCueListener listener = subtitleCueListener;
        if (listener == null) return;
        List<Cue> cues = cueGroup.cues;
        if (cues != null && !cues.isEmpty() && cues.get(0).text != null) {
            listener.onCueText(cues.get(0).text.toString());
        } else {
            listener.onCueText("");
        }
    }

    @Override
    public void onPlaybackStateChanged(int playbackState) {
        EventListener listener = eventListener;
        if (listener == null) return;
        if (isPreparing) {
            if (playbackState == Player.STATE_READY) {
                // READY is the resume boundary. Do not let an early rendered-frame callback consume it.
                listener.onPrepared();
                isPreparing = false;
            }
            return;
        }
        switch (playbackState) {
            case Player.STATE_BUFFERING:
                applyAdaptiveSpeed(speedPolicy.onRebuffer(SystemClock.elapsedRealtime()));
                listener.onBufferingChanged(true, getBufferedPercentage());
                break;
            case Player.STATE_READY:
                listener.onBufferingChanged(false, getBufferedPercentage());
                break;
            case Player.STATE_ENDED:
                listener.onCompleted();
                break;
            case Player.STATE_IDLE:
            default:
                break;
        }
    }

    @Override
    public void onRenderedFirstFrame() {
        EventListener listener = eventListener;
        if (listener != null) {
            listener.onFirstFrameRendered();
        }
    }

    @Override
    public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
        EventListener listener = eventListener;
        if (listener != null) {
            listener.onVideoSizeChanged(videoSize.width, videoSize.height, videoSize.unappliedRotationDegrees);
        }
    }

    @Override
    public void onPlayerError(@NonNull PlaybackException error) {
        Log.e(TAG, "PlaybackException code=" + error.errorCode);
        String proxyServer = settings.network().proxyServer;
        if (proxyServer == null || proxyServer.isEmpty()) {
            if (retriedTimes == 0) {
                retriedTimes = 1;
                setDataSource(sourceUrl, sourceHeaders);
                prepareAsync();
                start();
                return;
            }
            notifyError(error);
            return;
        }
        String[] proxyServers = proxyServer.split("\\s+|,|;|，");
        if (retriedTimes >= proxyServers.length) {
            notifyError(error);
            return;
        }
        String[] parts = proxyServers[retriedTimes].split(":");
        if (parts.length != 2) {
            notifyError(error);
            return;
        }
        try {
            proxyHost = parts[0];
            proxyPort = Integer.parseInt(parts[1]);
            retriedTimes++;
            setDataSource(sourceUrl, sourceHeaders);
            prepareAsync();
            start();
        } catch (Exception e) {
            notifyError(error);
        }
    }

    private void notifyError(PlaybackException error) {
        EventListener listener = eventListener;
        if (listener != null) {
            listener.onError(error.errorCode, PlayerHelper.getRootCauseMessage(error));
        }
    }

    private void applyAdaptiveSpeed(PlaybackSpeedPolicy.Decision decision) {
        if (decision == null || !decision.changed) return;
        speedParams = new PlaybackParameters(decision.newSpeed);
        if (player != null) {
            player.setPlaybackParameters(speedParams);
        }
        AdaptiveSpeedListener listener = adaptiveSpeedListener;
        if (listener != null) {
            listener.onAdaptiveSpeedChanged(decision.newSpeed, decision.downshifted, decision.reason);
        }
    }
}
