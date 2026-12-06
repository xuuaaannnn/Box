package com.github.tvbox.osc.ui.activity;

import android.app.Activity;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.text.TextUtils;
import android.util.Rational;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.CacheManager;
import com.github.tvbox.osc.event.PlaybackFirstFrameEvent;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.player.session.MediaResolveCoordinator;
import com.github.tvbox.osc.player.session.PlaybackSessionCoordinator;
import com.github.tvbox.osc.player.session.TrackAndSubtitleCoordinator;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.server.RemoteServer;
import com.github.tvbox.osc.util.FeatureFlags;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.HawkUtils;
import com.github.tvbox.osc.util.M3U8;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.core.playback.PlaybackGeneration;
import com.github.tvbox.osc.core.player.PlaybackOrigin;
import com.github.tvbox.osc.util.PlaybackResourceGuard;
import com.github.tvbox.osc.util.PlaybackTrace;
import com.github.tvbox.osc.util.PlaybackWatchdog;
import com.github.tvbox.osc.util.thunder.Jianpian;
import com.github.tvbox.osc.util.thunder.Thunder;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.orhanobut.hawk.Hawk;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import me.jessyan.autosize.internal.CustomAdapt;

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

    private PlaybackSessionCoordinator sessionCoordinator;
    private TrackAndSubtitleCoordinator trackCoordinator;
    private MediaResolveCoordinator resolveCoordinator;

    private PlaybackSessionCoordinator coordinator() {
        if (sessionCoordinator == null) {
            sessionCoordinator = new PlaybackSessionCoordinator(PLAYBACK_OWNER, new PlaybackSessionCoordinator.Host() {
                @Override public Context context() { return PlayActivity.this; }
                @Override public Activity activity() { return PlayActivity.this; }
                @Override public VodInfo vodInfo() { return mVodInfo; }
                @Override public String sourceKey() { return sourceKey; }
                @Override public JSONObject playerConfig() { return mVodPlayerCfg; }
                @Override public String progressKey() { return progressKey; }
                @Override public long videoDuration() { return videoDuration; }
                @Override public HashMap<String, String> lastPlaybackHeaders() { return lastPlaybackHeaders; }
                @Override public String activeSessionId() { return playSessionId; }
                @Override public boolean isSessionActive(String expectedSessionId) { return isPlaybackActive(expectedSessionId); }
                @Override public void onPlayReadyUrl(String expectedSessionId, String url, HashMap<String, String> headers) {
                    startPlayUrl(expectedSessionId, url, headers);
                }
                @Override public void onPlayEpisodeOrLineChanged() { play(false); }
                @Override public void onReplayCurrent() { play(false); }
                @Override public void onSwitchPlayerKernel() { switchPlayer(); }
                @Override public boolean hasSniffedCandidate() { return resolver().hasSniffedCandidate(); }
                @Override public void onDrainSniffedCandidate() { resolver().drainNextSniffedCandidate(); }
                @Override public void onTip(String msg, boolean loading, boolean err) { setTip(msg, loading, err); }
                @Override public void onToast(String msg) {
                    runOnUiThread(() -> Toast.makeText(mContext, msg, Toast.LENGTH_SHORT).show());
                }
            });
        }
        return sessionCoordinator;
    }

    private MediaResolveCoordinator resolver() {
        if (resolveCoordinator == null) {
            resolveCoordinator = new MediaResolveCoordinator("play-activity", new MediaResolveCoordinator.Host() {
                @Override public Context context() { return mContext; }
                @Override public Activity activity() { return PlayActivity.this; }
                @Override public CustomAdapt customAdapt() { return PlayActivity.this; }
                @Override public Handler handler() { return mHandler; }
                @Override public VodController controller() { return mController; }
                @Override public SourceBean sourceBean() { return sourceBean; }
                @Override public String activeSessionId() { return playSessionId; }
                @Override public boolean isSessionActive(String expectedSessionId) { return isPlaybackActive(expectedSessionId); }
                @Override public boolean isHostAlive() { return !isFinishing() && !isDestroyed(); }
                @Override public void onCancelUpstreamFetch() {
                    if (sourceViewModel != null) sourceViewModel.cancelPlay();
                    if (sessionCoordinator != null) sessionCoordinator.cancelM3u8Fetch(playSessionId);
                }
                @Override public void onResolvedPlayUrl(String expectedSessionId, String url, HashMap<String, String> headers) {
                    playUrl(expectedSessionId, url, headers);
                }
                @Override public void onResolvedSegmentedUrls(String expectedSessionId, List<String> urls, HashMap<String, String> headers) {
                    videoSegmentationURL.clear();
                    videoSegmentationURL.addAll(urls);
                    startPlayUrl(expectedSessionId, urls.get(0), headers);
                }
                @Override public void onParseError(String message, boolean finish) { errorWithRetry(message, finish); }
                @Override public void onTip(String msg, boolean loading, boolean err) { setTip(msg, loading, err); }
                @Override public void onToast(String msg) {
                    runOnUiThread(() -> Toast.makeText(mContext, msg, Toast.LENGTH_SHORT).show());
                }
            });
        }
        return resolveCoordinator;
    }

    private TrackAndSubtitleCoordinator tracks() {
        if (trackCoordinator == null) {
            trackCoordinator = new TrackAndSubtitleCoordinator("play-activity", new TrackAndSubtitleCoordinator.Host() {
                @Override public Context context() { return mContext; }
                @Override public Activity activity() { return PlayActivity.this; }
                @Override public MyVideoView videoView() { return mVideoView; }
                @Override public VodController controller() { return mController; }
                @Override public VodInfo vodInfo() { return mVodInfo; }
                @Override public String activeSessionId() { return playSessionId; }
                @Override public boolean isHostAlive() { return !isFinishing() && !isDestroyed(); }
                @Override public boolean isInPictureInPictureMode() {
                    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && PlayActivity.this.isInPictureInPictureMode();
                }
            });
        }
        return trackCoordinator;
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_play;
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_SUBTITLE_SIZE_CHANGE) {
            tracks().setSubtitleTextSize((int) event.obj);
        }
        if (event.type == RefreshEvent.TYPE_SET_DANMU_SETTINGS) {
            tracks().applyDanmuSettings((Boolean) event.obj);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onPlaybackFirstFrame(PlaybackFirstFrameEvent event) {
        if (event == null || !TextUtils.equals(event.sessionId, playSessionId)) return;
        tracks().prepareDanmuAfterFirstFrame();
    }

    @Override
    protected void init() {
        EventBus.getDefault().register(this);
        initView();
        initViewModel();
        initData();
        tracks().attachDanmuView(findViewById(R.id.danmaku));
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
            int[] size = mVideoView.getVideoSize();
            int height = (size != null && size.length >= 2) ? size[1] : 0;
            coordinator().onFirstFrameRendered(height);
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
        mVideoView.setProgressManager(coordinator().createProgressManager());
        mController.setListener(new VodController.VodControlListener() {

            @Override
            public void showDanmuSetting() {
                tracks().showDanmuSetting();
            }

            @Override
            public void selectEpisode() {
                coordinator().openEpisodePicker();
            }

            @Override
            public void selectPlayLine() {
                coordinator().openPlayLinePicker();
            }

            @Override
            public void onPlaybackProgressTick(int positionMs, int durationMs) {
                coordinator().onProgressTick(mVideoView, positionMs, durationMs);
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
                coordinator().resetRetryCounter();
                resolver().doParse(pb);
            }

            @Override
            public void updatePlayerCfg() {
                mVodInfo.playerCfg = mVodPlayerCfg.toString();
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, mVodPlayerCfg));
            }

            @Override
            public void replay(boolean replay) {
                coordinator().resetRetryCounter();
                play(replay);
            }

            @Override
            public void errReplay() {
                errorWithRetry("视频播放出错", false);
            }

            @Override
            public void selectSubtitle() {
                tracks().openSubtitleDialog();
            }

            @Override
            public void selectAudioTrack() {
                tracks().openAudioTrackPicker();
            }

            @Override
            public void openVideo() {
                openMyVideo();
            }

            @Override
            public void prepared() {
                PlaybackTrace.event(playSessionId, "PLAYER_PREPARED", "origin=" + playbackOrigin);
                tracks().bindSubtitlesOnPrepared(playSubtitle, subtitleCacheKey);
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
        coordinator().onPlaybackFailure();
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
        coordinator().prepareAndPlayUrl(expectedSessionId, generation, url, upstreamHeaders);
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
                        extPlay = false;
                        if (coordinator().dispatchExternalPlayerIfConfigured(expectedSessionId, url, playSubtitle, finalHeaders)) {
                            extPlay = true;
                            return;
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
                    playSubtitle = TrackAndSubtitleCoordinator.extractSubtitleUrl(info);
                    subtitleCacheKey = info.optString("subtKey", null);
                    String playUrl = info.optString("playUrl", "");
                    String msg = info.optString("msg", "");
                    if (!msg.isEmpty()) {
                        Toast.makeText(PlayActivity.this, msg, Toast.LENGTH_SHORT).show();
                    }
                    String flag = info.optString("flag");
                    String url = info.getString("url");
                    String danmaku = info.optString("danmaku");
                    MediaResolveCoordinator.ParsedHeaders parsed = MediaResolveCoordinator.parsePlayHeaders(info, url);
                    HashMap<String, String> headers = parsed.headers;
                    resolver().setWebHeaders(parsed.userAgent, headers);
                    if (parse || jx) {
                        boolean userJxList = (playUrl.isEmpty() && ApiConfig.get().getVipParseFlags().contains(flag)) || jx;
                        resolver().initParse(flag, userJxList, playUrl, url);
                    } else {
                        mController.showParse(false);
                        playUrl(resultSessionId, playUrl + url, headers);
                    }
                    tracks().bindDanmuForEpisode(danmaku);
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
        if (resolveCoordinator != null) {
            resolveCoordinator.shutdown();
            resolveCoordinator = null;
        } else {
            if (sourceViewModel != null) sourceViewModel.cancelPlay();
            if (sessionCoordinator != null) sessionCoordinator.cancelM3u8Fetch(playSessionId);
        }
        if (sessionCoordinator != null) {
            sessionCoordinator.shutdown();
            sessionCoordinator = null;
        }
        if (trackCoordinator != null) {
            trackCoordinator.shutdown();
            trackCoordinator = null;
        }
        super.onDestroy();
        EventBus.getDefault().unregister(this);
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

    boolean autoRetry() {
        return coordinator().executeAutoRetry();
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

    private boolean isPlaybackActive(String expectedSessionId) {
        return expectedSessionId != null && expectedSessionId.equals(playSessionId)
                && RemoteServer.playbackGeneration(PLAYBACK_OWNER, expectedSessionId) != null;
    }

    public void play(boolean reset) {
        coordinator().onPlayStarted();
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

        resolver().resetSniffedCandidates();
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
    void stopParse() {
        if (resolveCoordinator != null) {
            resolveCoordinator.stopParse();
        } else {
            if (sourceViewModel != null) sourceViewModel.cancelPlay();
            if (sessionCoordinator != null) sessionCoordinator.cancelM3u8Fetch(playSessionId);
        }
    }
}
