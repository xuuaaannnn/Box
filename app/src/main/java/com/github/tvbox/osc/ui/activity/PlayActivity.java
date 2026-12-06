package com.github.tvbox.osc.ui.activity;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.text.TextUtils;
import android.util.Rational;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.Player;
import androidx.media3.common.text.Cue;
import androidx.recyclerview.widget.DiffUtil;

import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.bean.SubtitleBean;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.CacheManager;
import com.github.tvbox.osc.event.PlaybackFirstFrameEvent;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.player.EXOmPlayer;
import com.github.tvbox.osc.player.IjkmPlayer;
import com.github.tvbox.osc.player.MyVideoView;
import xyz.doikki.videoplayer.player.AndroidMediaPlayer;
import com.github.tvbox.osc.player.TrackInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.player.danmu.Parser;
import com.github.tvbox.osc.player.thirdparty.Kodi;
import com.github.tvbox.osc.player.thirdparty.MXPlayer;
import com.github.tvbox.osc.player.thirdparty.ReexPlayer;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.server.RemoteServer;
import com.github.tvbox.osc.subtitle.model.Subtitle;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.dialog.DanmuSettingDialog;
import com.github.tvbox.osc.ui.dialog.SearchSubtitleDialog;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.dialog.SubtitleDialog;
import com.github.tvbox.osc.util.AdBlocker;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.FeatureFlags;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.HawkUtils;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.M3U8;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.PlaybackAssistant;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.util.SourceHealthManager;
import com.github.tvbox.osc.core.playback.BoundedPreparationQueue;
import com.github.tvbox.osc.core.playback.NextEpisodePreloadCache;
import com.github.tvbox.osc.core.playback.PlaybackContinuityRules;
import com.github.tvbox.osc.core.playback.PlaybackGeneration;
import com.github.tvbox.osc.core.playback.SwitchBudget;
import com.github.tvbox.osc.core.playback.PreparedPlaylist;
import com.github.tvbox.osc.core.player.PlaybackOrigin;
import com.github.tvbox.osc.util.PlaybackResourceGuard;
import com.github.tvbox.osc.util.PlaybackTrace;
import com.github.tvbox.osc.util.PlaybackWatchdog;
import com.github.tvbox.osc.util.parser.SuperParse;
import com.github.tvbox.osc.util.StringUtils;
import com.github.tvbox.osc.util.SubtitleHelper;
import com.github.tvbox.osc.util.VideoParseRuler;
import com.github.tvbox.osc.util.XWalkUtils;
import com.github.tvbox.osc.util.thunder.Jianpian;
import com.github.tvbox.osc.util.thunder.Thunder;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.HttpHeaders;
import com.lzy.okgo.model.Response;
import com.obsez.android.lib.filechooser.ChooserDialog;
import com.orhanobut.hawk.Hawk;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.jetbrains.annotations.NotNull;
import org.json.JSONException;
import org.json.JSONObject;
import org.xwalk.core.XWalkJavascriptResult;
import org.xwalk.core.XWalkResourceClient;
import org.xwalk.core.XWalkSettings;
import org.xwalk.core.XWalkUIClient;
import org.xwalk.core.XWalkView;
import org.xwalk.core.XWalkWebResourceRequest;
import org.xwalk.core.XWalkWebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

import master.flame.danmaku.danmaku.model.BaseDanmaku;
import master.flame.danmaku.danmaku.model.IDisplayer;
import master.flame.danmaku.danmaku.model.android.DanmakuContext;
import master.flame.danmaku.ui.widget.DanmakuView;
import me.jessyan.autosize.AutoSize;
import tv.danmaku.ijk.media.player.IMediaPlayer;
import tv.danmaku.ijk.media.player.IjkTimedText;
import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.ProgressManager;

public class PlayActivity extends BaseActivity {
    private MyVideoView mVideoView;
    private TextView mPlayLoadTip;
    private ImageView mPlayLoadErr;
    private ProgressBar mPlayLoading;
    private VodController mController;
    private SourceViewModel sourceViewModel;
    private Handler mHandler;

    private String videoURL;
    private long videoDuration = -1;
    private List<String> videoSegmentationURL = new ArrayList<>();

    private BroadcastReceiver pipActionReceiver;
    public static final String BROADCAST_ACTION = "VOD_CONTROL";
    public static final int BROADCAST_ACTION_PREV = 0;
    public static final int BROADCAST_ACTION_PLAYPAUSE = 1;
    public static final int BROADCAST_ACTION_NEXT = 2;

    ExecutorService executorService;
    private BoundedPreparationQueue m3u8PreparationQueue;
    private DanmakuView mDanmuView;
    private DanmakuContext mDanmakuContext;
    private String danmuText;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_play;
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_SUBTITLE_SIZE_CHANGE) {
            mController.mSubtitleView.setTextSize((int) event.obj);
        }
        if (event.type == RefreshEvent.TYPE_SET_DANMU_SETTINGS) {
            setDanmuViewSettings((Boolean) event.obj);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onPlaybackFirstFrame(PlaybackFirstFrameEvent event) {
        if (event == null || !TextUtils.equals(event.sessionId, playSessionId)) return;
        prepareDanmuAfterFirstFrame();
    }

    @Override
    protected void init() {
        EventBus.getDefault().register(this);
        initView();
        initViewModel();
        initData();
        initDanmuView();
    }
    private void initDanmuView() {
        mDanmuView  = findViewById(R.id.danmaku);
        mDanmakuContext = DanmakuContext.create();
        mVideoView.setDanmuView(mDanmuView);
    }

    private void setDanmuViewSettings(boolean reload) {
        float speed = HawkUtils.getDanmuSpeed();
        float alpha = HawkUtils.getDanmuAlpha();
        float sizeScale = HawkUtils.getDanmuSizeScale();
        int maxLine = HawkUtils.getDanmuMaxLine();
        HashMap<Integer, Integer> maxLines = new HashMap<>();
        maxLines.put(BaseDanmaku.TYPE_FIX_TOP, maxLine);
        maxLines.put(BaseDanmaku.TYPE_SCROLL_RL, maxLine);
        maxLines.put(BaseDanmaku.TYPE_SCROLL_LR, maxLine);
        maxLines.put(BaseDanmaku.TYPE_FIX_BOTTOM, maxLine);
        mDanmakuContext.setMaximumLines(maxLines).setScrollSpeedFactor(speed).setDanmakuTransparency(alpha).setScaleTextSize(sizeScale);
        mDanmakuContext.setDanmakuStyle(IDisplayer.DANMAKU_STYLE_STROKEN, 3).setDanmakuMargin(8);
        if (reload){
            if (executorService != null){
                executorService.shutdownNow();
                executorService = null;
            }
            executorService = AppExecutors.newSingle("play-activity-danmu");
            executorService.execute(() -> {
                mDanmuView.release();
                mDanmuView.prepare(new Parser(danmuText), mDanmakuContext);
                App.post(()->{
                    if(mVideoView!=null && mVideoView.isPlaying()){
                        mDanmuView.seekTo(mVideoView.getCurrentPosition());
                    }
                });
            });
        }
    }
    private void initView() {

        // takagen99 : Hide only when video playing
        hideSystemUI(false);

        mHandler = new Handler(new Handler.Callback() {
            @Override
            public boolean handleMessage(@NonNull Message msg) {
                if (msg.what == 100) {
                    stopParse();
                    errorWithRetry("嗅探错误", false);
                } else if (msg.what == 200) {
                    if (mHandler.hasMessages(100)) {
                        setTip("加载完成，嗅探视频中", true, false);
                    }
                } else if (msg.what == 300) {
                    setTip((String)msg.obj, false, true);
                }
                return false;
            }
        });
        mVideoView = findViewById(R.id.mVideoView);
        playbackWatchdog = new PlaybackWatchdog(mHandler, new PlaybackWatchdog.PlayerProvider() {
            @Override
            public MyVideoView get() {
                return mVideoView;
            }
        }, new PlaybackWatchdog.Callback() {
            @Override
            public void recover(String reason, long position, int playState, long tcpSpeed) {
                recoverPlayback(reason, position, playState, tcpSpeed);
            }

            @Override
            public void giveUp(String reason, long position, int playState, long tcpSpeed) {
                PlaybackTrace.event(playSessionId, "RECOVER_GIVEUP", "reason=" + reason + " state=" + playState + " position=" + position + " speed=" + tcpSpeed);
                errorWithRetry("播放持续卡顿，请重试或切换线路", false);
            }
        });
        mVideoView.setRenderedFirstFrameListener(() -> {
            if (playbackWatchdog != null) playbackWatchdog.onRenderedFirstFrame();
            if (sourceKey != null) {
                int[] size = mVideoView.getVideoSize();
                int height = (size != null && size.length >= 2) ? size[1] : 0;
                double startupSec = playStartedAtMs > 0L
                        ? Math.max(0.05d, (android.os.SystemClock.elapsedRealtime() - playStartedAtMs) / 1000.0d)
                        : 0.0d;
                SourceHealthManager.recordSuccess(sourceKey, mVodInfo == null ? null : mVodInfo.id, startupSec, height);
            }
        });
        mVideoView.setAudioPlaybackStartedListener(() -> {
            if (playbackWatchdog != null) playbackWatchdog.onAudioPlaybackStarted();
        });
        mPlayLoadTip = findViewById(R.id.play_load_tip);
        mPlayLoading = findViewById(R.id.play_loading);
        mPlayLoadErr = findViewById(R.id.play_load_error);
        mController = new VodController(this);
        mController.setCanChangePosition(true);
        mController.setEnableInNormal(true);
        mController.setGestureEnabled(true);
        ProgressManager progressManager = new ProgressManager() {
            @Override
            public void saveProgress(String url, long progress) {
                if (videoDuration == 0) return;
                CacheManager.save(MD5.string2MD5(url), progress);
            }

            @Override
            public long getSavedProgress(String url) {
                int st = 0;
                try {
                    st = mVodPlayerCfg.getInt("st");
                } catch (JSONException e) {
                    e.printStackTrace();
                }
                long skip = st * 1000L;
                if (CacheManager.getCache(MD5.string2MD5(url)) == null) {
                    return skip;
                }
                long rec = (long) CacheManager.getCache(MD5.string2MD5(url));
                if (rec < skip)
                    return skip;
                return rec;
            }
        };
        mVideoView.setProgressManager(progressManager);
        mController.setListener(new VodController.VodControlListener() {

            @Override
            public void showDanmuSetting() {
                DanmuSettingDialog dialog = new DanmuSettingDialog(PlayActivity.this, mDanmuView);
                dialog.show();
            }

            @Override
            public void selectEpisode() {
                PlaybackAssistant.showEpisodeDialog(PlayActivity.this, mVodInfo, absoluteIndex -> {
                    preloadCache.invalidate();
                    switchBudget.resetForEpisode();
                    PlaybackAssistant.applyEpisodeIndex(mVodInfo, absoluteIndex);
                    play(false);
                });
            }

            @Override
            public void selectPlayLine() {
                PlaybackAssistant.showPlayLineDialog(PlayActivity.this, mVodInfo, (newPlayFlag, matchedIndex) -> {
                    preloadCache.invalidate();
                    switchBudget.resetForEpisode();
                    mVodInfo.playFlag = newPlayFlag;
                    PlaybackAssistant.applyEpisodeIndex(mVodInfo, matchedIndex);
                    play(false);
                });
            }

            @Override
            public void onPlaybackProgressTick(int positionMs, int durationMs) {
                handlePlaybackProgressTick(positionMs, durationMs);
            }

            @Override
            public void playNext(boolean rmProgress) {
                if (videoSegmentationURL.size() > 0) {
                    for (int i = 0; i < videoSegmentationURL.size() - 1; i++) {
                        if (videoSegmentationURL.get(i).equals(videoURL)) {
                            mVideoView.setPlayFromZeroPositionOnce(true);
                            startPlayUrl(videoSegmentationURL.get(i + 1), new HashMap<>());//todo header
                            return;
                        }
                    }
                }
                String preProgressKey = progressKey;
                PlayActivity.this.playNext(rmProgress);
                if (rmProgress && preProgressKey != null)
                    CacheManager.delete(MD5.string2MD5(preProgressKey), 0);
            }

            @Override
            public void playPre() {
                if (videoSegmentationURL.size() > 0) {
                    for (int i = 1; i < videoSegmentationURL.size(); i++) {
                        if (videoSegmentationURL.get(i).equals(videoURL)) {
                            mVideoView.setPlayFromZeroPositionOnce(true);
                            startPlayUrl(videoSegmentationURL.get(i - 1), new HashMap<>());//todo header
                            return;
                        }
                    }
                }
                PlayActivity.this.playPrevious();
            }

            @Override
            public void changeParse(ParseBean pb) {
                autoRetryCount = 0;
                doParse(pb);
            }

            @Override
            public void updatePlayerCfg() {
                mVodInfo.playerCfg = mVodPlayerCfg.toString();
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, mVodPlayerCfg));
            }

            @Override
            public void replay(boolean replay) {
                autoRetryCount = 0;
                play(replay);
            }

            @Override
            public void errReplay() {
                errorWithRetry("视频播放出错", false);
            }

            @Override
            public void selectSubtitle() {
                try {
                    selectMySubtitle();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }

            @Override
            public void selectAudioTrack() {
                selectMyAudioTrack();
            }

            @Override
            public void openVideo() {
                openMyVideo();
            }

            @Override
            public void prepared() {
                PlaybackTrace.event(playSessionId, "PLAYER_PREPARED", "origin=" + playbackOrigin);
                initSubtitleView();
            }

            @Override
            public void playStateChanged(int playState) {
                PlaybackTrace.event(playSessionId, "PLAYER_STATE", "origin=" + playbackOrigin + " state=" + playState);
                if (playbackWatchdog != null) playbackWatchdog.onPlayStateChanged(playState);
            }

        });
        mVideoView.setVideoController(mController);
        mVideoView.setmHandler(mHandler);
    }

    //设置字幕
    void setSubtitle(String path) {
        if (path != null && path.length() > 0) {
            // 设置字幕
            mController.mSubtitleView.setVisibility(View.GONE);
            mController.mSubtitleView.setSubtitlePath(path);
            mController.mSubtitleView.setVisibility(View.VISIBLE);
        }
    }

    void selectMySubtitle() throws Exception {
        SubtitleDialog subtitleDialog = new SubtitleDialog(PlayActivity.this);

        subtitleDialog.setSubtitleViewListener(new SubtitleDialog.SubtitleViewListener() {
            @Override
            public void setTextSize(int size) {
                mController.mSubtitleView.setTextSize(size);
            }

            @Override
            public void setSubtitleDelay(int milliseconds) {
                mController.mSubtitleView.setSubtitleDelay(milliseconds);
            }

            @Override
            public void selectInternalSubtitle() {
                selectMyInternalSubtitle();
            }

            @Override
            public void setTextStyle(int style) {
                setSubtitleViewTextStyle(style);
            }
        });
        subtitleDialog.setSearchSubtitleListener(new SubtitleDialog.SearchSubtitleListener() {
            @Override
            public void openSearchSubtitleDialog() {
                SearchSubtitleDialog searchSubtitleDialog = new SearchSubtitleDialog(PlayActivity.this);
                searchSubtitleDialog.setSubtitleLoader(new SearchSubtitleDialog.SubtitleLoader() {
                    @Override
                    public void loadSubtitle(SubtitleBean subtitle) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                String zimuUrl = subtitle.getUrl();
                                LOG.i("Remote SubtitleBean Url: " + zimuUrl);
                                setSubtitle(zimuUrl); //设置字幕
                                if (searchSubtitleDialog != null) {
                                    searchSubtitleDialog.dismiss();
                                }
                            }
                        });
                    }
                });
              /*  EventBus.getDefault().register(searchSubtitleDialog);
                searchSubtitleDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                	@Override
                    public void onDismiss(DialogInterface dialog) {
                        EventBus.getDefault().unregister(dialog);
                    }
                });*/
                if (mVodInfo.playFlag.contains("Ali") || mVodInfo.playFlag.contains("parse")) {
                    searchSubtitleDialog.setSearchWord(mVodInfo.playNote);
                } else {
                    searchSubtitleDialog.setSearchWord(mVodInfo.name);
                }
                searchSubtitleDialog.show();
            }
        });
        subtitleDialog.setLocalFileChooserListener(new SubtitleDialog.LocalFileChooserListener() {
            @Override
            public void openLocalFileChooserDialog() {
                new ChooserDialog(PlayActivity.this)
                        .withFilter(false, false, "srt", "ass", "scc", "stl", "ttml")
                        .withStartFile("/storage/emulated/0/Download")
                        .withChosenListener(new ChooserDialog.Result() {
                            @Override
                            public void onChoosePath(String path, File pathFile) {
                                LOG.i("Local SubtitleBean Path: " + path);
                                setSubtitle(path);//设置字幕
                            }
                        })
                        .build()
                        .show();
            }
        });
        subtitleDialog.show();
    }

    void setSubtitleViewTextStyle(int style) {
        SubtitleHelper.upTextStyle(mController.mSubtitleView,style);
    }

    void selectMyInternalSubtitle() {
        AbstractPlayer mediaPlayer = mVideoView.getMediaPlayer();
        TrackInfo trackInfo = null;

        if (mediaPlayer instanceof EXOmPlayer) {
            trackInfo = ((EXOmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof IjkmPlayer) {
            trackInfo = ((IjkmPlayer) mediaPlayer).getTrackInfo();
        }

        if (trackInfo == null) {
            Toast.makeText(mContext, "没有内置字幕", Toast.LENGTH_SHORT).show();
            return;
        }

        List<TrackInfoBean> bean = trackInfo.getSubtitle();
        if (bean.size() < 1) {
            Toast.makeText(mContext, getString(R.string.vod_sub_na), Toast.LENGTH_SHORT).show();
            return;
        }
        SelectDialog<TrackInfoBean> dialog = new SelectDialog<>(PlayActivity.this);
        dialog.setTip(getString(R.string.vod_sub_sel));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<TrackInfoBean>() {
            @Override
            public void click(TrackInfoBean value, int pos) {
                mController.mSubtitleView.setVisibility(View.VISIBLE);
                try {
                    for (TrackInfoBean subtitle : bean) {
                        subtitle.selected = subtitle.trackId == value.trackId;
                    }
                    mediaPlayer.pause();
                    long progress = mediaPlayer.getCurrentPosition();//保存当前进度，ijk 切换轨道 会有快进几秒

                    if (mediaPlayer instanceof IjkmPlayer) {
                        mController.mSubtitleView.destroy();
                        mController.mSubtitleView.clearSubtitleCache();
                        mController.mSubtitleView.isInternal = true;
                        ((IjkmPlayer) mediaPlayer).setTrack(value.trackId);
                        new Handler().postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                mediaPlayer.seekTo(progress);
                                mediaPlayer.start();
                            }
                        }, 800);
                    }
                    if (mediaPlayer instanceof EXOmPlayer) {
                        mController.mSubtitleView.destroy();
                        mController.mSubtitleView.clearSubtitleCache();
                        mController.mSubtitleView.isInternal = true;
                        ((EXOmPlayer) mediaPlayer).selectExoTrack(value);
                        new Handler().postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                mediaPlayer.seekTo(progress);
                                mediaPlayer.start();
                                mController.startProgress();
                            }
                        }, 800);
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
        }, new DiffUtil.ItemCallback<TrackInfoBean>() {
            @Override
            public boolean areItemsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }

            @Override
            public boolean areContentsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }
        }, bean, trackInfo.getSubtitleSelected(false));
        dialog.show();
    }

    void selectMyAudioTrack() {
        AbstractPlayer mediaPlayer = mVideoView.getMediaPlayer();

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
            Toast.makeText(mContext, getString(R.string.vod_no_audio), Toast.LENGTH_SHORT).show();
            return;
        }

        List<TrackInfoBean> bean = trackInfo.getAudio();
        if (bean.size() < 1) {
            Toast.makeText(mContext, getString(R.string.vod_no_audio), Toast.LENGTH_SHORT).show();
            return;
        }
        SelectDialog<TrackInfoBean> dialog = new SelectDialog<>(PlayActivity.this);
        dialog.setTip(getString(R.string.vod_audio));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<TrackInfoBean>() {
            @Override
            public void click(TrackInfoBean value, int pos) {
                try {
                    for (TrackInfoBean audio : bean) {
                        audio.selected = audio.trackId == value.trackId;
                    }
                    mediaPlayer.pause();
                    long progress = mediaPlayer.getCurrentPosition();//保存当前进度，ijk 切换轨道 会有快进几秒
                    if (mediaPlayer instanceof IjkmPlayer) {
                        ((IjkmPlayer) mediaPlayer).setTrack(value.trackId);
                    }
                    if (mediaPlayer instanceof EXOmPlayer) {
                        ((EXOmPlayer) mediaPlayer).selectExoTrack(value);
                    }
                    if (mediaPlayer instanceof AndroidMediaPlayer) {
                        ((AndroidMediaPlayer) mediaPlayer).setTrack(value.trackId);
                    }
                    new Handler().postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            mediaPlayer.seekTo(progress);
                            mediaPlayer.start();
                            mController.startProgress();
                        }
                    }, 800);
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
        }, new DiffUtil.ItemCallback<TrackInfoBean>() {
            @Override
            public boolean areItemsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }

            @Override
            public boolean areContentsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }
        }, bean, trackInfo.getAudioSelected(false));
        dialog.show();
    }

    void openMyVideo() {
        Intent i = new Intent();
        i.addCategory(Intent.CATEGORY_DEFAULT);
        i.setAction(Intent.ACTION_VIEW);
        if (videoURL == null) return;
        i.setDataAndType(Uri.parse(videoURL), "video/*");
        startActivity(Intent.createChooser(i, "Open Video with ..."));
    }

    void setTip(String msg, boolean loading, boolean err) {
        runOnUiThread(new Runnable() { //影魔 解决解析偶发闪退
            @Override
            public void run() {
                mPlayLoadTip.setText(msg);
                mPlayLoadTip.setVisibility(View.VISIBLE);
                mPlayLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
                mPlayLoadErr.setVisibility(err ? View.VISIBLE : View.GONE);
            }
        });
    }

    void hideTip() {
        mPlayLoadTip.setVisibility(View.GONE);
        mPlayLoading.setVisibility(View.GONE);
        mPlayLoadErr.setVisibility(View.GONE);
    }

    void errorWithRetry(String err, boolean finish) {
        if (sourceKey != null) {
            SourceHealthManager.recordFailure(sourceKey, mVodInfo == null ? null : mVodInfo.id);
        }
        if (!autoRetry()) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (finish) {
                        Toast.makeText(mContext, err, Toast.LENGTH_SHORT).show();
                        finish();
                    } else {
                        setTip(err, false, true);
                    }
                }
            });
        }
    }

    private boolean yxdm(String url, Map<String, String> headers) {
        if (url.startsWith("https://www.ziyuantt.com/") && url.endsWith(".mp4")) {
            int st = url.indexOf("&url=");
            if (st > 1) {
                String[] urls = url.substring(st + 5).split("\\|");
                if (urls.length < 2) return false;
                stopLoadWebView(false);
                videoSegmentationURL.clear();
                videoSegmentationURL.addAll(Arrays.asList(urls));
                HashMap<String, String> hm = new HashMap<>();
                if (headers != null && headers.keySet().size() > 0) {
                    for (String k : headers.keySet()) {
                        hm.put(k, " " + headers.get(k));
                    }
                }
                loadFoundVideoUrls.add(urls[0]);
                loadFoundVideoUrlsHeader.put(videoSegmentationURL.get(0), hm);
                startPlayUrl(videoSegmentationURL.get(0), hm);
                return true;
            }
        }
        return false;
    }

    void playUrl(String url, HashMap<String, String> headers) {
        playUrl(playSessionId, url, headers);
    }

    void playUrl(String expectedSessionId, String url, HashMap<String, String> headers) {
        final PlaybackGeneration generation = RemoteServer.playbackGeneration(PLAYBACK_OWNER, expectedSessionId);
        if (generation == null || !expectedSessionId.equals(playSessionId)) return;
        final HashMap<String, String> upstreamHeaders = headers == null ? null : new HashMap<>(headers);
        PlaybackTrace.event(expectedSessionId, "PLAY_URL", "url=" + PlaybackTrace.type(url) + " headers=" + (headers == null ? 0 : headers.size()));
        lastPlaybackHeaders = upstreamHeaders == null ? null : new HashMap<>(upstreamHeaders);
        lastPlayUrl = url;
        boolean m3u8Like = url.contains("://127.0.0.1/") || M3U8.isM3u8Like(url);
        if (!m3u8Like || !Hawk.get(HawkConfig.VIDEO_PURIFY, true)) {
            startPlayUrl(expectedSessionId, url, upstreamHeaders);
            return;
        }
        OkGo.getInstance().cancelTag("m3u8-1:" + expectedSessionId);
        OkGo.getInstance().cancelTag("m3u8-2:" + expectedSessionId);
        HttpHeaders hheaders = new HttpHeaders();
        if (upstreamHeaders != null) {
            for (Map.Entry<String, String> s : upstreamHeaders.entrySet()) hheaders.put(s.getKey(), s.getValue());
        }
        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_START", "url=" + PlaybackTrace.type(url));
        final long fetchStart = System.currentTimeMillis();
        OkGo.<String>get(url)
                .tag("m3u8-1:" + expectedSessionId)
                .headers(hheaders)
                .execute(new AbsCallback<String>() {
                    @Override public void onSuccess(Response<String> response) {
                        if (!isPlaybackActive(expectedSessionId)) return;
                        String content = response.body();
                        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_DONE", "bytes=" + (content == null ? -1 : content.length()) + " ms=" + (System.currentTimeMillis() - fetchStart));
                        if (content == null || !content.startsWith("#EXTM3U")) {
                            startPlayUrl(expectedSessionId, url, upstreamHeaders);
                            return;
                        }
                        String[] lines = content.contains("\r\n") ? content.split("\r\n", 10) : content.split("\n", 10);
                        String forwardurl = "";
                        boolean dealedFirst = false;
                        for (String line : lines) {
                            if (!"".equals(line) && line.charAt(0) != '#') {
                                if (dealedFirst) {
                                    forwardurl = "";
                                    break;
                                }
                                if (line.endsWith(".m3u8") || line.contains(".m3u8?")) {
                                    if (line.startsWith("http://") || line.startsWith("https://")) {
                                        forwardurl = line;
                                    } else if (line.charAt(0) == '/') {
                                        int ifirst = url.indexOf('/', 9);
                                        forwardurl = url.substring(0, ifirst) + line;
                                    } else {
                                        int ilast = url.lastIndexOf('/');
                                        forwardurl = url.substring(0, ilast + 1) + line;
                                    }
                                }
                                dealedFirst = true;
                            }
                        }
                        if ("".equals(forwardurl)) {
                            proxyPurifiedM3u8(expectedSessionId, generation, url, content, upstreamHeaders);
                            return;
                        }
                        final String finalforwardurl = forwardurl;
                        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_START", "url=" + PlaybackTrace.type(finalforwardurl) + " hop=forward");
                        final long forwardFetchStart = System.currentTimeMillis();
                        OkGo.<String>get(forwardurl)
                                .tag("m3u8-2:" + expectedSessionId)
                                .headers(hheaders)
                                .execute(new AbsCallback<String>() {
                                    @Override public void onSuccess(Response<String> response) {
                                        if (!isPlaybackActive(expectedSessionId)) return;
                                        String content = response.body();
                                        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_DONE", "bytes=" + (content == null ? -1 : content.length()) + " ms=" + (System.currentTimeMillis() - forwardFetchStart) + " hop=forward");
                                        if (content == null || !content.startsWith("#EXTM3U")) {
                                            startPlayUrl(expectedSessionId, url, upstreamHeaders);
                                            return;
                                        }
                                        proxyPurifiedM3u8(expectedSessionId, generation, finalforwardurl, content, upstreamHeaders);
                                    }
                                    @Override public String convertResponse(okhttp3.Response response) throws Throwable {
                                        return PlaybackAssistant.readBoundedString(response, M3U8.MAX_PURIFY_CHARS);
                                    }
                                    @Override public void onError(Response<String> response) {
                                        super.onError(response);
                                        if (!isPlaybackActive(expectedSessionId)) return;
                                        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_FAIL", "hop=forward");
                                        startPlayUrl(expectedSessionId, url, upstreamHeaders);
                                    }
                                });
                    }
                    @Override public String convertResponse(okhttp3.Response response) throws Throwable {
                        return PlaybackAssistant.readBoundedString(response, M3U8.MAX_PURIFY_CHARS);
                    }
                    @Override public void onError(Response<String> response) {
                        super.onError(response);
                        if (!isPlaybackActive(expectedSessionId)) return;
                        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_FAIL", "");
                        startPlayUrl(expectedSessionId, url, upstreamHeaders);
                    }
                });
    }

    private void proxyPurifiedM3u8(final String expectedSessionId, final PlaybackGeneration generation,
                                   final String sourceUrl, final String content, final HashMap<String, String> headers) {
        if (!isPlaybackActive(expectedSessionId)) return;
        int ilast = sourceUrl.lastIndexOf('/');
        final String baseUrl = sourceUrl.substring(0, ilast + 1);
        if (m3u8PreparationQueue == null) m3u8PreparationQueue = new BoundedPreparationQueue("activity-m3u8-prep", 4);
        m3u8PreparationQueue.submit(
                () -> isPlaybackActive(expectedSessionId) && RemoteServer.isPlaybackActive(generation),
                () -> {
                    M3U8.PurifyOutcome outcome = M3U8.purifyDetailed(baseUrl, content, sourceKey);
                    PlaybackTrace.event(expectedSessionId, "M3U8_PURIFY_RESULT", "mode=" + outcome.mode + " ads=" + outcome.adCount
                            + " ms=" + outcome.costMs + (outcome.error.length() == 0 ? "" : " error=" + outcome.error));
                    PlaybackTrace.dumpPlaylist(expectedSessionId, "raw", content);
                    if (outcome.content != null) PlaybackTrace.dumpPlaylist(expectedSessionId, "purified", outcome.content);
                    String effectivePlaylist = outcome.content == null ? content : outcome.content;
                    PlaybackAssistant.warmFirstSegmentAsync(M3U8.resolveAll(baseUrl, effectivePlaylist), headers);
                    Map<String, String> targets = new LinkedHashMap<>();
                    String proxyBase = "http://127.0.0.1:" + RemoteServer.serverPort + "/m3u8-proxy/" + expectedSessionId + "/";
                    String proxyContent = M3U8.resolveAndProxySegments(baseUrl,
                            effectivePlaylist, upstream -> {
                                String id = java.util.UUID.randomUUID().toString();
                                targets.put(id, upstream);
                                return proxyBase + id;
                            });
                    return new PreparedPlaylist(proxyContent, outcome.content, outcome.mode, outcome.error,
                            outcome.adCount, outcome.costMs, targets);
                }, new BoundedPreparationQueue.Callback<PreparedPlaylist>() {
                    @Override public void onReady(PreparedPlaylist prepared) {
                        if (!isPlaybackActive(expectedSessionId) || !RemoteServer.isPlaybackActive(generation)) return;
                        if (RemoteServer.putM3u8Session(generation, prepared.proxyContent, headers, prepared.targets) == null) return;
                        PlaybackTrace.event(expectedSessionId, "M3U8_PROXY_READY", "base=" + PlaybackTrace.type(baseUrl));
                        startPlayUrl(expectedSessionId, "http://127.0.0.1:" + RemoteServer.serverPort + "/m3u8/"
                                + expectedSessionId + ".m3u8", headers);
                    }

                    @Override public void onDropped(String reason) {
                        if (("QUEUE_FULL".equals(reason) || !"STALE".equals(reason) && !"CLOSED".equals(reason))
                                && isPlaybackActive(expectedSessionId)) {
                            PlaybackTrace.event(expectedSessionId, "M3U8_PREP_FALLBACK", "reason=" + reason);
                            startPlayUrl(expectedSessionId, sourceUrl, headers);
                        }
                    }
                });
    }

    void startPlayUrl(String url, HashMap<String, String> headers) {
        startPlayUrl(playSessionId, url, headers);
    }

    void startPlayUrl(String expectedSessionId, String url, HashMap<String, String> headers) {
        final PlaybackGeneration generation = RemoteServer.playbackGeneration(PLAYBACK_OWNER, expectedSessionId);
        if (generation == null || !expectedSessionId.equals(playSessionId)) return;
        final HashMap<String, String> finalHeaders = headers == null ? null : new HashMap<>(headers);
        final boolean forceExo = url.startsWith("data:application/dash+xml;base64,") || url.contains(".mpd") || url.contains("type=mpd");
        final String traceOrigin = forceExo ? "exo" : PlaybackOrigin.forPlayerType(mVodPlayerCfg.optInt("pl", -1));
        PlaybackTrace.event(expectedSessionId, "PLAYER_SET_SOURCE", "origin=" + traceOrigin + " url=" + PlaybackTrace.type(url) + " headers=" + (headers == null ? 0 : headers.size()));
        lastPlaybackHeaders = finalHeaders == null ? null : new HashMap<>(finalHeaders);
        final String finalUrl = url;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isPlaybackActive(expectedSessionId) || !RemoteServer.isPlaybackActive(generation)) return;
                playbackOrigin = traceOrigin;
                stopParse();
                if (!isPlaybackActive(expectedSessionId)) return;
                if (mVideoView != null) {
                    PlaybackTrace.event(expectedSessionId, "RELEASE", "reason=set-source");
                    mVideoView.release();
                    if (finalUrl != null) {
                        String url = finalUrl;
                        videoURL = url;
                        try {
                            int playerType = mVodPlayerCfg.getInt("pl");
                            // takagen99: Check for External Player
                            extPlay = false;
                            if (playerType >= 10) {
                                PlaybackTrace.event(expectedSessionId, "EXTERNAL_PLAYER", "player=" + playerType);
                                VodInfo.VodSeries vs = mVodInfo.seriesMap.get(mVodInfo.playFlag).get(mVodInfo.getplayIndex());
                                String playTitle = mVodInfo.name + " : " + vs.name;
                                setTip("调用外部播放器" + PlayerHelper.getPlayerName(playerType) + "进行播放", true, false);
                                boolean callResult = false;
                                switch (playerType) {
                                    case 10: {
                                        extPlay = true;
                                        callResult = MXPlayer.run(PlayActivity.this, url, playTitle, playSubtitle, finalHeaders);
                                        break;
                                    }
                                    case 11: {
                                        extPlay = true;
                                        callResult = ReexPlayer.run(PlayActivity.this, url, playTitle, playSubtitle, finalHeaders);
                                        break;
                                    }
                                    case 12: {
                                        extPlay = true;
                                        callResult = Kodi.run(PlayActivity.this, url, playTitle, playSubtitle, finalHeaders);
                                        break;
                                    }
                                }
                                setTip("调用外部播放器" + PlayerHelper.getPlayerName(playerType) + (callResult ? "成功" : "失败"), callResult, !callResult);
                                return;
                            }
                        } catch (JSONException e) {
                            e.printStackTrace();
                        }
                        hideTip();
                        if (url.startsWith("data:application/dash+xml;base64,")) {
                            PlayerHelper.updateCfg(mVideoView, mVodPlayerCfg, 2);
                            App.getInstance().setDashData(url.split("base64,")[1]);
                            url = ControlManager.get().getAddress(true) + "dash/proxy.mpd";
                        } else if (url.contains(".mpd") || url.contains("type=mpd")) {
                            PlayerHelper.updateCfg(mVideoView, mVodPlayerCfg, 2);
                        } else {
                            PlayerHelper.updateCfg(mVideoView, mVodPlayerCfg);
                        }
                        mVideoView.setProgressKey(progressKey);
                        if (!isPlaybackActive(expectedSessionId)) return;
                        if (finalHeaders != null) {
                            mVideoView.setUrl(url, finalHeaders);
                        } else {
                            mVideoView.setUrl(url);
                        }
                        mVideoView.start();
                        PlaybackTrace.event(expectedSessionId, "PLAYER_START", "origin=" + traceOrigin);
                        if (playbackWatchdog != null) playbackWatchdog.start(expectedSessionId, url, traceOrigin);
                        mController.resetSpeed();
                    }
                }
            }
        });
    }

    private void recoverPlayback(String reason, long position, int playState, long tcpSpeed) {
        if (TextUtils.isEmpty(videoURL) || mVideoView == null) return;
        if (position > 0 && !TextUtils.isEmpty(progressKey)) {
            CacheManager.save(MD5.string2MD5(progressKey), position);
        }

        PlaybackTrace.event(playSessionId, "RECOVER_PLAYBACK", "reason=" + reason + " state=" + playState + " position=" + position + " speed=" + tcpSpeed);
        setTip("播放卡住，正在恢复", true, false);
        HashMap<String, String> headers = lastPlaybackHeaders == null ? null : new HashMap<>(lastPlaybackHeaders);
        // m3u8 卡死恢复：重跑 playUrl 重新拉取并净化（广告分片 URL 常已过期，复用旧本地地址会在同一边界再卡死）
        if (!TextUtils.isEmpty(lastPlayUrl) && !lastPlayUrl.contains("://127.0.0.1/") && M3U8.isM3u8Like(lastPlayUrl)) {
            playUrl(lastPlayUrl, headers);
            return;
        }
        startPlayUrl(videoURL, headers);
    }

    private void initSubtitleView() {
        AbstractPlayer mediaPlayer = mVideoView.getMediaPlayer();
        TrackInfo trackInfo = null;
        if (mVideoView.getMediaPlayer() instanceof IjkmPlayer) {
            trackInfo = ((IjkmPlayer) (mVideoView.getMediaPlayer())).getTrackInfo();
            if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                mController.mSubtitleView.hasInternal = true;
            }
            ((IjkmPlayer) (mVideoView.getMediaPlayer())).setOnTimedTextListener(new IMediaPlayer.OnTimedTextListener() {
                @Override
                public void onTimedText(IMediaPlayer mp, IjkTimedText text) {
                    if (mController.mSubtitleView.isInternal) {
                        Subtitle subtitle = new Subtitle();
                        subtitle.content = text.getText();
                        mController.mSubtitleView.onSubtitleChanged(subtitle);
                    }
                }
            });
        }

        if (mVideoView.getMediaPlayer() instanceof EXOmPlayer) {
            trackInfo = ((EXOmPlayer) (mVideoView.getMediaPlayer())).getTrackInfo();
            if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                mController.mSubtitleView.hasInternal = true;
            }
            ((EXOmPlayer) (mVideoView.getMediaPlayer())).setOnTimedTextListener(new Player.Listener() {
                @Override
                public void onCues(@NonNull List<Cue> cues) {
                    if (cues.size() > 0) {
                        CharSequence ss = cues.get(0).text;
                        if (ss != null && mController.mSubtitleView.isInternal) {
                            Subtitle subtitle = new Subtitle();
                            subtitle.content = ss.toString();
                            mController.mSubtitleView.onSubtitleChanged(subtitle);
                        }
                    }else {
                        Subtitle subtitle = new Subtitle();
                        subtitle.content = "";
                        mController.mSubtitleView.onSubtitleChanged(subtitle);
                    }
                }
            });
        }

        mController.mSubtitleView.bindToMediaPlayer(mVideoView.getMediaPlayer());
        mController.mSubtitleView.setPlaybackGeneration(playSessionId);
        mController.mSubtitleView.setPlaySubtitleCacheKey(subtitleCacheKey);
        String subtitlePathCache = (String) CacheManager.getCache(MD5.string2MD5(subtitleCacheKey));
        if (subtitlePathCache != null && !subtitlePathCache.isEmpty()) {
            mController.mSubtitleView.setSubtitlePath(subtitlePathCache);
        } else {
            if (playSubtitle != null && playSubtitle.length() > 0) {
                mController.mSubtitleView.setSubtitlePath(playSubtitle);
            } else {
                if (mController.mSubtitleView.hasInternal) {
                    mController.mSubtitleView.isInternal = true;
                    if (mediaPlayer instanceof IjkmPlayer) {
                        if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                            List<TrackInfoBean> subtitleTrackList = trackInfo.getSubtitle();
                            int selectedIndex = trackInfo.getSubtitleSelected(true);
                            boolean hasCh = false;
                            for (TrackInfoBean subtitleTrackInfoBean : subtitleTrackList) {
                                String lowerLang = subtitleTrackInfoBean.language.toLowerCase();
                                if (lowerLang.startsWith("zh") || lowerLang.startsWith("ch")) {
                                    hasCh = true;
                                    if (selectedIndex != subtitleTrackInfoBean.trackId) {
                                        ((IjkmPlayer) (mVideoView.getMediaPlayer())).setTrack(subtitleTrackInfoBean.trackId);
                                        break;
                                    }
                                }
                            }
                            if (!hasCh)
                                ((IjkmPlayer) (mVideoView.getMediaPlayer())).setTrack(subtitleTrackList.get(0).trackId);
                        }
                    }
                }
            }
        }
    }

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
        sourceViewModel.playResult.observeForever(mObserverPlayResult);
    }

    private final Observer<JSONObject> mObserverPlayResult = new Observer<JSONObject>() {
        @Override
        public void onChanged(JSONObject info) {
            if (info == null) return;
            final String resultSessionId = info.optString(SourceViewModel.PLAY_SESSION_KEY, "");
            if (!isPlaybackActive(resultSessionId)) return;
            if (info.has(SourceViewModel.PLAY_ERROR_KEY)) {
                PlaybackTrace.event(resultSessionId, "SOURCE_PLAY_RESULT", "ok=false error=" + info.optString(SourceViewModel.PLAY_ERROR_KEY));
                errorWithRetry("获取播放信息错误", true);
                return;
            }
            if (info != null) {
                PlaybackTrace.event(resultSessionId, "SOURCE_PLAY_RESULT", "ok=true parse=" + info.optString("parse", "") + " url=" + PlaybackTrace.type(info.optString("url", "")));
                try {
                    progressKey = info.optString("proKey", null);
                    boolean parse = info.optString("parse", "1").equals("1");
                    boolean jx = info.optString("jx", "0").equals("1");
                    playSubtitle = info.optString("subt", /*"https://dash.akamaized.net/akamai/test/caption_test/ElephantsDream/ElephantsDream_en.vtt"*/"");
                    if (playSubtitle.isEmpty() && info.has("subs")) {
                        try {
                            JSONObject obj = info.getJSONArray("subs").optJSONObject(0);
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
                                }
                                String filename = name + (name.toLowerCase().endsWith(ext) ? "" : ext);
                                url += "#" + URLEncoder.encode(filename);
                            }
                            playSubtitle = url;
                        } catch (Throwable th) {
                        }
                    }
                    subtitleCacheKey = info.optString("subtKey", null);
                    String playUrl = info.optString("playUrl", "");
                    String msg = info.optString("msg", "");
                    if (!msg.isEmpty()) {
                        Toast.makeText(PlayActivity.this, msg, Toast.LENGTH_SHORT).show();
                    }
                    String flag = info.optString("flag");
                    String url = info.getString("url");
                    String danmaku = info.optString("danmaku");
                    HashMap<String, String> headers = null;
                    webUserAgent = null;
                    webHeaderMap = null;
                    if (info.has("header")) {
                        try {
                            JSONObject hds = new JSONObject(info.getString("header"));
                            Iterator<String> keys = hds.keys();
                            while (keys.hasNext()) {
                                String key = keys.next();
                                if (headers == null) {
                                    headers = new HashMap<>();
                                }
                                headers.put(key, hds.getString(key));
                                if (key.equalsIgnoreCase("user-agent")) {
                                    webUserAgent = hds.getString(key).trim();
                                } else if (key.equalsIgnoreCase("cookie")) {
                                    for (String split : hds.getString(key).split(";"))
                                        CookieManager.getInstance().setCookie(url, split.trim());
                                }
                            }
                            webHeaderMap = headers;
                        } catch (Throwable th) {

                        }
                    }
                    if (parse || jx) {
                        boolean userJxList = (playUrl.isEmpty() && ApiConfig.get().getVipParseFlags().contains(flag)) || jx;
                        initParse(flag, userJxList, playUrl, url);
                    } else {
                        mController.showParse(false);
                        playUrl(resultSessionId, playUrl + url, headers);
                    }
                    checkDanmu(danmaku);
                } catch (Throwable th) {
                    PlaybackTrace.error(resultSessionId, "SOURCE_PLAY_RESULT", th);
                    errorWithRetry("获取播放信息错误", true);
                }
            } else {
                PlaybackTrace.event(playSessionId, "SOURCE_PLAY_RESULT", "ok=false");
                errorWithRetry("获取播放信息错误", true);
            }
        }
    };

    private void checkDanmu(String danmu) {
        danmuText = danmu;
        mDanmuView.release();
        mDanmuView.setVisibility(TextUtils.isEmpty(danmuText) || !HawkUtils.getDanmuOpen() ? View.GONE : View.VISIBLE);
        mController.setHasDanmu(!TextUtils.isEmpty(danmuText) && HawkUtils.getDanmuOpen());
    }

    private void prepareDanmuAfterFirstFrame() {
        if (TextUtils.isEmpty(danmuText)
                || !HawkUtils.getDanmuOpen()
                || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode())) return;
        PlaybackTrace.event(playSessionId, "DANMU_PREPARE", "phase=after-first-frame");
        setDanmuViewSettings(true);
    }

    private void initData() {
        Intent intent = getIntent();
        if (intent != null && intent.getExtras() != null) {
            Bundle bundle = intent.getExtras();
            mVodInfo = (VodInfo) bundle.getSerializable("VodInfo");
            sourceKey = bundle.getString("sourceKey");
            pendingTraceSessionId = bundle.getString("playbackTraceSessionId");
            sourceBean = ApiConfig.get().getSource(sourceKey);
            initPlayerCfg();
            play(false);
        }
    }

    void initPlayerCfg() {
        try {
            mVodPlayerCfg = new JSONObject(mVodInfo.playerCfg);
        } catch (Throwable th) {
            mVodPlayerCfg = new JSONObject();
        }
        try {
            if (!mVodPlayerCfg.has("pl")) {
                int playType = Hawk.get(HawkConfig.PLAY_TYPE, 1);
                boolean configurationFile = HawkUtils.getVodPlayerPreferredConfigurationFile();
                int playerType = sourceBean.getPlayerType();
                if (configurationFile && playerType != -1) {
                    playType = playerType;
                }
                mVodPlayerCfg.put("pl", playType);
            } else {
                //如果手动修改过那么该处的默认值不生效
//                boolean configurationFile = HawkUtils.getVodPlayerPreferredConfigurationFile();
//                if (!configurationFile) {
//                    int playType = Hawk.get(HawkConfig.PLAY_TYPE, 0);
//                    mVodPlayerCfg.put("pl", playType);
//                }
            }

            if (!mVodPlayerCfg.has("pr")) {
                mVodPlayerCfg.put("pr", Hawk.get(HawkConfig.PLAY_RENDER, 0));
            }
            if (!mVodPlayerCfg.has("ijk")) {
                mVodPlayerCfg.put("ijk", Hawk.get(HawkConfig.IJK_CODEC, ""));
            }
            if (!mVodPlayerCfg.has("sc")) {
                mVodPlayerCfg.put("sc", Hawk.get(HawkConfig.PLAY_SCALE, 0));
            }
            if (!mVodPlayerCfg.has("sp")) {
                mVodPlayerCfg.put("sp", 1.0f);
            }
            if (!mVodPlayerCfg.has("st")) {
                mVodPlayerCfg.put("st", 0);
            }
            if (!mVodPlayerCfg.has("et")) {
                mVodPlayerCfg.put("et", 0);
            }
        } catch (Throwable th) {

        }
        mController.setPlayerConfig(mVodPlayerCfg);
    }

    void initPlayerDrive() {
        try {
            if (!mVodPlayerCfg.has("pl")) {
                mVodPlayerCfg.put("pl", Hawk.get(HawkConfig.PLAY_TYPE, 1));
            }
            if (!mVodPlayerCfg.has("pr")) {
                mVodPlayerCfg.put("pr", Hawk.get(HawkConfig.PLAY_RENDER, 0));
            }
            if (!mVodPlayerCfg.has("ijk")) {
                mVodPlayerCfg.put("ijk", Hawk.get(HawkConfig.IJK_CODEC, ""));
            }
            if (!mVodPlayerCfg.has("sc")) {
                mVodPlayerCfg.put("sc", Hawk.get(HawkConfig.PLAY_SCALE, 0));
            }
            if (!mVodPlayerCfg.has("sp")) {
                mVodPlayerCfg.put("sp", 1.0f);
            }
            if (!mVodPlayerCfg.has("st")) {
                mVodPlayerCfg.put("st", 0);
            }
            if (!mVodPlayerCfg.has("et")) {
                mVodPlayerCfg.put("et", 0);
            }
        } catch (Throwable th) {

        }
        mController.setPlayerConfig(mVodPlayerCfg);
    }

    // takagen99 : Add check for external players not enter PIP    
    private boolean extPlay = false;

    @Override
    public void onUserLeaveHint() {
        if (supportsPiPMode() && !extPlay && Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) == 2) {
            // Calculate Video Resolution
            int vWidth = mVideoView.getVideoSize()[0];
            int vHeight = mVideoView.getVideoSize()[1];
            Rational ratio = null;
            if (vWidth != 0) {
                if ((((double) vWidth) / ((double) vHeight)) > 2.39) {
                    vHeight = (int) (((double) vWidth) / 2.35);
                }
                ratio = new Rational(vWidth, vHeight);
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
                    .setActions(actions).build();
            enterPictureInPictureMode(params);

            mController.hideBottom();
            mVideoView.postDelayed(() -> {
                if (!mVideoView.isPlaying()) {
                    mController.togglePlay();
                }
            }, 400);
        }
        super.onUserLeaveHint();
    }

    @Override
    public void onBackPressed() {
        if (mController.onBackPressed()) {
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null) {
            if (mController.onKeyEvent(event)) {
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // takagen99 : Use onStopCalled to track close activity
    private boolean onStopCalled;

    @Override
    protected void onResume() {
        super.onResume();
        PlaybackTrace.event(playSessionId, "RESUME");
        if (playbackWatchdog != null) playbackWatchdog.resume();
        if (mVideoView != null) {
            onStopCalled = false;
            mVideoView.resume();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        onStopCalled = true;
    }

    // takagen99
    @Override
    protected void onPause() {
        super.onPause();
        PlaybackTrace.event(playSessionId, "PAUSE");
        if (playbackWatchdog != null) playbackWatchdog.pause();
        if (mVideoView != null) {
            mVideoView.pause();
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private android.app.RemoteAction generateRemoteAction(int iconResId, int actionCode, String title, String desc) {
        final PendingIntent intent = PendingIntent.getBroadcast(
                        PlayActivity.this,
                        actionCode,
                        new Intent(BROADCAST_ACTION).putExtra("action", actionCode),
                        0);
        final Icon icon = Icon.createWithResource(PlayActivity.this, iconResId);
        return (new android.app.RemoteAction(icon, title, desc, intent));
    }

    // takagen99 : PIP fix to close video when close window
    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode);
        if (supportsPiPMode() && isInPictureInPictureMode) {
            pipActionReceiver = new BroadcastReceiver() {

                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || !intent.getAction().equals(BROADCAST_ACTION) || mController == null) {
                        return;
                    }

                    int currentStatus = intent.getIntExtra("action", 1);
                    if (currentStatus == BROADCAST_ACTION_PREV) {
                        playPrevious();
                    } else if (currentStatus == BROADCAST_ACTION_PLAYPAUSE) {
                        mController.togglePlay();
                    } else if (currentStatus == BROADCAST_ACTION_NEXT) {
                        playNext(false);
                    }
                }
            };
            registerReceiver(pipActionReceiver, new IntentFilter(BROADCAST_ACTION));

        } else {
            // Closed playback
            if (onStopCalled) {
                PlaybackTrace.event(playSessionId, "RELEASE", "reason=pip-close");
                if (playbackWatchdog != null) playbackWatchdog.stop("pip-close");
                PlaybackResourceGuard.leavePlayback(playSessionId, "pip-close");
                RemoteServer.removeM3u8Session(playbackGeneration);
                mVideoView.release();
            }
            unregisterReceiver(pipActionReceiver);
            pipActionReceiver = null;
        }
    }

    @Override
    protected void onDestroy() {
        if (m3u8PreparationQueue != null) {
            m3u8PreparationQueue.close();
            m3u8PreparationQueue = null;
        }
        super.onDestroy();
        EventBus.getDefault().unregister(this);
        if(executorService!=null){
            executorService.shutdownNow();
            executorService = null;
        }
        //手动注销
        sourceViewModel.playResult.removeObserver(mObserverPlayResult);
        if (mVideoView != null) {
            PlaybackTrace.event(playSessionId, "RELEASE", "reason=destroy");
            if (playbackWatchdog != null) playbackWatchdog.stop("destroy");
            PlaybackResourceGuard.leavePlayback(playSessionId, "destroy");
            RemoteServer.removeM3u8Session(playbackGeneration);
            mVideoView.release();
            mVideoView = null;
        }
        stopLoadWebView(true);
        stopParse();
        RemoteServer.removeM3u8Session(playbackGeneration);
        if (FeatureFlags.isThunderEnabled()) {
            Thunder.stop(false); // 停止磁力下载
            Jianpian.finish();//停止p2p下载
        }
        App.getInstance().setDashData(null);
    }

    private VodInfo mVodInfo;
    private JSONObject mVodPlayerCfg;
    private String sourceKey;
    private SourceBean sourceBean;
    private static final String PLAYBACK_OWNER = "activity";
    private volatile String playSessionId;
    private String pendingTraceSessionId;
    private volatile PlaybackGeneration playbackGeneration;
    private volatile String playbackOrigin = "unknown";
    private PlaybackWatchdog playbackWatchdog;
    private HashMap<String, String> lastPlaybackHeaders;
    /** 最近一次传入 playUrl 的原始地址（远端），供卡死恢复时重新拉取+净化 */
    private String lastPlayUrl;

    public void playNext(boolean inProgress) {
        boolean hasNext = true;
        if (mVodInfo == null || mVodInfo.seriesMap.get(mVodInfo.playFlag) == null) {
            hasNext = false;
        } else {
            hasNext = mVodInfo.getplayIndex() + 1 < mVodInfo.seriesMap.get(mVodInfo.playFlag).size();
        }
        if (!hasNext) {
            if (mVodInfo.reverseSort) {
                Toast.makeText(this, "已经是第一集了", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "已经是最后一集了", Toast.LENGTH_SHORT).show();
            }
            if (inProgress) {
                this.finish();
            }
            return;
        }
        mVodInfo.playIndex++;
        mVodInfo.playGroup += mVodInfo.playIndex / mVodInfo.playGroupCount;
        mVodInfo.playIndex = mVodInfo.playIndex % mVodInfo.playGroupCount;
        play(false);
    }

    public void playPrevious() {
        boolean hasPre = true;
        if (mVodInfo == null || mVodInfo.seriesMap.get(mVodInfo.playFlag) == null) {
            hasPre = false;
        } else {
            hasPre = mVodInfo.getplayIndex() - 1 >= 0;
        }
        if (!hasPre) {
            if (mVodInfo.reverseSort) {
                Toast.makeText(this, "已经是最后一集了", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "已经是第一集了", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (mVodInfo.playIndex == 0) {
            mVodInfo.playGroup--;
            mVodInfo.playIndex = mVodInfo.playGroupCount - 1;
        } else {
            mVodInfo.playIndex--;
        }
        play(false);
    }

    private int autoRetryCount = 0;
    private final SwitchBudget switchBudget = new SwitchBudget();
    private final NextEpisodePreloadCache preloadCache = new NextEpisodePreloadCache();
    private boolean nextEpisodePreloadTriggered = false;
    private boolean upNextToastShown = false;
    private boolean rolloverRecorded = false;
    private volatile long playStartedAtMs = 0L;

    private void handlePlaybackProgressTick(int positionMs, int durationMs) {
        if (mVodInfo == null || mVodInfo.seriesMap == null || durationMs <= 0) return;
        long nowMs = android.os.SystemClock.elapsedRealtime();
        switchBudget.onHealthyPlaybackTick(nowMs);
        List<VodInfo.VodSeries> list = mVodInfo.seriesMap.get(mVodInfo.playFlag);
        boolean hasNext = list != null && mVodInfo.getplayIndex() + 1 < list.size();
        if (PlaybackContinuityRules.shouldPreloadNextEpisode(positionMs, durationMs, hasNext, nextEpisodePreloadTriggered)) {
            nextEpisodePreloadTriggered = true;
            PlaybackAssistant.preloadNextEpisodeAsync(mVodInfo, sourceKey, lastPlaybackHeaders,
                    preloadCache, preloadCache.currentRevision());
        }
        int et = mVodPlayerCfg == null ? 0 : mVodPlayerCfg.optInt("et", 0);
        int upNextSec = PlaybackContinuityRules.upNextCountdownSeconds(positionMs, durationMs, et, hasNext);
        if (upNextSec > 0 && !upNextToastShown) {
            upNextToastShown = true;
            VodInfo.VodSeries next = list.get(mVodInfo.getplayIndex() + 1);
            Toast.makeText(this, "即将播放下一集：" + (next == null ? "" : next.name), Toast.LENGTH_SHORT).show();
        }
        if (!rolloverRecorded && PlaybackContinuityRules.shouldRolloverToNextEpisode(positionMs, durationMs, hasNext)) {
            rolloverRecorded = true;
            if (progressKey != null) CacheManager.delete(MD5.string2MD5(progressKey), 0);
            String nextKey = mVodInfo.sourceKey + mVodInfo.id + mVodInfo.playFlag + (mVodInfo.getplayIndex() + 1);
            CacheManager.save(MD5.string2MD5(nextKey), 0L);
        }
    }

    boolean autoRetry() {
        switchPlayer();
        if (loadFoundVideoUrls != null && loadFoundVideoUrls.size() > 0) {
            autoRetryFromLoadFoundVideoUrls();
            return true;
        }
        if (autoRetryCount < 1) {
            autoRetryCount++;
            play(false);
            return true;
        } else {
            autoRetryCount = 0;
            long nowMs = android.os.SystemClock.elapsedRealtime();
            if (mVodInfo != null && mVodInfo.playFlag != null) {
                switchBudget.recordFailure(mVodInfo.playFlag, nowMs);
            }
            PlaybackAssistant.LineSwitchCandidate candidate =
                    PlaybackAssistant.findNextHealthyPlayLine(mVodInfo, switchBudget, nowMs);
            if (candidate != null) {
                switchBudget.recordAutoSwitch(nowMs);
                preloadCache.invalidate();
                mVodInfo.playFlag = candidate.playFlag;
                PlaybackAssistant.applyEpisodeIndex(mVodInfo, candidate.episodeIndex);
                runOnUiThread(() -> Toast.makeText(mContext,
                        "当前线路异常，已自动切换至 " + candidate.playFlag, Toast.LENGTH_SHORT).show());
                play(false);
                return true;
            }
            return false;
        }
    }

    void switchPlayer() {
        try {
            int playerType = mVodPlayerCfg.getInt("pl") == 1 ? 2 : 1;
            mVodPlayerCfg.put("pl", playerType);
            mController.setPlayerConfig(mVodPlayerCfg);
            mVodInfo.playerCfg = mVodPlayerCfg.toString();
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, mVodPlayerCfg));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    void autoRetryFromLoadFoundVideoUrls() {
        String videoUrl = loadFoundVideoUrls.poll();
        HashMap<String, String> header = loadFoundVideoUrlsHeader.get(videoUrl);
        playUrl(videoUrl, header);
    }

    void initParseLoadFound() {
        loadFoundCount.set(0);
        loadFoundVideoUrls = new LinkedList<String>();
        loadFoundVideoUrlsHeader = new HashMap<String, HashMap<String, String>>();
    }

    private boolean isPlaybackActive(String expectedSessionId) {
        return expectedSessionId != null && expectedSessionId.equals(playSessionId)
                && RemoteServer.playbackGeneration(PLAYBACK_OWNER, expectedSessionId) != null;
    }

    public void play(boolean reset) {
        playStartedAtMs = android.os.SystemClock.elapsedRealtime();
        nextEpisodePreloadTriggered = false;
        upNextToastShown = false;
        rolloverRecorded = false;
        VodInfo.VodSeries vs = mVodInfo.seriesMap.get(mVodInfo.playFlag).get(mVodInfo.getplayIndex());
        String previousPlaySessionId = playSessionId;
        stopParse();
        RemoteServer.removeM3u8Session(playbackGeneration);
        String requestedTraceSessionId = pendingTraceSessionId;
        pendingTraceSessionId = null;
        playSessionId = PlaybackTrace.begin(requestedTraceSessionId, sourceKey, mVodInfo.playFlag, vs.url);
        playbackGeneration = RemoteServer.activatePlayback(PLAYBACK_OWNER, playSessionId);
        PlaybackResourceGuard.switchPlayback(previousPlaySessionId, playSessionId, sourceKey);
        if (playbackWatchdog != null) playbackWatchdog.stop("new-play");
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, mVodInfo.getplayIndex()));
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH_NOTIFY, mVodInfo.name + "&&" + vs.name));
        String playTitleInfo = mVodInfo.name + " : " + vs.name;
        setTip("正在获取播放信息", true, false);
        mController.setTitle(playTitleInfo);
        RemoteServer.vodName = mVodInfo.name;
        RemoteServer.artist = vs.name;

        initParseLoadFound();
        if (mVideoView != null) {
            PlaybackTrace.event(playSessionId, "RELEASE", "reason=replay");
            mVideoView.release();
        }
        subtitleCacheKey = mVodInfo.sourceKey + "-" + mVodInfo.id + "-" + mVodInfo.playFlag + "-" + mVodInfo.getplayIndex() + "-" + vs.name + "-subt";
        progressKey = mVodInfo.sourceKey + mVodInfo.id + mVodInfo.playFlag + mVodInfo.getplayIndex();
        //重新播放清除现有进度
        if (reset) {
            CacheManager.delete(MD5.string2MD5(progressKey), 0);
            CacheManager.delete(MD5.string2MD5(subtitleCacheKey), "");
        }
        if (vs.url.startsWith("tvbox-drive://")) {
            progressKey = vs.url.replace("tvbox-drive://", "");
            // takagen99: Quick Fix for Media Options in Drive playback
            initPlayerDrive();
            mController.showParse(false);
            HashMap<String, String> headers = null;
            if (mVodInfo.playerCfg != null && mVodInfo.playerCfg.length() > 0) {
                JsonObject playerConfig = JsonParser.parseString(mVodInfo.playerCfg).getAsJsonObject();
                if (playerConfig.has("headers")) {
                    headers = new HashMap<>();
                    for (JsonElement headerEl : playerConfig.getAsJsonArray("headers")) {
                        JsonObject headerJson = headerEl.getAsJsonObject();
                        headers.put(headerJson.get("name").getAsString(), headerJson.get("value").getAsString());
                    }
                }
            }
            playUrl(vs.url.replace("tvbox-drive://", ""), headers);
            return;
        }
        if(FeatureFlags.isThunderEnabled() && Jianpian.isJpUrl(vs.url)){//荐片地址特殊判断
            String jp_url= vs.url;
            mController.showParse(false);
            if(vs.url.startsWith("tvbox-xg:")){
                playUrl(Jianpian.JPUrlDec(jp_url.substring(9)), null);
            }else {
                playUrl(Jianpian.JPUrlDec(jp_url), null);
            }
            return;
        }
        final String thunderSessionId = playSessionId;
        if (FeatureFlags.isThunderEnabled() && Thunder.play(vs.url, new Thunder.ThunderCallback() {
            @Override
            public void status(int code, String info) {
                if (!isPlaybackActive(thunderSessionId)) return;
                if (code < 0) {
                    setTip(info, false, true);
                } else {
                    setTip(info, true, false);
                }
            }

            @Override
            public void list(Map<Integer, String> urlMap) {
            }

            @Override
            public void play(String url) {
                playUrl(thunderSessionId, url, null);
            }
        })) {
            mController.showParse(false);
            return;
        }
        PlaybackTrace.event(playSessionId, "SOURCE_PLAY_START", "url=" + PlaybackTrace.type(vs.url));
        sourceViewModel.getPlay(sourceKey, mVodInfo.playFlag, progressKey, vs.url, subtitleCacheKey, playSessionId);
    }

    private String playSubtitle;
    private String subtitleCacheKey;
    private String progressKey;
    private String parseFlag;
    private String webUrl;
    private volatile String parserRequestId;
    private String webUserAgent;
    private Map<String, String> webHeaderMap;

    private void initParse(String flag, boolean useParse, String playUrl, final String url) {
        parseFlag = flag;
        webUrl = url;
        ParseBean parseBean = null;
        mController.showParse(useParse);
        if (useParse) {
            parseBean = ApiConfig.get().getDefaultParse();
        } else {
            if (playUrl.startsWith("json:")) {
                parseBean = new ParseBean();
                parseBean.setType(1);
                parseBean.setUrl(playUrl.substring(5));
            } else if (playUrl.startsWith("parse:")) {
                String parseRedirect = playUrl.substring(6);
                for (ParseBean pb : ApiConfig.get().getParseBeanList()) {
                    if (pb.getName().equals(parseRedirect)) {
                        parseBean = pb;
                        break;
                    }
                }
            }
            if (parseBean == null) {
                parseBean = new ParseBean();
                parseBean.setType(0);
                parseBean.setUrl(playUrl);
            }
        }
        doParse(parseBean);
    }

    JSONObject jsonParse(String input, String json) throws JSONException {
        JSONObject jsonPlayData = new JSONObject(json);
        String url;
        if (jsonPlayData.has("data")) {
            url = jsonPlayData.getJSONObject("data").getString("url");
        } else {
            url = jsonPlayData.getString("url");
        }
        if (url.startsWith("//")) {
            url = "http:" + url;
        }
        if (!url.startsWith("http")) {
            return null;
        }
        JSONObject headers = new JSONObject();
        String ua = jsonPlayData.optString("user-agent", "");
        if (ua.trim().length() > 0) {
            headers.put("User-Agent", " " + ua);
        }
        String referer = jsonPlayData.optString("referer", "");
        if (referer.trim().length() > 0) {
            headers.put("Referer", " " + referer);
        }
        JSONObject taskResult = new JSONObject();
        taskResult.put("header", headers);
        taskResult.put("url", url);
        return taskResult;
    }

    void stopParse() {
        sourceViewModel.cancelPlay();
        mHandler.removeMessages(100);
        stopLoadWebView(false);
        OkGo.getInstance().cancelTag("json_jx:" + playSessionId);
        OkGo.getInstance().cancelTag("m3u8-1:" + playSessionId);
        OkGo.getInstance().cancelTag("m3u8-2:" + playSessionId);
        SuperParse.stopJsonJx(parserRequestId);
        parserRequestId = null;
        if (parseThreadPool != null) {
            try {
                parseThreadPool.shutdownNow();
                parseThreadPool = null;
            } catch (Throwable th) {
                th.printStackTrace();
            }
        }
    }

    ExecutorService parseThreadPool;

    private String encodeUrl(String url) {
        try {
            return URLEncoder.encode(url, "UTF-8");
        } catch (Exception e) {
            return url;
        }
    }

    private void doParse(ParseBean pb) {
        stopParse();
        final String parseSessionId = playSessionId;
        final String parseSourceUrl = webUrl;
        initParseLoadFound();
        if (pb.getType() == 4) {
            parseMix(pb,true);
        }else if (pb.getType() == 0) {
            setTip("正在嗅探播放地址", true, false);
            mHandler.removeMessages(100);
            mHandler.sendEmptyMessageDelayed(100, 20 * 1000);
            if (pb.getExt() != null) {
                // 解析ext
                try {
                    HashMap<String, String> reqHeaders = new HashMap<>();
                    JSONObject jsonObject = new JSONObject(pb.getExt());
                    if (jsonObject.has("header")) {
                        JSONObject headerJson = jsonObject.optJSONObject("header");
                        Iterator<String> keys = headerJson.keys();
                        while (keys.hasNext()) {
                            String key = keys.next();
                            if (key.equalsIgnoreCase("user-agent")) {
                                webUserAgent = headerJson.getString(key).trim();
                            } else {
                                reqHeaders.put(key, headerJson.optString(key, ""));
                            }
                        }
                        if (reqHeaders.size() > 0) webHeaderMap = reqHeaders;
                    }
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
            loadWebView(pb.getUrl() + webUrl);
        } else if (pb.getType() == 1) { // json 解析
            setTip("正在解析播放地址", true, false);
            // 解析ext
            HttpHeaders reqHeaders = new HttpHeaders();
            try {
                JSONObject jsonObject = new JSONObject(pb.getExt());
                if (jsonObject.has("header")) {
                    JSONObject headerJson = jsonObject.optJSONObject("header");
                    Iterator<String> keys = headerJson.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        reqHeaders.put(key, headerJson.optString(key, ""));
                    }
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
            OkGo.<String>get(pb.getUrl() + encodeUrl(webUrl))
                    .tag("json_jx:" + parseSessionId)
                    .headers(reqHeaders)
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            if (!isPlaybackActive(parseSessionId)) return;
                            String json = response.body();
                            try {
                                JSONObject rs = jsonParse(parseSourceUrl, json);
                                HashMap<String, String> headers = null;
                                if (rs.has("header")) {
                                    try {
                                        JSONObject hds = rs.getJSONObject("header");
                                        Iterator<String> keys = hds.keys();
                                        while (keys.hasNext()) {
                                            String key = keys.next();
                                            if (headers == null) {
                                                headers = new HashMap<>();
                                            }
                                            headers.put(key, hds.getString(key));
                                        }
                                    } catch (Throwable th) {

                                    }
                                }
                                playUrl(parseSessionId, rs.getString("url"), headers);
                            } catch (Throwable e) {
                                e.printStackTrace();
                                errorWithRetry("解析错误", false);
//                                setTip("解析错误", false, true);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            if (isPlaybackActive(parseSessionId)) errorWithRetry("解析错误", false);
//                            setTip("解析错误", false, true);
                        }
                    });
        } else if (pb.getType() == 2) { // json 扩展
            setTip("正在解析播放地址", true, false);
            parseThreadPool = AppExecutors.newParsePool("play-activity-json-ext");
            LinkedHashMap<String, String> jxs = new LinkedHashMap<>();
            for (ParseBean p : ApiConfig.get().getParseBeanList()) {
                if (p.getType() == 1) {
                    jxs.put(p.getName(), p.mixUrl());
                }
            }
            parseThreadPool.execute(new Runnable() {
                @Override
                public void run() {
                    if (!isPlaybackActive(parseSessionId)) return;
                    JSONObject rs = ApiConfig.get().jsonExt(pb.getUrl(), jxs, parseSourceUrl);
                    if (!isPlaybackActive(parseSessionId)) return;
                    if (rs == null || !rs.has("url") || rs.optString("url").isEmpty()) {
//                        errorWithRetry("解析错误", false);//没有url重试也没有重新获取
                        setTip("解析错误", false, true);
                    } else {
                        HashMap<String, String> headers = null;
                        if (rs.has("header")) {
                            try {
                                JSONObject hds = rs.getJSONObject("header");
                                Iterator<String> keys = hds.keys();
                                while (keys.hasNext()) {
                                    String key = keys.next();
                                    if (headers == null) {
                                        headers = new HashMap<>();
                                    }
                                    headers.put(key, hds.getString(key));
                                }
                            } catch (Throwable error) {
                                PlaybackTrace.error(parseSessionId, "PARSER_HEADERS", error);
                            }
                        }
                        if (rs.has("jxFrom")) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (isPlaybackActive(parseSessionId)) {
                                        Toast.makeText(mContext, "解析来自:" + rs.optString("jxFrom"), Toast.LENGTH_SHORT).show();
                                    }
                                }
                            });
                        }
                        boolean parseWV = rs.optInt("parse", 0) == 1;
                        if (parseWV) {
                            String wvUrl = DefaultConfig.checkReplaceProxy(rs.optString("url", ""));
                            loadUrl(parseSessionId, wvUrl);
                        } else {
                            playUrl(parseSessionId, rs.optString("url", ""), headers);
                        }
                    }
                }
            });
        } else if (pb.getType() == 3) { // json 聚合
            parseMix(pb,false);
        }
    }
    private void parseMix(ParseBean pb,boolean isSuper){
        final String parseSessionId = playSessionId;
        final String sourceUrl = webUrl;
        final String sourceFlag = parseFlag;
        setTip("正在解析播放地址", true, false);
        final ExecutorService executor = AppExecutors.newParsePool("play-activity-mix");
        parseThreadPool = executor;
        LinkedHashMap<String, HashMap<String, String>> jxs = new LinkedHashMap<>();
        String extendName = "";
        for (ParseBean p : ApiConfig.get().getParseBeanList()) {
            HashMap<String, String> data = new HashMap<String, String>();
            data.put("url", p.getUrl());
            if (p.getUrl().equals(pb.getUrl())) extendName = p.getName();
            data.put("type", p.getType() + "");
            data.put("ext", p.getExt());
            jxs.put(p.getName(), data);
        }
        final String finalExtendName = extendName;
        executor.execute(new Runnable() {
            @Override public void run() {
                if (!isPlaybackActive(parseSessionId)) return;
                if (isSuper) {
                    JSONObject rs = SuperParse.parse(jxs, sourceFlag + "123", sourceUrl);
                    final String superRequestId = rs.optString(SuperParse.REQUEST_ID_KEY, null);
                    if (!isPlaybackActive(parseSessionId)) {
                        SuperParse.stopJsonJx(superRequestId);
                        return;
                    }
                    parserRequestId = superRequestId;
                    if (!rs.has("url") || rs.optString("url").isEmpty()) {
                        setTip("解析错误", false, true);
                    } else if (rs.optInt("parse", 0) == 1) {
                        if (rs.has("ua")) webUserAgent = rs.optString("ua").trim();
                        setTip("超级解析中", true, false);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (!isPlaybackActive(parseSessionId)) return;
                                String mixParseUrl = DefaultConfig.checkReplaceProxy(rs.optString("url", ""));
                                stopLoadWebView(parseSessionId, false);
                                mHandler.removeMessages(100);
                                mHandler.sendEmptyMessageDelayed(100, 20 * 1000);
                                loadWebView(parseSessionId, mixParseUrl);
                            }
                        });
                        executor.execute(new Runnable() {
                            @Override public void run() {
                                if (!isPlaybackActive(parseSessionId)) return;
                                JSONObject res = SuperParse.doJsonJx(superRequestId, sourceUrl);
                                rsJsonJx(parseSessionId, res, true);
                            }
                        });
                    } else {
                        rsJsonJx(parseSessionId, rs, false);
                    }
                } else {
                    JSONObject rs = ApiConfig.get().jsonExtMix(sourceFlag + "111", pb.getUrl(), finalExtendName, jxs, sourceUrl);
                    if (!isPlaybackActive(parseSessionId)) return;
                    if (rs == null || !rs.has("url") || rs.optString("url").isEmpty()) {
                        setTip("解析错误", false, true);
                    } else if (rs.optInt("parse", 0) == 1) {
                        if (rs.has("ua")) webUserAgent = rs.optString("ua").trim();
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (!isPlaybackActive(parseSessionId)) return;
                                String mixParseUrl = DefaultConfig.checkReplaceProxy(rs.optString("url", ""));
                                stopParse();
                                setTip("正在嗅探播放地址", true, false);
                                mHandler.removeMessages(100);
                                mHandler.sendEmptyMessageDelayed(100, 20 * 1000);
                                loadWebView(parseSessionId, mixParseUrl);
                            }
                        });
                    } else {
                        rsJsonJx(parseSessionId, rs, false);
                    }
                }
            }
        });
    }

    private void rsJsonJx(String expectedSessionId, JSONObject rs, boolean isSuper) {
        if (!isPlaybackActive(expectedSessionId) || rs == null) return;
        if (isSuper) {
            if (!rs.has("url")) return;
            stopLoadWebView(expectedSessionId, false);
        }
        HashMap<String, String> headers = null;
        if (rs.has("header")) {
            try {
                JSONObject hds = rs.getJSONObject("header");
                Iterator<String> keys = hds.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    if (headers == null) headers = new HashMap<>();
                    headers.put(key, hds.getString(key));
                }
            } catch (Throwable error) {
                PlaybackTrace.error(expectedSessionId, "PARSER_HEADERS", error);
            }
        }
        if (rs.has("jxFrom")) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (isPlaybackActive(expectedSessionId)) {
                        Toast.makeText(mContext, "解析来自:" + rs.optString("jxFrom"), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
        playUrl(expectedSessionId, rs.optString("url", ""), headers);
    }

    // webview
    private XWalkView mXwalkWebView;
    private XWalkWebClient mX5WebClient;
    private WebView mSysWebView;
    private SysWebClient mSysWebClient;
    private final Map<String, Boolean> loadedUrls = new HashMap<>();
    private LinkedList<String> loadFoundVideoUrls = new LinkedList<>();
    private HashMap<String, HashMap<String, String>> loadFoundVideoUrlsHeader = new HashMap<>();
    private final AtomicInteger loadFoundCount = new AtomicInteger(0);

    void loadWebView(String url) {
        loadWebView(playSessionId, url);
    }

    void loadWebView(String expectedSessionId, String url) {
        if (!isPlaybackActive(expectedSessionId)) return;
        if (mSysWebView == null && mXwalkWebView == null) {
            boolean useSystemWebView = Hawk.get(HawkConfig.PARSE_WEBVIEW, true);
            if (!useSystemWebView) {
                XWalkUtils.tryUseXWalk(mContext, new XWalkUtils.XWalkState() {
                    @Override
                    public void success() {
                        if (!isPlaybackActive(expectedSessionId)) return;
                        initWebView(!sourceBean.getClickSelector().isEmpty());
                        loadUrl(expectedSessionId, url);
                    }

                    @Override
                    public void fail() {
                        if (!isPlaybackActive(expectedSessionId)) return;
                        Toast.makeText(mContext, "XWalkView不兼容，已替换为系统自带WebView", Toast.LENGTH_SHORT).show();
                        initWebView(true);
                        loadUrl(expectedSessionId, url);
                    }

                    @Override
                    public void ignore() {
                        if (!isPlaybackActive(expectedSessionId)) return;
                        Toast.makeText(mContext, "XWalkView运行组件未下载，已替换为系统自带WebView", Toast.LENGTH_SHORT).show();
                        initWebView(true);
                        loadUrl(expectedSessionId, url);
                    }
                });
            } else {
                initWebView(true);
                loadUrl(expectedSessionId, url);
            }
        } else {
            loadUrl(expectedSessionId, url);
        }
    }

    void initWebView(boolean useSystemWebView) {
        if (useSystemWebView) {
            mSysWebView = new MyWebView(mContext);
            configWebViewSys(mSysWebView);
        } else {
            mXwalkWebView = new MyXWalkView(mContext);
            configWebViewX5(mXwalkWebView);
        }
    }

    void loadUrl(String url) {
        loadUrl(playSessionId, url);
    }

    void loadUrl(String expectedSessionId, String url) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isPlaybackActive(expectedSessionId)) return;
                if (mXwalkWebView != null) {
                    mXwalkWebView.stopLoading();
                    if (webUserAgent != null) {
                        mXwalkWebView.getSettings().setUserAgentString(webUserAgent);
                    }
                    mX5WebClient = new XWalkWebClient(mXwalkWebView, expectedSessionId);
                    mXwalkWebView.setResourceClient(mX5WebClient);
                    //mXwalkWebView.clearCache(true);
                    if (webHeaderMap != null) {
                        mXwalkWebView.loadUrl(url, webHeaderMap);
                    } else {
                        mXwalkWebView.loadUrl(url);
                    }
                }
                if (mSysWebView != null) {
                    mSysWebView.stopLoading();
                    if (webUserAgent != null) {
                        mSysWebView.getSettings().setUserAgentString(webUserAgent);
                    }
                    mSysWebClient = new SysWebClient(expectedSessionId);
                    mSysWebView.setWebViewClient(mSysWebClient);
                    //mSysWebView.clearCache(true);
                    if (webHeaderMap != null) {
                        mSysWebView.loadUrl(url, webHeaderMap);
                    } else {
                        mSysWebView.loadUrl(url);
                    }
                }
            }
        });
    }

    void stopLoadWebView(boolean destroy) {
        stopLoadWebView(playSessionId, destroy);
    }

    void stopLoadWebView(String expectedSessionId, boolean destroy) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!TextUtils.equals(expectedSessionId, playSessionId)) return;
                if (mXwalkWebView != null) {
                    mXwalkWebView.stopLoading();
                    mXwalkWebView.loadUrl("about:blank");
                    if (destroy) {
//                        mXwalkWebView.clearCache(true);
                        mXwalkWebView.removeAllViews();
                        mXwalkWebView.onDestroy();
                        mXwalkWebView = null;
                    }
                }
                if (mSysWebView != null) {
                    mSysWebView.stopLoading();
                    mSysWebView.loadUrl("about:blank");
                    if (destroy) {
//                        mSysWebView.clearCache(true);
                        mSysWebView.removeAllViews();
                        mSysWebView.destroy();
                        mSysWebView = null;
                    }
                }
            }
        });
    }

    boolean checkVideoFormat(String url) {
        if (url.contains("url=http") || url.contains(".html")) {
            return false;
        }
        try {
            if (sourceBean.getType() == 3) {
                Spider sp = ApiConfig.get().getCSP(sourceBean);
                if (sp != null && sp.manualVideoCheck())
                    return sp.isVideoFormat(url);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return VideoParseRuler.checkIsVideoForParse(webUrl, url);
    }

    class MyWebView extends WebView {
        public MyWebView(@NonNull Context context) {
            super(context);
        }

        @Override
        public void setOverScrollMode(int mode) {
            super.setOverScrollMode(mode);
            if (mContext instanceof Activity)
                AutoSize.autoConvertDensityOfCustomAdapt((Activity) mContext, PlayActivity.this);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return false;
        }
    }

    class MyXWalkView extends XWalkView {
        public MyXWalkView(Context context) {
            super(context);
        }

        @Override
        public void setOverScrollMode(int mode) {
            super.setOverScrollMode(mode);
            if (mContext instanceof Activity)
                AutoSize.autoConvertDensityOfCustomAdapt((Activity) mContext, PlayActivity.this);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return false;
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configWebViewSys(WebView webView) {
        if (webView == null) {
            return;
        }
        ViewGroup.LayoutParams layoutParams = Hawk.get(HawkConfig.DEBUG_OPEN, false)
                ? new ViewGroup.LayoutParams(800, 400) :
                new ViewGroup.LayoutParams(1, 1);
        webView.setFocusable(false);
        webView.setFocusableInTouchMode(false);
        webView.clearFocus();
        webView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        addContentView(webView, layoutParams);
        /* 添加webView配置 */
        final WebSettings settings = webView.getSettings();
        settings.setNeedInitialFocus(false);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setDatabaseEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            settings.setMediaPlaybackRequiresUserGesture(false);
        }
        settings.setBlockNetworkImage(!Hawk.get(HawkConfig.DEBUG_OPEN, false));
        settings.setUseWideViewPort(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setSupportZoom(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
//        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        /* 添加webView配置 */
        //设置编码
        settings.setDefaultTextEncodingName("utf-8");
        settings.setUserAgentString(webView.getSettings().getUserAgentString());
        // settings.setUserAgentString(ANDROID_UA);

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                return false;
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, JsPromptResult result) {
                return true;
            }
        });
        mSysWebClient = new SysWebClient(playSessionId);
        webView.setWebViewClient(mSysWebClient);
        webView.setBackgroundColor(Color.BLACK);
    }

    private class SysWebClient extends WebViewClient {
        private final String sessionId;

        SysWebClient(String sessionId) {
            this.sessionId = sessionId;
        }

        @Override
        public void onReceivedSslError(WebView webView, SslErrorHandler sslErrorHandler, SslError sslError) {
            sslErrorHandler.proceed();
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return false;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return false;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            super.onPageStarted(view, url, favicon);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (!isPlaybackActive(sessionId) || view != mSysWebView) return;
            super.onPageFinished(view,url);
            LOG.i("echo-onPageFinished url:" + url);
            if(!url.equals("about:blank")){
                mController.evaluateScript(sourceBean,url,view,null);
            }
            mHandler.sendEmptyMessage(200);
        }

        WebResourceResponse checkIsVideo(String url, HashMap<String, String> headers) {
            if (!isPlaybackActive(sessionId)) return null;
            if (url.endsWith("/favicon.ico")) {
                if (url.startsWith("http://127.0.0.1")) {
                    return new WebResourceResponse("image/x-icon", "UTF-8", null);
                }
                return null;
            }

            boolean isFilter = VideoParseRuler.isFilter(webUrl, url);
            if (isFilter) {
                LOG.i("shouldInterceptLoadRequest filter:" + url);
                return null;
            }

            boolean ad;
            if (!loadedUrls.containsKey(url)) {
                ad = AdBlocker.isAd(url);
                loadedUrls.put(url, ad);
            } else {
                ad = loadedUrls.get(url);
            }

            if (!ad) {
                if (yxdm(url, headers)) return null;
                if (checkVideoFormat(url)) {
                    loadFoundVideoUrls.add(url);
                    loadFoundVideoUrlsHeader.put(url, headers);
                    LOG.i("loadFoundVideoUrl:" + url);
                    if (loadFoundCount.incrementAndGet() == 1) {
                        url = loadFoundVideoUrls.poll();
                        mHandler.removeMessages(100);
                        String cookie = CookieManager.getInstance().getCookie(url);
                        if (!TextUtils.isEmpty(cookie))
                            headers.put("Cookie", " " + cookie);//携带cookie
                        playUrl(sessionId, url, headers);
                        SuperParse.stopJsonJx(parserRequestId);
                        stopLoadWebView(sessionId, false);
                    }
                }
            }

            return ad || loadFoundCount.get() > 0 ?
                    AdBlocker.createEmptyResource() :
                    null;
        }

        @Nullable
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
            return null;
        }

        @Nullable
        @Override
        @TargetApi(Build.VERSION_CODES.LOLLIPOP)
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            LOG.i("shouldInterceptRequest url:" + url);
            HashMap<String, String> webHeaders = new HashMap<>();
            Map<String, String> hds = request.getRequestHeaders();
            if (hds != null && hds.keySet().size() > 0) {
                for (String k : hds.keySet()) {
                    if (k.equalsIgnoreCase("user-agent")
                            || k.equalsIgnoreCase("referer")
                            || k.equalsIgnoreCase("origin")) {
                        webHeaders.put(k, " " + hds.get(k));
                    }
                }
            }
            return checkIsVideo(url, webHeaders);
        }

        @Override
        public void onLoadResource(WebView webView, String url) {
            super.onLoadResource(webView, url);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configWebViewX5(XWalkView webView) {
        if (webView == null) {
            return;
        }
        ViewGroup.LayoutParams layoutParams = Hawk.get(HawkConfig.DEBUG_OPEN, false)
                ? new ViewGroup.LayoutParams(800, 400) :
                new ViewGroup.LayoutParams(1, 1);
        webView.setFocusable(false);
        webView.setFocusableInTouchMode(false);
        webView.clearFocus();
        webView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        addContentView(webView, layoutParams);
        /* 添加webView配置 */
        final XWalkSettings settings = webView.getSettings();
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setDatabaseEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);

        settings.setBlockNetworkImage(!Hawk.get(HawkConfig.DEBUG_OPEN, false));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            settings.setMediaPlaybackRequiresUserGesture(false);
        }
        settings.setUseWideViewPort(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setSupportZoom(false);
//        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        // settings.setUserAgentString(ANDROID_UA);

        webView.setBackgroundColor(Color.BLACK);
        webView.setUIClient(new XWalkUIClient(webView) {
            @Override
            public boolean onConsoleMessage(XWalkView view, String message, int lineNumber, String sourceId, ConsoleMessageType messageType) {
                return false;
            }

            @Override
            public boolean onJsAlert(XWalkView view, String url, String message, XWalkJavascriptResult result) {
                return true;
            }

            @Override
            public boolean onJsConfirm(XWalkView view, String url, String message, XWalkJavascriptResult result) {
                return true;
            }

            @Override
            public boolean onJsPrompt(XWalkView view, String url, String message, String defaultValue, XWalkJavascriptResult result) {
                return true;
            }
        });
        mX5WebClient = new XWalkWebClient(webView, playSessionId);
        webView.setResourceClient(mX5WebClient);
    }

    private class XWalkWebClient extends XWalkResourceClient {
        private final String sessionId;

        public XWalkWebClient(XWalkView view, String sessionId) {
            super(view);
            this.sessionId = sessionId;
        }

        @Override
        public void onDocumentLoadedInFrame(XWalkView view, long frameId) {
            super.onDocumentLoadedInFrame(view, frameId);
        }

        @Override
        public void onLoadStarted(XWalkView view, String url) {
            super.onLoadStarted(view, url);
        }

        @Override
        public void onLoadFinished(XWalkView view, String url) {
            if (!isPlaybackActive(sessionId) || view != mXwalkWebView) return;
            super.onLoadFinished(view, url);
            LOG.i("echo-onPageFinished url:" + url);
            if(!url.equals("about:blank")){
                mController.evaluateScript(sourceBean,url,null,view);
            }
        }

        @Override
        public void onProgressChanged(XWalkView view, int progressInPercent) {
            super.onProgressChanged(view, progressInPercent);
        }

        @Override
        public XWalkWebResourceResponse shouldInterceptLoadRequest(XWalkView view, XWalkWebResourceRequest request) {
            if (!isPlaybackActive(sessionId) || view != mXwalkWebView) return null;
            String url = request.getUrl().toString();
            LOG.i("shouldInterceptLoadRequest url:" + url);
            // suppress favicon requests as we don't display them anywhere
            if (url.endsWith("/favicon.ico")) {
                if (url.startsWith("http://127.0.0.1")) {
                    return createXWalkWebResourceResponse("image/x-icon", "UTF-8", null);
                }
                return null;
            }

            boolean isFilter = VideoParseRuler.isFilter(webUrl, url);
            if (isFilter) {
                LOG.i("shouldInterceptLoadRequest filter:" + url);
                return null;
            }

            boolean ad;
            if (!loadedUrls.containsKey(url)) {
                ad = AdBlocker.isAd(url);
                loadedUrls.put(url, ad);
            } else {
                ad = loadedUrls.get(url);
            }
            if (!ad) {
                if (checkVideoFormat(url)) {
                    HashMap<String, String> webHeaders = new HashMap<>();
                    Map<String, String> hds = request.getRequestHeaders();
                    if (hds != null && hds.keySet().size() > 0) {
                        for (String k : hds.keySet()) {
                            if (k.equalsIgnoreCase("user-agent")
                                    || k.equalsIgnoreCase("referer")
                                    || k.equalsIgnoreCase("origin")) {
                                webHeaders.put(k, " " + hds.get(k));
                            }
                        }
                    }
                    loadFoundVideoUrls.add(url);
                    loadFoundVideoUrlsHeader.put(url, webHeaders);
                    LOG.i("loadFoundVideoUrl:" + url);
                    if (loadFoundCount.incrementAndGet() == 1) {
                        mHandler.removeMessages(100);
                        url = loadFoundVideoUrls.poll();
                        String cookie = CookieManager.getInstance().getCookie(url);
                        if (!TextUtils.isEmpty(cookie))
                            webHeaders.put("Cookie", " " + cookie);//携带cookie
                        playUrl(sessionId, url, webHeaders);
                        SuperParse.stopJsonJx(parserRequestId);
                        stopLoadWebView(sessionId, false);
                    }
                }
            }
            return ad || loadFoundCount.get() > 0 ?
                    createXWalkWebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream("".getBytes())) :
                    null;
        }

        @Override
        public boolean shouldOverrideUrlLoading(XWalkView view, String s) {
            return false;
        }

        @Override
        public void onReceivedSslError(XWalkView view, ValueCallback<Boolean> callback, SslError error) {
            callback.onReceiveValue(true);
        }
    }

}
