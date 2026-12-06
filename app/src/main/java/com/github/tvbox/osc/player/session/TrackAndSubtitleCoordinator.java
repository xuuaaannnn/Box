package com.github.tvbox.osc.player.session;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.media3.common.Player;
import androidx.media3.common.text.Cue;
import androidx.recyclerview.widget.DiffUtil;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.SubtitleBean;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.CacheManager;
import com.github.tvbox.osc.player.EXOmPlayer;
import com.github.tvbox.osc.player.IjkmPlayer;
import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.player.TrackInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.player.danmu.Parser;
import com.github.tvbox.osc.subtitle.model.Subtitle;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.dialog.DanmuSettingDialog;
import com.github.tvbox.osc.ui.dialog.SearchSubtitleDialog;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.dialog.SubtitleDialog;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.HawkUtils;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.PlaybackTrace;
import com.github.tvbox.osc.util.StringUtils;
import com.github.tvbox.osc.util.SubtitleHelper;
import com.obsez.android.lib.filechooser.ChooserDialog;

import org.jetbrains.annotations.NotNull;
import org.json.JSONObject;

import java.io.File;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;

import master.flame.danmaku.danmaku.model.BaseDanmaku;
import master.flame.danmaku.danmaku.model.IDisplayer;
import master.flame.danmaku.danmaku.model.android.DanmakuContext;
import master.flame.danmaku.ui.widget.DanmakuView;
import tv.danmaku.ijk.media.player.IMediaPlayer;
import tv.danmaku.ijk.media.player.IjkTimedText;
import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.AndroidMediaPlayer;

/**
 * Unified subtitle, audio-track, and danmaku coordinator shared by PlayActivity and PlayFragment.
 * Owns DanmakuView/DanmakuContext lifecycle, single-thread danmaku parser execution,
 * internal/external subtitle binding, subtitle/audio track dialogs, and safe track-switch resume.
 */
public final class TrackAndSubtitleCoordinator {
    public interface Host {
        Context context();
        Activity activity();
        MyVideoView videoView();
        VodController controller();
        VodInfo vodInfo();
        String activeSessionId();
        boolean isHostAlive();
        boolean isInPictureInPictureMode();
    }

    private final String ownerTag;
    private final Host host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private DanmakuView danmuView;
    private DanmakuContext danmakuContext;
    private String danmuText;
    private ExecutorService danmuExecutor;

    public TrackAndSubtitleCoordinator(String ownerTag, Host host) {
        this.ownerTag = ownerTag;
        this.host = host;
    }

    public void attachDanmuView(DanmakuView view) {
        this.danmuView = view;
        this.danmakuContext = DanmakuContext.create();
        MyVideoView videoView = host.videoView();
        if (videoView != null && view != null) {
            videoView.setDanmuView(view);
        }
    }

    public void showDanmuSetting() {
        Activity activity = host.activity();
        if (activity == null || danmuView == null) return;
        DanmuSettingDialog dialog = new DanmuSettingDialog(activity, danmuView);
        dialog.show();
    }

    public void applyDanmuSettings(boolean reload) {
        if (danmakuContext == null) return;
        float speed = HawkUtils.getDanmuSpeed();
        float alpha = HawkUtils.getDanmuAlpha();
        float sizeScale = HawkUtils.getDanmuSizeScale();
        int maxLine = HawkUtils.getDanmuMaxLine();
        HashMap<Integer, Integer> maxLines = new HashMap<>();
        maxLines.put(BaseDanmaku.TYPE_FIX_TOP, maxLine);
        maxLines.put(BaseDanmaku.TYPE_SCROLL_RL, maxLine);
        maxLines.put(BaseDanmaku.TYPE_SCROLL_LR, maxLine);
        maxLines.put(BaseDanmaku.TYPE_FIX_BOTTOM, maxLine);
        danmakuContext.setMaximumLines(maxLines)
                .setScrollSpeedFactor(speed)
                .setDanmakuTransparency(alpha)
                .setScaleTextSize(sizeScale);
        danmakuContext.setDanmakuStyle(IDisplayer.DANMAKU_STYLE_STROKEN, 3).setDanmakuMargin(8);
        if (reload && danmuView != null) {
            if (danmuExecutor != null) {
                danmuExecutor.shutdownNow();
                danmuExecutor = null;
            }
            final String textSnapshot = danmuText;
            danmuExecutor = AppExecutors.newSingle(ownerTag + "-danmu");
            danmuExecutor.execute(() -> {
                if (danmuView == null) return;
                danmuView.release();
                danmuView.prepare(new Parser(textSnapshot), danmakuContext);
                App.post(() -> {
                    MyVideoView videoView = host.videoView();
                    if (danmuView != null && videoView != null && videoView.isPlaying()) {
                        danmuView.seekTo(videoView.getCurrentPosition());
                    }
                });
            });
        }
    }

    public void bindDanmuForEpisode(String danmu) {
        danmuText = danmu;
        boolean enabled = !TextUtils.isEmpty(danmuText) && HawkUtils.getDanmuOpen();
        if (danmuView != null) {
            danmuView.release();
            danmuView.setVisibility(enabled ? View.VISIBLE : View.GONE);
        }
        VodController controller = host.controller();
        if (controller != null) {
            controller.setHasDanmu(enabled);
        }
    }

    public void prepareDanmuAfterFirstFrame() {
        if (TextUtils.isEmpty(danmuText)
                || !HawkUtils.getDanmuOpen()
                || host.isInPictureInPictureMode()) {
            return;
        }
        PlaybackTrace.event(host.activeSessionId(), "DANMU_PREPARE", "phase=after-first-frame");
        applyDanmuSettings(true);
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
        if (path != null && path.length() > 0) {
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

    /**
     * Extracts external subtitle URL from play result JSON (supporting both legacy `subt` and `subs[]`).
     */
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
                            case "text/x-ssa":
                                ext = ".ass";
                                break;
                            case "text/vtt":
                                ext = ".vtt";
                                break;
                            case "application/x-subrip":
                                ext = ".srt";
                                break;
                            case "text/lrc":
                                ext = ".lrc";
                                break;
                            default:
                                break;
                        }
                        String filename = name + (name.toLowerCase().endsWith(ext) ? "" : ext);
                        url += "#" + URLEncoder.encode(filename);
                    }
                    playSubtitle = url;
                }
            } catch (Throwable ignored) {
                // Optional subtitle metadata is best-effort; preserve fallback empty string.
            }
        }
        return playSubtitle;
    }

    public void bindSubtitlesOnPrepared(String playSubtitle, String subtitleCacheKey) {
        MyVideoView videoView = host.videoView();
        VodController controller = host.controller();
        if (videoView == null || controller == null || controller.mSubtitleView == null) return;
        AbstractPlayer mediaPlayer = videoView.getMediaPlayer();
        TrackInfo trackInfo = null;

        if (mediaPlayer instanceof IjkmPlayer) {
            IjkmPlayer ijkPlayer = (IjkmPlayer) mediaPlayer;
            trackInfo = ijkPlayer.getTrackInfo();
            if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                controller.mSubtitleView.hasInternal = true;
            }
            ijkPlayer.setOnTimedTextListener(new IMediaPlayer.OnTimedTextListener() {
                @Override
                public void onTimedText(IMediaPlayer mp, IjkTimedText text) {
                    if (controller.mSubtitleView.isInternal && text != null) {
                        Subtitle subtitle = new Subtitle();
                        subtitle.content = text.getText();
                        controller.mSubtitleView.onSubtitleChanged(subtitle);
                    }
                }
            });
        }

        if (mediaPlayer instanceof EXOmPlayer) {
            EXOmPlayer exoPlayer = (EXOmPlayer) mediaPlayer;
            trackInfo = exoPlayer.getTrackInfo();
            if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                controller.mSubtitleView.hasInternal = true;
            }
            exoPlayer.setOnTimedTextListener(new Player.Listener() {
                @Override
                public void onCues(@NonNull List<Cue> cues) {
                    if (cues.size() > 0) {
                        CharSequence ss = cues.get(0).text;
                        if (ss != null && controller.mSubtitleView.isInternal) {
                            Subtitle subtitle = new Subtitle();
                            subtitle.content = ss.toString();
                            controller.mSubtitleView.onSubtitleChanged(subtitle);
                        }
                    } else {
                        Subtitle subtitle = new Subtitle();
                        subtitle.content = "";
                        controller.mSubtitleView.onSubtitleChanged(subtitle);
                    }
                }
            });
        }

        controller.mSubtitleView.bindToMediaPlayer(mediaPlayer);
        controller.mSubtitleView.setPlaybackGeneration(host.activeSessionId());
        controller.mSubtitleView.setPlaySubtitleCacheKey(subtitleCacheKey);

        Object cachedObj = subtitleCacheKey == null ? null : CacheManager.getCache(MD5.string2MD5(subtitleCacheKey));
        String subtitlePathCache = cachedObj instanceof String ? (String) cachedObj : null;
        if (subtitlePathCache != null && !subtitlePathCache.isEmpty()) {
            controller.mSubtitleView.setSubtitlePath(subtitlePathCache);
            return;
        }
        if (playSubtitle != null && playSubtitle.length() > 0) {
            controller.mSubtitleView.setSubtitlePath(playSubtitle);
            return;
        }
        if (controller.mSubtitleView.hasInternal) {
            controller.mSubtitleView.isInternal = true;
            if (mediaPlayer instanceof IjkmPlayer && trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                List<TrackInfoBean> subtitleTrackList = trackInfo.getSubtitle();
                int selectedIndex = trackInfo.getSubtitleSelected(true);
                boolean hasCh = false;
                for (TrackInfoBean subtitleTrackInfoBean : subtitleTrackList) {
                    String lowerLang = subtitleTrackInfoBean.language == null
                            ? "" : subtitleTrackInfoBean.language.toLowerCase();
                    if (lowerLang.contains("zh") || lowerLang.contains("ch")) {
                        hasCh = true;
                        if (selectedIndex != subtitleTrackInfoBean.trackId) {
                            ((IjkmPlayer) mediaPlayer).setTrack(subtitleTrackInfoBean.trackId);
                            break;
                        }
                    }
                }
                if (!hasCh) {
                    ((IjkmPlayer) mediaPlayer).setTrack(subtitleTrackList.get(0).trackId);
                }
            }
        }
    }

    public void openSubtitleDialog() {
        Activity activity = host.activity();
        VodController controller = host.controller();
        if (activity == null || controller == null || controller.mSubtitleView == null) return;

        SubtitleDialog subtitleDialog = new SubtitleDialog(activity);
        subtitleDialog.setSubtitleViewListener(new SubtitleDialog.SubtitleViewListener() {
            @Override
            public void setTextSize(int size) {
                controller.mSubtitleView.setTextSize(size);
            }

            @Override
            public void setSubtitleDelay(int milliseconds) {
                controller.mSubtitleView.setSubtitleDelay(milliseconds);
            }

            @Override
            public void selectInternalSubtitle() {
                openInternalSubtitlePicker();
            }

            @Override
            public void setTextStyle(int style) {
                setSubtitleViewTextStyle(style);
            }
        });
        subtitleDialog.setSearchSubtitleListener(new SubtitleDialog.SearchSubtitleListener() {
            @Override
            public void openSearchSubtitleDialog() {
                Activity hostActivity = host.activity();
                if (hostActivity == null) return;
                SearchSubtitleDialog searchSubtitleDialog = new SearchSubtitleDialog(hostActivity);
                searchSubtitleDialog.setSubtitleLoader(new SearchSubtitleDialog.SubtitleLoader() {
                    @Override
                    public void loadSubtitle(SubtitleBean subtitle) {
                        if (!host.isHostAlive()) return;
                        Activity currentActivity = host.activity();
                        if (currentActivity == null) return;
                        currentActivity.runOnUiThread(() -> {
                            if (!host.isHostAlive()) return;
                            String zimuUrl = subtitle.getUrl();
                            LOG.i("Remote SubtitleBean Url: " + zimuUrl);
                            setSubtitle(zimuUrl);
                            searchSubtitleDialog.dismiss();
                        });
                    }
                });
                VodInfo vod = host.vodInfo();
                if (vod != null) {
                    if (vod.playFlag != null && (vod.playFlag.contains("Ali") || vod.playFlag.contains("parse"))) {
                        searchSubtitleDialog.setSearchWord(vod.playNote);
                    } else {
                        searchSubtitleDialog.setSearchWord(vod.name);
                    }
                }
                searchSubtitleDialog.show();
            }
        });
        subtitleDialog.setLocalFileChooserListener(new SubtitleDialog.LocalFileChooserListener() {
            @Override
            public void openLocalFileChooserDialog() {
                Activity hostActivity = host.activity();
                if (hostActivity == null) return;
                new ChooserDialog(hostActivity)
                        .withFilter(false, false, "srt", "ass", "scc", "stl", "ttml")
                        .withStartFile("/storage/emulated/0/Download")
                        .withChosenListener(new ChooserDialog.Result() {
                            @Override
                            public void onChoosePath(String path, File pathFile) {
                                LOG.i("Local SubtitleBean Path: " + path);
                                setSubtitle(path);
                            }
                        })
                        .build()
                        .show();
            }
        });
        subtitleDialog.show();
    }

    public void openInternalSubtitlePicker() {
        Activity activity = host.activity();
        Context ctx = host.context();
        MyVideoView videoView = host.videoView();
        VodController controller = host.controller();
        if (activity == null || ctx == null || videoView == null || controller == null) return;

        AbstractPlayer mediaPlayer = videoView.getMediaPlayer();
        TrackInfo trackInfo = null;
        if (mediaPlayer instanceof EXOmPlayer) {
            trackInfo = ((EXOmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof IjkmPlayer) {
            trackInfo = ((IjkmPlayer) mediaPlayer).getTrackInfo();
        }
        if (trackInfo == null) {
            Toast.makeText(ctx, ctx.getString(R.string.vod_sub_na), Toast.LENGTH_SHORT).show();
            return;
        }
        List<TrackInfoBean> bean = trackInfo.getSubtitle();
        if (bean.size() < 1) {
            Toast.makeText(ctx, ctx.getString(R.string.vod_sub_na), Toast.LENGTH_SHORT).show();
            return;
        }

        SelectDialog<TrackInfoBean> dialog = new SelectDialog<>(activity);
        dialog.setTip(ctx.getString(R.string.vod_sub_sel));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<TrackInfoBean>() {
            @Override
            public void click(TrackInfoBean value, int pos) {
                controller.mSubtitleView.setVisibility(View.VISIBLE);
                try {
                    for (TrackInfoBean subtitle : bean) {
                        subtitle.selected = subtitle.trackId == value.trackId;
                    }
                    mediaPlayer.pause();
                    final long progress = mediaPlayer.getCurrentPosition();

                    if (mediaPlayer instanceof IjkmPlayer) {
                        controller.mSubtitleView.destroy();
                        controller.mSubtitleView.clearSubtitleCache();
                        controller.mSubtitleView.isInternal = true;
                        ((IjkmPlayer) mediaPlayer).setTrack(value.trackId);
                        scheduleTrackResume(mediaPlayer, progress);
                    } else if (mediaPlayer instanceof EXOmPlayer) {
                        controller.mSubtitleView.destroy();
                        controller.mSubtitleView.clearSubtitleCache();
                        controller.mSubtitleView.isInternal = true;
                        ((EXOmPlayer) mediaPlayer).selectExoTrack(value);
                        scheduleTrackResume(mediaPlayer, progress);
                    }
                    dialog.dismiss();
                } catch (Exception e) {
                    LOG.e("切换内置字幕出错");
                }
            }

            @Override
            public String getDisplay(TrackInfoBean val) {
                return val.name + (StringUtils.isEmpty(val.language) ? "" : " " + val.language);
            }
        }, TRACK_DIFF_CALLBACK, bean, trackInfo.getSubtitleSelected(false));
        dialog.show();
    }

    public void openAudioTrackPicker() {
        Activity activity = host.activity();
        Context ctx = host.context();
        MyVideoView videoView = host.videoView();
        if (activity == null || ctx == null || videoView == null) return;

        AbstractPlayer mediaPlayer = videoView.getMediaPlayer();
        TrackInfo trackInfo = null;
        if (mediaPlayer instanceof IjkmPlayer) {
            trackInfo = ((IjkmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof EXOmPlayer) {
            trackInfo = ((EXOmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof AndroidMediaPlayer) {
            trackInfo = ((AndroidMediaPlayer) mediaPlayer).getTrackInfo();
        }
        if (trackInfo == null) {
            Toast.makeText(ctx, ctx.getString(R.string.vod_no_audio), Toast.LENGTH_SHORT).show();
            return;
        }
        List<TrackInfoBean> bean = trackInfo.getAudio();
        if (bean.size() < 1) {
            Toast.makeText(ctx, ctx.getString(R.string.vod_no_audio), Toast.LENGTH_SHORT).show();
            return;
        }

        SelectDialog<TrackInfoBean> dialog = new SelectDialog<>(activity);
        dialog.setTip(ctx.getString(R.string.vod_audio));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<TrackInfoBean>() {
            @Override
            public void click(TrackInfoBean value, int pos) {
                try {
                    for (TrackInfoBean audio : bean) {
                        audio.selected = audio.trackId == value.trackId;
                    }
                    mediaPlayer.pause();
                    final long progress = mediaPlayer.getCurrentPosition();
                    if (mediaPlayer instanceof IjkmPlayer) {
                        ((IjkmPlayer) mediaPlayer).setTrack(value.trackId);
                    } else if (mediaPlayer instanceof EXOmPlayer) {
                        ((EXOmPlayer) mediaPlayer).selectExoTrack(value);
                    } else if (mediaPlayer instanceof AndroidMediaPlayer) {
                        ((AndroidMediaPlayer) mediaPlayer).setTrack(value.trackId);
                    }
                    scheduleTrackResume(mediaPlayer, progress);
                    dialog.dismiss();
                } catch (Exception e) {
                    LOG.e("切换音轨出错");
                }
            }

            @Override
            public String getDisplay(TrackInfoBean val) {
                String name = val.name.replace("AUDIO,", "");
                name = name.replace("N/A,", "");
                name = name.replace(" ", "");
                return name + (StringUtils.isEmpty(val.language) ? "" : " " + val.language);
            }
        }, TRACK_DIFF_CALLBACK, bean, trackInfo.getAudioSelected(false));
        dialog.show();
    }

    public void shutdown() {
        mainHandler.removeCallbacksAndMessages(null);
        if (danmuExecutor != null) {
            danmuExecutor.shutdownNow();
            danmuExecutor = null;
        }
        danmuView = null;
        danmakuContext = null;
    }

    private void scheduleTrackResume(final AbstractPlayer mediaPlayer, final long progress) {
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
                // Player may have been released while track switch was settling.
            }
        }, 800);
    }

    private static final DiffUtil.ItemCallback<TrackInfoBean> TRACK_DIFF_CALLBACK =
            new DiffUtil.ItemCallback<TrackInfoBean>() {
                @Override
                public boolean areItemsTheSame(@NonNull @NotNull TrackInfoBean oldItem,
                                               @NonNull @NotNull TrackInfoBean newItem) {
                    return oldItem.trackId == newItem.trackId;
                }

                @Override
                public boolean areContentsTheSame(@NonNull @NotNull TrackInfoBean oldItem,
                                                  @NonNull @NotNull TrackInfoBean newItem) {
                    return oldItem.trackId == newItem.trackId;
                }
            };
}
