package com.github.tvbox.osc.player.session;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.Toast;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.player.TrackInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.player.core.MediaPlayerAdapter;
import com.github.tvbox.osc.subtitle.model.Subtitle;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.SubtitleHelper;

import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.List;

/**
 * Engine-agnostic coordinator for audio tracks, internal/external subtitles, and subtitle sizing.
 * Zero direct dependency on Media3 internals, Doikki, or concrete {@code ui.dialog.*} classes.
 */
public final class TrackAndSubtitleCoordinator {
    public interface Host {
        Context context();
        Activity activity();
        MyVideoView videoView();
        VodController controller();
        VodInfo vodInfo();
        PlaybackUiPort uiPort();
        String activeSessionId();
        boolean isHostAlive();
        boolean isInPictureInPictureMode();
    }

    private final Host host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public TrackAndSubtitleCoordinator(String tagPrefix, Host host) {
        this.host = host;
    }

    public void setSubtitleTextSize(int size) {
        VodController controller = host.controller();
        if (controller != null && controller.mSubtitleView != null) {
            controller.mSubtitleView.setTextSize(size);
        }
    }

    public void setSubtitle(String path) {
        VodController controller = host.controller();
        if (controller == null || controller.mSubtitleView == null) return;
        if (path != null && !path.isEmpty()) {
            controller.mSubtitleView.setVisibility(View.GONE);
            controller.mSubtitleView.setSubtitlePath(path);
            controller.mSubtitleView.setVisibility(View.VISIBLE);
        }
    }

    public void setSubtitleViewTextStyle(int style) {
        VodController controller = host.controller();
        if (controller != null && controller.mSubtitleView != null) {
            SubtitleHelper.upTextStyle(controller.mSubtitleView, style);
        }
    }

    /** Extracts external subtitle URL from play result JSON (supporting both `subt` and `subs[]`). */
    public static String extractSubtitleUrl(JSONObject info) {
        if (info == null) return "";
        String playSubtitle = info.optString("subt", "");
        if (playSubtitle.isEmpty() && info.has("subs")) {
            try {
                JSONObject obj = info.getJSONArray("subs").optJSONObject(0);
                if (obj != null) {
                    String url = obj.optString("url", "");
                    if (!TextUtils.isEmpty(url) && !FileUtils.hasExtension(url)) {
                        String format = obj.optString("format", "");
                        String name = obj.optString("name", "字幕");
                        String ext = ".srt";
                        switch (format) {
                            case "text/x-ssa": ext = ".ass"; break;
                            case "text/vtt": ext = ".vtt"; break;
                            case "application/x-subrip": ext = ".srt"; break;
                            case "text/lrc": ext = ".lrc"; break;
                            default: break;
                        }
                        String filename = name + (name.toLowerCase().endsWith(ext) ? "" : ext);
                        url += "#" + URLEncoder.encode(filename);
                    }
                    playSubtitle = url;
                }
            } catch (Throwable ignored) {
                // Optional subtitle metadata is best-effort.
            }
        }
        return playSubtitle;
    }

    public void bindSubtitlesOnPrepared(String playSubtitle, String subtitleCacheKey) {
        MyVideoView videoView = host.videoView();
        VodController controller = host.controller();
        if (videoView == null || controller == null || controller.mSubtitleView == null) return;
        MediaPlayerAdapter mediaPlayer = videoView.getMediaPlayer();

        if (mediaPlayer != null) {
            TrackInfo trackInfo = mediaPlayer.getTrackInfo();
            if (trackInfo != null && !trackInfo.getSubtitle().isEmpty()) {
                controller.mSubtitleView.hasInternal = true;
            }
            mediaPlayer.setSubtitleCueListener(cueText -> {
                if (controller.mSubtitleView == null) return;
                if (!controller.mSubtitleView.isInternal) return;
                Subtitle subtitle = new Subtitle();
                subtitle.content = cueText == null ? "" : cueText;
                controller.mSubtitleView.onSubtitleChanged(subtitle);
            });
        }

        controller.mSubtitleView.bindToMediaPlayer(mediaPlayer);
        controller.mSubtitleView.setPlaybackGeneration(host.activeSessionId());
        controller.mSubtitleView.setPlaySubtitleCacheKey(subtitleCacheKey);

        String subtitlePathCache = subtitleCacheKey == null ? null
                : AppGraph.get().watchHistory().getSubtitlePath(subtitleCacheKey);
        if (subtitlePathCache != null && !subtitlePathCache.isEmpty()) {
            controller.mSubtitleView.setSubtitlePath(subtitlePathCache);
            return;
        }
        if (playSubtitle != null && !playSubtitle.isEmpty()) {
            controller.mSubtitleView.setSubtitlePath(playSubtitle);
            return;
        }
        if (controller.mSubtitleView.hasInternal) {
            controller.mSubtitleView.isInternal = true;
        }
    }

    public void openSubtitleDialog() {
        Activity activity = host.activity();
        VodController controller = host.controller();
        PlaybackUiPort uiPort = host.uiPort();
        if (activity == null || controller == null || controller.mSubtitleView == null || uiPort == null) {
            return;
        }
        String searchWord = "";
        VodInfo vod = host.vodInfo();
        if (vod != null) {
            if (vod.playFlag != null && (vod.playFlag.contains("Ali") || vod.playFlag.contains("parse"))) {
                searchWord = vod.playNote;
            } else {
                searchWord = vod.name;
            }
        }
        uiPort.showSubtitleDialog(activity, searchWord, new PlaybackUiPort.SubtitleActions() {
            @Override public void setTextSize(int size) { controller.mSubtitleView.setTextSize(size); }
            @Override public void setSubtitleDelay(int ms) { controller.mSubtitleView.setSubtitleDelay(ms); }
            @Override public void selectInternalSubtitle() { openInternalSubtitlePicker(); }
            @Override public void setTextStyle(int style) { setSubtitleViewTextStyle(style); }
            @Override public void onSubtitlePathSelected(String urlOrPath) { setSubtitle(urlOrPath); }
        });
    }

    public void openInternalSubtitlePicker() {
        Activity activity = host.activity();
        Context ctx = host.context();
        MyVideoView videoView = host.videoView();
        VodController controller = host.controller();
        PlaybackUiPort uiPort = host.uiPort();
        if (activity == null || ctx == null || videoView == null || controller == null || uiPort == null) {
            return;
        }
        MediaPlayerAdapter mediaPlayer = videoView.getMediaPlayer();
        TrackInfo trackInfo = mediaPlayer == null ? null : mediaPlayer.getTrackInfo();
        if (trackInfo == null || trackInfo.getSubtitle().isEmpty()) {
            Toast.makeText(ctx, ctx.getString(R.string.vod_sub_na), Toast.LENGTH_SHORT).show();
            return;
        }
        final List<TrackInfoBean> tracks = trackInfo.getSubtitle();
        uiPort.showTrackPickerDialog(activity, ctx.getString(R.string.vod_sub_sel), tracks,
                trackInfo.getSubtitleSelected(false), value -> {
                    controller.mSubtitleView.setVisibility(View.VISIBLE);
                    try {
                        for (TrackInfoBean subtitle : tracks) {
                            subtitle.selected = subtitle.trackId == value.trackId;
                        }
                        mediaPlayer.pause();
                        long progress = mediaPlayer.getCurrentPosition();
                        controller.mSubtitleView.destroy();
                        controller.mSubtitleView.clearSubtitleCache();
                        controller.mSubtitleView.isInternal = true;
                        mediaPlayer.selectTrack(value);
                        scheduleTrackResume(mediaPlayer, progress);
                    } catch (Exception e) {
                        LOG.e("切换内置字幕出错");
                    }
                });
    }

    public void openAudioTrackPicker() {
        Activity activity = host.activity();
        Context ctx = host.context();
        MyVideoView videoView = host.videoView();
        PlaybackUiPort uiPort = host.uiPort();
        if (activity == null || ctx == null || videoView == null || uiPort == null) return;
        MediaPlayerAdapter mediaPlayer = videoView.getMediaPlayer();
        TrackInfo trackInfo = mediaPlayer == null ? null : mediaPlayer.getTrackInfo();
        if (trackInfo == null || trackInfo.getAudio().isEmpty()) {
            Toast.makeText(ctx, ctx.getString(R.string.vod_no_audio), Toast.LENGTH_SHORT).show();
            return;
        }
        final List<TrackInfoBean> tracks = trackInfo.getAudio();
        uiPort.showTrackPickerDialog(activity, ctx.getString(R.string.vod_audio), tracks,
                trackInfo.getAudioSelected(false), value -> {
                    try {
                        for (TrackInfoBean audio : tracks) {
                            audio.selected = audio.trackId == value.trackId;
                        }
                        mediaPlayer.pause();
                        long progress = mediaPlayer.getCurrentPosition();
                        mediaPlayer.selectTrack(value);
                        scheduleTrackResume(mediaPlayer, progress);
                    } catch (Exception e) {
                        LOG.e("切换音轨出错");
                    }
                });
    }

    public void shutdown() {
        mainHandler.removeCallbacksAndMessages(null);
    }

    private void scheduleTrackResume(final MediaPlayerAdapter mediaPlayer, final long progress) {
        mainHandler.postDelayed(() -> {
            if (!host.isHostAlive()) return;
            try {
                mediaPlayer.seekTo(progress);
                mediaPlayer.start();
                VodController controller = host.controller();
                if (controller != null) {
                    controller.startProgress();
                }
            } catch (Throwable ignored) {
                // Player may have been released while track switch settled.
            }
        }, 800);
    }
}
