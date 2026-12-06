package com.github.tvbox.osc.player.session;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.text.TextUtils;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.lifecycle.Observer;

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.CacheManager;
import com.github.tvbox.osc.core.playback.PlaybackGeneration;
import com.github.tvbox.osc.core.playback.VodEpisodeNavigator;
import com.github.tvbox.osc.core.player.PlaybackOrigin;
import com.github.tvbox.osc.event.PlaybackFirstFrameEvent;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.server.RemoteServer;
import com.github.tvbox.osc.util.FeatureFlags;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.HawkUtils;
import com.github.tvbox.osc.util.M3U8;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.PlaybackResourceGuard;
import com.github.tvbox.osc.util.PlaybackTrace;
import com.github.tvbox.osc.util.PlaybackWatchdog;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.util.thunder.Jianpian;
import com.github.tvbox.osc.util.thunder.Thunder;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.orhanobut.hawk.Hawk;

import org.greenrobot.eventbus.EventBus;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import master.flame.danmaku.ui.widget.DanmakuView;
import me.jessyan.autosize.internal.CustomAdapt;

/**
 * Single unified VOD playback engine shared by PlayActivity (fullscreen) and PlayFragment (detail preview).
 * Coordinates session lifecycle, SourceViewModel play result dispatch, M3U8 purification/proxying,
 * media parsing/sniffing, tracks/subtitles/danmaku, watchdog recovery, and episode navigation.
 */
public final class VodPlaybackEngine {
    public interface Host {
        String ownerTag();
        Context context();
        Activity activity();
        CustomAdapt customAdapt();
        boolean isHostAlive();
        boolean isInPictureInPictureMode();
        boolean stopThunderHardOnDestroy();
        void onFatalPlaybackError(String err);
        void onPlaylistExhausted(boolean inProgress);
        void onExternalPlayChanged(boolean extPlay);
    }

    private final Host host;
    private final String ownerTag;
    private final Handler handler;

    private MyVideoView videoView;
    private TextView playLoadTip;
    private ImageView playLoadErr;
    private ProgressBar playLoading;
    private VodController controller;
    private SourceViewModel sourceViewModel;
    private PlaybackWatchdog playbackWatchdog;

    private PlaybackSessionCoordinator sessionCoordinator;
    private TrackAndSubtitleCoordinator trackCoordinator;
    private MediaResolveCoordinator resolveCoordinator;

    private VodInfo vodInfo;
    private JSONObject vodPlayerCfg;
    private String sourceKey;
    private SourceBean sourceBean;

    private volatile String playSessionId;
    private String pendingTraceSessionId;
    private volatile PlaybackGeneration playbackGeneration;
    private volatile String playbackOrigin = "unknown";
    private HashMap<String, String> lastPlaybackHeaders;
    private String lastPlayUrl;
    private String videoURL;
    private long videoDuration = -1;
    private final List<String> videoSegmentationURL = new ArrayList<>();
    private String playSubtitle;
    private String subtitleCacheKey;
    private String progressKey;
    private boolean extPlay = false;

    public VodPlaybackEngine(Host host) {
        this.host = host;
        this.ownerTag = host.ownerTag();
        this.handler = new Handler(Looper.getMainLooper(), new Handler.Callback() {
            @Override
            public boolean handleMessage(@NonNull Message msg) {
                if (msg.what == 100) {
                    stopParse();
                    errorWithRetry("嗅探错误", false);
                } else if (msg.what == 200) {
                    if (handler.hasMessages(100)) {
                        setTip("加载完成，嗅探视频中", true, false);
                    }
                } else if (msg.what == 300) {
                    setTip((String) msg.obj, false, true);
                }
                return false;
            }
        });
    }

    public void attachViews(MyVideoView videoView, TextView playLoadTip, ProgressBar playLoading,
                            ImageView playLoadErr, DanmakuView danmuView, SourceViewModel sourceViewModel) {
        this.videoView = videoView;
        this.playLoadTip = playLoadTip;
        this.playLoading = playLoading;
        this.playLoadErr = playLoadErr;
        this.sourceViewModel = sourceViewModel;

        this.playbackWatchdog = new PlaybackWatchdog(handler, new PlaybackWatchdog.PlayerProvider() {
            @Override
            public MyVideoView get() {
                return VodPlaybackEngine.this.videoView;
            }
        }, new PlaybackWatchdog.Callback() {
            @Override
            public void recover(String reason, long position, int playState, long tcpSpeed) {
                recoverPlayback(reason, position, playState, tcpSpeed);
            }

            @Override
            public void giveUp(String reason, long position, int playState, long tcpSpeed) {
                PlaybackTrace.event(playSessionId, "RECOVER_GIVEUP",
                        "reason=" + reason + " state=" + playState + " position=" + position + " speed=" + tcpSpeed);
                errorWithRetry("播放持续卡顿，请重试或切换线路", false);
            }
        });

        videoView.setRenderedFirstFrameListener(() -> {
            if (playbackWatchdog != null) playbackWatchdog.onRenderedFirstFrame();
            int[] size = videoView.getVideoSize();
            int height = (size != null && size.length >= 2) ? size[1] : 0;
            coordinator().onFirstFrameRendered(height);
        });
        videoView.setAudioPlaybackStartedListener(() -> {
            if (playbackWatchdog != null) playbackWatchdog.onAudioPlaybackStarted();
        });

        Context ctx = host.context();
        this.controller = new VodController(ctx);
        this.controller.setCanChangePosition(true);
        this.controller.setEnableInNormal(true);
        this.controller.setGestureEnabled(true);
        videoView.setProgressManager(coordinator().createProgressManager());
        this.controller.setListener(createControlListener());
        videoView.setVideoController(this.controller);
        videoView.setmHandler(this.handler);

        if (danmuView != null) {
            tracks().attachDanmuView(danmuView);
        }
        if (sourceViewModel != null) {
            sourceViewModel.playResult.observeForever(playResultObserver);
        }
    }

    public void loadFromBundle(Bundle bundle) {
        if (bundle == null) return;
        this.vodInfo = (VodInfo) bundle.getSerializable("VodInfo");
        this.sourceKey = bundle.getString("sourceKey");
        this.pendingTraceSessionId = bundle.getString("playbackTraceSessionId");
        this.sourceBean = ApiConfig.get().getSource(sourceKey);
        initPlayerCfg();
        play(false);
    }

    public VodController controller() { return controller; }
    public MyVideoView videoView() { return videoView; }
    public boolean isExternalPlay() { return extPlay; }
    public String activeSessionId() { return playSessionId; }

    public void handleRefreshEvent(RefreshEvent event) {
        if (event == null) return;
        if (event.type == RefreshEvent.TYPE_SUBTITLE_SIZE_CHANGE) {
            tracks().setSubtitleTextSize((int) event.obj);
        } else if (event.type == RefreshEvent.TYPE_SET_DANMU_SETTINGS) {
            tracks().applyDanmuSettings((Boolean) event.obj);
        }
    }

    public void handleFirstFrameEvent(PlaybackFirstFrameEvent event) {
        if (event == null || !TextUtils.equals(event.sessionId, playSessionId)) return;
        tracks().prepareDanmuAfterFirstFrame();
    }

    public void onResume(boolean updateProgressTopAlpha) {
        PlaybackTrace.event(playSessionId, "RESUME");
        if (playbackWatchdog != null) playbackWatchdog.resume();
        if (videoView != null) {
            if (updateProgressTopAlpha && controller != null && controller.mProgressTop != null) {
                controller.mProgressTop.setAlpha(1);
            }
            videoView.resume();
        }
    }

    public void onPause(boolean updateProgressTopAlpha) {
        PlaybackTrace.event(playSessionId, "PAUSE");
        if (playbackWatchdog != null) playbackWatchdog.pause();
        if (videoView != null) {
            if (updateProgressTopAlpha && controller != null && controller.mProgressTop != null) {
                controller.mProgressTop.setAlpha(0);
            }
            videoView.pause();
        }
    }

    public void onHiddenChanged(boolean hidden) {
        if (hidden) {
            PlaybackTrace.event(playSessionId, "PAUSE", "reason=hidden");
            if (playbackWatchdog != null) playbackWatchdog.pause();
            if (videoView != null) videoView.pause();
        } else {
            PlaybackTrace.event(playSessionId, "RESUME", "reason=visible");
            if (playbackWatchdog != null) playbackWatchdog.resume();
            if (videoView != null) videoView.resume();
        }
    }

    public void releaseForPipClose() {
        PlaybackTrace.event(playSessionId, "RELEASE", "reason=pip-close");
        if (playbackWatchdog != null) playbackWatchdog.stop("pip-close");
        PlaybackResourceGuard.leavePlayback(playSessionId, "pip-close");
        RemoteServer.removeM3u8Session(playbackGeneration);
        if (videoView != null) {
            videoView.release();
        }
    }

    public void setPlayTitleVisible(boolean show) {
        if (controller == null) return;
        if (show) {
            String title = "";
            if (vodInfo != null && vodInfo.seriesMap != null) {
                List<VodInfo.VodSeries> list = vodInfo.seriesMap.get(vodInfo.playFlag);
                int idx = vodInfo.getplayIndex();
                if (list != null && idx >= 0 && idx < list.size() && list.get(idx) != null) {
                    title = vodInfo.name + " " + list.get(idx).name;
                }
            }
            controller.setTitle(title);
        } else {
            controller.setTitle("");
        }
    }

    public void destroy(String releaseReason) {
        handler.removeCallbacksAndMessages(null);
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
        if (sourceViewModel != null) {
            sourceViewModel.playResult.removeObserver(playResultObserver);
        }
        if (videoView != null) {
            PlaybackTrace.event(playSessionId, "RELEASE", "reason=" + releaseReason);
            if (playbackWatchdog != null) playbackWatchdog.stop(releaseReason);
            PlaybackResourceGuard.leavePlayback(playSessionId, releaseReason);
            RemoteServer.removeM3u8Session(playbackGeneration);
            videoView.release();
            videoView = null;
        }
        RemoteServer.removeM3u8Session(playbackGeneration);
        if (FeatureFlags.isThunderEnabled()) {
            Thunder.stop(host.stopThunderHardOnDestroy());
            Jianpian.finish();
        }
        App.getInstance().setDashData(null);
    }

    public void playNext(boolean inProgress) {
        int total = seriesSize();
        VodEpisodeNavigator.StepResult step = vodInfo == null
                ? new VodEpisodeNavigator.StepResult(false, 0, 0)
                : VodEpisodeNavigator.stepNext(vodInfo.playGroup, vodInfo.playIndex, vodInfo.playGroupCount, total);
        if (!step.moved) {
            showToast(VodEpisodeNavigator.boundaryMessage(true, vodInfo != null && vodInfo.reverseSort));
            host.onPlaylistExhausted(inProgress);
            return;
        }
        vodInfo.playGroup = step.playGroup;
        vodInfo.playIndex = step.playIndex;
        play(false);
    }

    public void playPrevious() {
        int total = seriesSize();
        VodEpisodeNavigator.StepResult step = vodInfo == null
                ? new VodEpisodeNavigator.StepResult(false, 0, 0)
                : VodEpisodeNavigator.stepPrevious(vodInfo.playGroup, vodInfo.playIndex, vodInfo.playGroupCount, total);
        if (!step.moved) {
            showToast(VodEpisodeNavigator.boundaryMessage(false, vodInfo != null && vodInfo.reverseSort));
            return;
        }
        vodInfo.playGroup = step.playGroup;
        vodInfo.playIndex = step.playIndex;
        play(false);
    }

    public void play(boolean reset) {
        if (vodInfo == null || vodInfo.seriesMap == null) return;
        List<VodInfo.VodSeries> list = vodInfo.seriesMap.get(vodInfo.playFlag);
        int idx = vodInfo.getplayIndex();
        if (list == null || idx < 0 || idx >= list.size()) return;
        VodInfo.VodSeries vs = list.get(idx);
        if (vs == null) return;

        coordinator().onPlayStarted();
        String previousPlaySessionId = playSessionId;
        stopParse();
        RemoteServer.removeM3u8Session(playbackGeneration);
        String requestedTraceSessionId = pendingTraceSessionId;
        pendingTraceSessionId = null;
        playSessionId = PlaybackTrace.begin(requestedTraceSessionId, sourceKey, vodInfo.playFlag, vs.url);
        playbackGeneration = RemoteServer.activatePlayback(ownerTag, playSessionId);
        PlaybackResourceGuard.switchPlayback(previousPlaySessionId, playSessionId, sourceKey);
        if (playbackWatchdog != null) playbackWatchdog.stop("new-play");
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, idx));
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH_NOTIFY, vodInfo.name + "&&" + vs.name));

        String playTitleInfo = vodInfo.name + " : " + vs.name;
        setTip("正在获取播放信息", true, false);
        if (controller != null) controller.setTitle(playTitleInfo);
        RemoteServer.vodName = vodInfo.name;
        RemoteServer.artist = vs.name;

        resolver().resetSniffedCandidates();
        if (videoView != null) {
            PlaybackTrace.event(playSessionId, "RELEASE", "reason=replay");
            videoView.release();
        }
        subtitleCacheKey = vodInfo.sourceKey + "-" + vodInfo.id + "-" + vodInfo.playFlag + "-" + idx + "-" + vs.name + "-subt";
        progressKey = vodInfo.sourceKey + vodInfo.id + vodInfo.playFlag + idx;
        if (reset) {
            CacheManager.delete(MD5.string2MD5(progressKey), 0);
            CacheManager.delete(MD5.string2MD5(subtitleCacheKey), "");
        }

        if (vs.url != null && vs.url.startsWith("tvbox-drive://")) {
            progressKey = vs.url.replace("tvbox-drive://", "");
            initPlayerDrive();
            if (controller != null) controller.showParse(false);
            HashMap<String, String> headers = extractDriveHeaders(vodInfo.playerCfg);
            playUrl(playSessionId, progressKey, headers);
            return;
        }
        if (FeatureFlags.isThunderEnabled() && Jianpian.isJpUrl(vs.url)) {
            if (controller != null) controller.showParse(false);
            String decoded = vs.url.startsWith("tvbox-xg:")
                    ? Jianpian.JPUrlDec(vs.url.substring(9))
                    : Jianpian.JPUrlDec(vs.url);
            playUrl(playSessionId, decoded, null);
            return;
        }
        final String thunderSessionId = playSessionId;
        if (FeatureFlags.isThunderEnabled() && Thunder.play(vs.url, new Thunder.ThunderCallback() {
            @Override
            public void status(int code, String info) {
                if (!isPlaybackActive(thunderSessionId)) return;
                setTip(info, code >= 0, code < 0);
            }

            @Override
            public void list(Map<Integer, String> urlMap) {
            }

            @Override
            public void play(String url) {
                playUrl(thunderSessionId, url, null);
            }
        })) {
            if (controller != null) controller.showParse(false);
            return;
        }
        PlaybackTrace.event(playSessionId, "SOURCE_PLAY_START", "url=" + PlaybackTrace.type(vs.url));
        if (sourceViewModel != null) {
            sourceViewModel.getPlay(sourceKey, vodInfo.playFlag, progressKey, vs.url, subtitleCacheKey, playSessionId);
        }
    }

    public void stopParse() {
        if (resolveCoordinator != null) {
            resolveCoordinator.stopParse();
        } else {
            if (sourceViewModel != null) sourceViewModel.cancelPlay();
            if (sessionCoordinator != null) sessionCoordinator.cancelM3u8Fetch(playSessionId);
        }
    }

    private PlaybackSessionCoordinator coordinator() {
        if (sessionCoordinator == null) {
            sessionCoordinator = new PlaybackSessionCoordinator(ownerTag, new PlaybackSessionCoordinator.Host() {
                @Override public Context context() { return host.context(); }
                @Override public Activity activity() { return host.activity(); }
                @Override public VodInfo vodInfo() { return vodInfo; }
                @Override public String sourceKey() { return sourceKey; }
                @Override public JSONObject playerConfig() { return vodPlayerCfg; }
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
                @Override public void onToast(String msg) { showToast(msg); }
            });
        }
        return sessionCoordinator;
    }

    private MediaResolveCoordinator resolver() {
        if (resolveCoordinator == null) {
            resolveCoordinator = new MediaResolveCoordinator("play-" + ownerTag, new MediaResolveCoordinator.Host() {
                @Override public Context context() { return host.context(); }
                @Override public Activity activity() { return host.activity(); }
                @Override public CustomAdapt customAdapt() { return host.customAdapt(); }
                @Override public Handler handler() { return handler; }
                @Override public VodController controller() { return controller; }
                @Override public SourceBean sourceBean() { return sourceBean; }
                @Override public String activeSessionId() { return playSessionId; }
                @Override public boolean isSessionActive(String expectedSessionId) { return isPlaybackActive(expectedSessionId); }
                @Override public boolean isHostAlive() { return host.isHostAlive(); }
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
                @Override public void onToast(String msg) { showToast(msg); }
            });
        }
        return resolveCoordinator;
    }

    private TrackAndSubtitleCoordinator tracks() {
        if (trackCoordinator == null) {
            trackCoordinator = new TrackAndSubtitleCoordinator("play-" + ownerTag, new TrackAndSubtitleCoordinator.Host() {
                @Override public Context context() { return host.context(); }
                @Override public Activity activity() { return host.activity(); }
                @Override public MyVideoView videoView() { return videoView; }
                @Override public VodController controller() { return controller; }
                @Override public VodInfo vodInfo() { return vodInfo; }
                @Override public String activeSessionId() { return playSessionId; }
                @Override public boolean isHostAlive() { return host.isHostAlive(); }
                @Override public boolean isInPictureInPictureMode() { return host.isInPictureInPictureMode(); }
            });
        }
        return trackCoordinator;
    }

    private VodController.VodControlListener createControlListener() {
        return new VodController.VodControlListener() {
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
                coordinator().onProgressTick(videoView, positionMs, durationMs);
            }

            @Override
            public void playNext(boolean rmProgress) {
                String nextSeg = VodEpisodeNavigator.nextSegmentUrl(videoSegmentationURL, videoURL);
                if (nextSeg != null && videoView != null) {
                    videoView.setPlayFromZeroPositionOnce(true);
                    startPlayUrl(playSessionId, nextSeg, new HashMap<>());
                    return;
                }
                String preProgressKey = progressKey;
                VodPlaybackEngine.this.playNext(rmProgress);
                if (rmProgress && preProgressKey != null) {
                    CacheManager.delete(MD5.string2MD5(preProgressKey), 0);
                }
            }

            @Override
            public void playPre() {
                String prevSeg = VodEpisodeNavigator.previousSegmentUrl(videoSegmentationURL, videoURL);
                if (prevSeg != null && videoView != null) {
                    videoView.setPlayFromZeroPositionOnce(true);
                    startPlayUrl(playSessionId, prevSeg, new HashMap<>());
                    return;
                }
                VodPlaybackEngine.this.playPrevious();
            }

            @Override
            public void changeParse(ParseBean pb) {
                coordinator().resetRetryCounter();
                resolver().doParse(pb);
            }

            @Override
            public void updatePlayerCfg() {
                if (vodInfo != null && vodPlayerCfg != null) {
                    vodInfo.playerCfg = vodPlayerCfg.toString();
                    EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, vodPlayerCfg));
                }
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
                openExternalVideo();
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
        };
    }

    private final Observer<JSONObject> playResultObserver = new Observer<JSONObject>() {
        @Override
        public void onChanged(JSONObject info) {
            if (info == null) return;
            final String resultSessionId = info.optString(SourceViewModel.PLAY_SESSION_KEY, "");
            if (!isPlaybackActive(resultSessionId)) return;
            if (info.has(SourceViewModel.PLAY_ERROR_KEY)) {
                PlaybackTrace.event(resultSessionId, "SOURCE_PLAY_RESULT",
                        "ok=false error=" + info.optString(SourceViewModel.PLAY_ERROR_KEY));
                errorWithRetry("获取播放信息错误", true);
                return;
            }
            PlaybackTrace.event(resultSessionId, "SOURCE_PLAY_RESULT",
                    "ok=true parse=" + info.optString("parse", "") + " url=" + PlaybackTrace.type(info.optString("url", "")));
            try {
                progressKey = info.optString("proKey", null);
                boolean parse = "1".equals(info.optString("parse", "1"));
                boolean jx = "1".equals(info.optString("jx", "0"));
                playSubtitle = TrackAndSubtitleCoordinator.extractSubtitleUrl(info);
                subtitleCacheKey = info.optString("subtKey", null);
                String playUrlPrefix = info.optString("playUrl", "");
                String msg = info.optString("msg", "");
                if (!msg.isEmpty()) {
                    showToast(msg);
                }
                String flag = info.optString("flag");
                String url = info.getString("url");
                String danmaku = info.optString("danmaku");
                MediaResolveCoordinator.ParsedHeaders parsed = MediaResolveCoordinator.parsePlayHeaders(info, url);
                HashMap<String, String> headers = parsed.headers;
                resolver().setWebHeaders(parsed.userAgent, headers);
                if (parse || jx) {
                    boolean userJxList = (playUrlPrefix.isEmpty() && ApiConfig.get().getVipParseFlags().contains(flag)) || jx;
                    resolver().initParse(flag, userJxList, playUrlPrefix, url);
                } else {
                    if (controller != null) controller.showParse(false);
                    playUrl(resultSessionId, playUrlPrefix + url, headers);
                }
                tracks().bindDanmuForEpisode(danmaku);
            } catch (Throwable th) {
                PlaybackTrace.error(resultSessionId, "SOURCE_PLAY_RESULT", th);
                errorWithRetry("获取播放信息错误", true);
            }
        }
    };

    private boolean isPlaybackActive(String expectedSessionId) {
        return host.isHostAlive()
                && expectedSessionId != null
                && expectedSessionId.equals(playSessionId)
                && RemoteServer.playbackGeneration(ownerTag, expectedSessionId) != null;
    }

    private void playUrl(String expectedSessionId, String url, HashMap<String, String> headers) {
        final PlaybackGeneration generation = RemoteServer.playbackGeneration(ownerTag, expectedSessionId);
        if (generation == null || !expectedSessionId.equals(playSessionId)) return;
        final HashMap<String, String> upstreamHeaders = headers == null ? null : new HashMap<>(headers);
        PlaybackTrace.event(expectedSessionId, "PLAY_URL",
                "url=" + PlaybackTrace.type(url) + " headers=" + (headers == null ? 0 : headers.size()));
        lastPlaybackHeaders = upstreamHeaders == null ? null : new HashMap<>(upstreamHeaders);
        lastPlayUrl = url;
        coordinator().prepareAndPlayUrl(expectedSessionId, generation, url, upstreamHeaders);
    }

    private void startPlayUrl(String expectedSessionId, String url, HashMap<String, String> headers) {
        final PlaybackGeneration generation = RemoteServer.playbackGeneration(ownerTag, expectedSessionId);
        if (generation == null || !expectedSessionId.equals(playSessionId)) return;
        final HashMap<String, String> finalHeaders = headers == null ? null : new HashMap<>(headers);
        final boolean forceExo = VodEpisodeNavigator.isDashUrl(url);
        final String traceOrigin = forceExo ? "exo" : PlaybackOrigin.forPlayerType(
                vodPlayerCfg == null ? -1 : vodPlayerCfg.optInt("pl", -1));
        PlaybackTrace.event(expectedSessionId, "PLAYER_SET_SOURCE",
                "origin=" + traceOrigin + " url=" + PlaybackTrace.type(url) + " headers=" + (headers == null ? 0 : headers.size()));
        lastPlaybackHeaders = finalHeaders == null ? null : new HashMap<>(finalHeaders);
        final String finalUrl = url;
        runOnHostUi(() -> {
            if (!isPlaybackActive(expectedSessionId) || !RemoteServer.isPlaybackActive(generation)) return;
            playbackOrigin = traceOrigin;
            stopParse();
            if (!isPlaybackActive(expectedSessionId) || videoView == null) return;
            PlaybackTrace.event(expectedSessionId, "RELEASE", "reason=set-source");
            videoView.release();
            if (finalUrl == null) return;
            String playTarget = finalUrl;
            videoURL = playTarget;
            setExternalPlay(false);
            if (coordinator().dispatchExternalPlayerIfConfigured(expectedSessionId, playTarget, playSubtitle, finalHeaders)) {
                setExternalPlay(true);
                return;
            }
            hideTip();
            if (VodEpisodeNavigator.isDataUriDash(playTarget)) {
                PlayerHelper.updateCfg(videoView, vodPlayerCfg, 2);
                String[] parts = playTarget.split("base64,", 2);
                if (parts.length > 1) {
                    App.getInstance().setDashData(parts[1]);
                }
                playTarget = ControlManager.get().getAddress(true) + "dash/proxy.mpd";
            } else if (VodEpisodeNavigator.isDashUrl(playTarget)) {
                PlayerHelper.updateCfg(videoView, vodPlayerCfg, 2);
            } else {
                PlayerHelper.updateCfg(videoView, vodPlayerCfg);
            }
            videoView.setProgressKey(progressKey);
            if (!isPlaybackActive(expectedSessionId)) return;
            if (finalHeaders != null) {
                videoView.setUrl(playTarget, finalHeaders);
            } else {
                videoView.setUrl(playTarget);
            }
            videoView.start();
            PlaybackTrace.event(expectedSessionId, "PLAYER_START", "origin=" + traceOrigin);
            if (playbackWatchdog != null) playbackWatchdog.start(expectedSessionId, playTarget, traceOrigin);
            if (controller != null) controller.resetSpeed();
        });
    }

    private void recoverPlayback(String reason, long position, int playState, long tcpSpeed) {
        if (TextUtils.isEmpty(videoURL) || videoView == null || !host.isHostAlive()) return;
        if (position > 0 && !TextUtils.isEmpty(progressKey)) {
            CacheManager.save(MD5.string2MD5(progressKey), position);
        }
        PlaybackTrace.event(playSessionId, "RECOVER_PLAYBACK",
                "reason=" + reason + " state=" + playState + " position=" + position + " speed=" + tcpSpeed);
        setTip("播放卡住，正在恢复", true, false);
        HashMap<String, String> headers = lastPlaybackHeaders == null ? null : new HashMap<>(lastPlaybackHeaders);
        if (VodEpisodeNavigator.shouldRecoverViaRemoteM3u8(lastPlayUrl, M3U8.isM3u8Like(lastPlayUrl))) {
            playUrl(playSessionId, lastPlayUrl, headers);
            return;
        }
        startPlayUrl(playSessionId, videoURL, headers);
    }

    private void errorWithRetry(String err, boolean finish) {
        coordinator().onPlaybackFailure();
        if (!coordinator().executeAutoRetry()) {
            runOnHostUi(() -> {
                if (finish) {
                    showToast(err);
                    host.onFatalPlaybackError(err);
                } else {
                    setTip(err, false, true);
                }
            });
        }
    }

    private void switchPlayer() {
        if (vodPlayerCfg == null || vodInfo == null) return;
        try {
            int playerType = vodPlayerCfg.getInt("pl") == 1 ? 2 : 1;
            vodPlayerCfg.put("pl", playerType);
            if (controller != null) controller.setPlayerConfig(vodPlayerCfg);
            vodInfo.playerCfg = vodPlayerCfg.toString();
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, vodPlayerCfg));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void initPlayerCfg() {
        try {
            vodPlayerCfg = vodInfo == null || vodInfo.playerCfg == null
                    ? new JSONObject()
                    : new JSONObject(vodInfo.playerCfg);
        } catch (Throwable th) {
            vodPlayerCfg = new JSONObject();
        }
        try {
            if (!vodPlayerCfg.has("pl")) {
                int playType = Hawk.get(HawkConfig.PLAY_TYPE, 1);
                boolean preferSourceCfg = HawkUtils.getVodPlayerPreferredConfigurationFile();
                int sourcePlayerType = sourceBean == null ? -1 : sourceBean.getPlayerType();
                if (preferSourceCfg && sourcePlayerType != -1) {
                    playType = sourcePlayerType;
                }
                vodPlayerCfg.put("pl", playType);
            }
            populateDefaultPlayerCfg(vodPlayerCfg);
        } catch (Throwable ignored) {
            // Default JSON keys are best-effort.
        }
        if (controller != null) controller.setPlayerConfig(vodPlayerCfg);
    }

    private void initPlayerDrive() {
        if (vodPlayerCfg == null) vodPlayerCfg = new JSONObject();
        try {
            if (!vodPlayerCfg.has("pl")) {
                vodPlayerCfg.put("pl", Hawk.get(HawkConfig.PLAY_TYPE, 1));
            }
            populateDefaultPlayerCfg(vodPlayerCfg);
        } catch (Throwable ignored) {
            // Default JSON keys are best-effort.
        }
        if (controller != null) controller.setPlayerConfig(vodPlayerCfg);
    }

    private static void populateDefaultPlayerCfg(JSONObject cfg) throws Exception {
        if (!cfg.has("pr")) cfg.put("pr", Hawk.get(HawkConfig.PLAY_RENDER, 0));
        if (!cfg.has("ijk")) cfg.put("ijk", Hawk.get(HawkConfig.IJK_CODEC, ""));
        if (!cfg.has("sc")) cfg.put("sc", Hawk.get(HawkConfig.PLAY_SCALE, 0));
        if (!cfg.has("sp")) cfg.put("sp", 1.0f);
        if (!cfg.has("st")) cfg.put("st", 0);
        if (!cfg.has("et")) cfg.put("et", 0);
    }

    private static HashMap<String, String> extractDriveHeaders(String playerCfgRaw) {
        if (playerCfgRaw == null || playerCfgRaw.isEmpty()) return null;
        try {
            JsonObject playerConfig = JsonParser.parseString(playerCfgRaw).getAsJsonObject();
            if (!playerConfig.has("headers")) return null;
            HashMap<String, String> headers = new HashMap<>();
            for (JsonElement headerEl : playerConfig.getAsJsonArray("headers")) {
                JsonObject headerJson = headerEl.getAsJsonObject();
                headers.put(headerJson.get("name").getAsString(), headerJson.get("value").getAsString());
            }
            return headers;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void openExternalVideo() {
        Activity activity = host.activity();
        if (activity == null || videoURL == null) return;
        Intent i = new Intent();
        i.addCategory(Intent.CATEGORY_DEFAULT);
        i.setAction(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.parse(videoURL), "video/*");
        activity.startActivity(Intent.createChooser(i, "Open Video with ..."));
    }

    private void setTip(String msg, boolean loading, boolean err) {
        runOnHostUi(() -> {
            if (playLoadTip != null) {
                playLoadTip.setText(msg);
                playLoadTip.setVisibility(View.VISIBLE);
            }
            if (playLoading != null) playLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
            if (playLoadErr != null) playLoadErr.setVisibility(err ? View.VISIBLE : View.GONE);
        });
    }

    private void hideTip() {
        if (playLoadTip != null) playLoadTip.setVisibility(View.GONE);
        if (playLoading != null) playLoading.setVisibility(View.GONE);
        if (playLoadErr != null) playLoadErr.setVisibility(View.GONE);
    }

    private void setExternalPlay(boolean value) {
        this.extPlay = value;
        host.onExternalPlayChanged(value);
    }

    private int seriesSize() {
        if (vodInfo == null || vodInfo.seriesMap == null) return 0;
        List<VodInfo.VodSeries> list = vodInfo.seriesMap.get(vodInfo.playFlag);
        return list == null ? 0 : list.size();
    }

    private void showToast(String msg) {
        runOnHostUi(() -> {
            Context ctx = host.context();
            if (ctx != null) {
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void runOnHostUi(Runnable task) {
        Activity activity = host.activity();
        if (activity == null || !host.isHostAlive()) return;
        activity.runOnUiThread(task);
    }
}
