package com.github.tvbox.osc.player.session;

import android.app.Activity;
import android.content.Context;
import android.os.SystemClock;

import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.core.history.EpisodeKey;
import com.github.tvbox.osc.core.history.RouteProgressResolver;
import com.github.tvbox.osc.core.history.WorkKey;
import com.github.tvbox.osc.core.playback.BoundedPreparationQueue;
import com.github.tvbox.osc.core.playback.M3u8EvidenceFilter;
import com.github.tvbox.osc.core.playback.PlaybackGeneration;
import com.github.tvbox.osc.core.playback.PlaybackSessionState;
import com.github.tvbox.osc.core.playback.PreparedPlaylist;
import com.github.tvbox.osc.player.MyVideoView;
import com.github.tvbox.osc.player.core.MediaPlayerAdapter;
import com.github.tvbox.osc.player.core.PlaybackState;
import com.github.tvbox.osc.player.core.ProgressStore;
import com.github.tvbox.osc.player.thirdparty.Kodi;
import com.github.tvbox.osc.player.thirdparty.MXPlayer;
import com.github.tvbox.osc.player.thirdparty.ReexPlayer;
import com.github.tvbox.osc.server.RemoteServer;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.util.M3U8;
import com.github.tvbox.osc.util.PlaybackAssistant;
import com.github.tvbox.osc.util.PlaybackTrace;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.util.SourceHealthManager;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.HttpHeaders;
import com.lzy.okgo.model.Response;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Unified playback session coordinator shared by PlayActivity and PlayFragment.
 * Eliminates duplicated M3U8 fetch/purify/proxy preparation, external player dispatch,
 * progress persistence, continuity triggers (90s preload / 10s up-next / 95% rollover),
 * SwitchBudget auto-failover, and episode/line picker orchestration.
 */
public final class PlaybackSessionCoordinator {
    public interface Host {
        Context context();
        Activity activity();
        PlaybackUiPort uiPort();
        VodInfo vodInfo();
        String sourceKey();
        JSONObject playerConfig();
        String progressKey();
        long videoDuration();
        HashMap<String, String> lastPlaybackHeaders();
        String activeSessionId();
        boolean isSessionActive(String expectedSessionId);
        void onPlayReadyUrl(String expectedSessionId, String url, HashMap<String, String> headers);
        void onPlayEpisodeOrLineChanged();
        void onReplayCurrent();
        void onSwitchPlayerKernel();
        boolean hasSniffedCandidate();
        void onDrainSniffedCandidate();
        void onTip(String msg, boolean loading, boolean err);
        void onToast(String msg);
    }

    private final String ownerTag;
    private final Host host;
    private final PlaybackSessionState state = new PlaybackSessionState();
    private volatile BoundedPreparationQueue m3u8PrepQueue;

    public PlaybackSessionCoordinator(String ownerTag, Host host) {
        this.ownerTag = ownerTag;
        this.host = host;
    }

    public PlaybackSessionState state() {
        return state;
    }

    public void onPlayStarted() {
        state.onPlayStarted(SystemClock.elapsedRealtime());
    }

    public void resetRetryCounter() {
        state.resetRetryCounter();
    }

    public void onFirstFrameRendered(int videoHeight) {
        double ttff = state.onFirstFrameRendered(SystemClock.elapsedRealtime());
        String sourceKey = host.sourceKey();
        VodInfo vod = host.vodInfo();
        if (ttff >= 0.0d && sourceKey != null) {
            String workKey = vod == null ? null : WorkKey.of(vod.name, sourceKey, vod.id);
            SourceHealthManager.recordSuccess(sourceKey, workKey, ttff, videoHeight);
        }
    }

    public void onPlaybackFailure() {
        String sourceKey = host.sourceKey();
        VodInfo vod = host.vodInfo();
        if (sourceKey != null) {
            String workKey = vod == null ? null : WorkKey.of(vod.name, sourceKey, vod.id);
            SourceHealthManager.recordFailure(sourceKey, workKey);
        }
    }

    public void openEpisodePicker() {
        VodInfo vod = host.vodInfo();
        PlaybackUiPort uiPort = host.uiPort();
        if (uiPort == null) return;
        uiPort.showEpisodeDialog(host.context(), vod, absoluteIndex -> {
            state.onManualEpisodeOrLineChange();
            PlaybackAssistant.applyEpisodeIndex(vod, absoluteIndex);
            host.onPlayEpisodeOrLineChanged();
        });
    }

    public void openPlayLinePicker() {
        VodInfo vod = host.vodInfo();
        PlaybackUiPort uiPort = host.uiPort();
        if (uiPort == null) return;
        uiPort.showPlayLineDialog(host.context(), vod, (newPlayFlag, matchedIndex) -> {
            state.onManualEpisodeOrLineChange();
            vod.playFlag = newPlayFlag;
            PlaybackAssistant.applyEpisodeIndex(vod, matchedIndex);
            host.onPlayEpisodeOrLineChanged();
        });
    }

    public ProgressStore createProgressStore() {
        return new ProgressStore() {
            @Override
            public void saveProgress(String encodedKey, long progress) {
                if (host.videoDuration() == 0) return;
                EpisodeKey key = resolveEpisodeKey(encodedKey);
                if (key != null) {
                    AppGraph.get().watchHistory().saveEpisodeProgress(key, progress, host.videoDuration());
                }
            }

            @Override
            public long getSavedProgress(String encodedKey) {
                int st = 0;
                JSONObject cfg = host.playerConfig();
                if (cfg != null) {
                    try {
                        st = cfg.getInt("st");
                    } catch (JSONException ignored) {
                        // Missing intro skip defaults to 0s.
                    }
                }
                long skip = st * 1000L;
                EpisodeKey key = resolveEpisodeKey(encodedKey);
                if (key == null) return skip;
                RouteProgressResolver.ResumeDecision decision = AppGraph.get().watchHistory()
                        .resolveResume(key, host.videoDuration(), skip);
                if (decision.mode == RouteProgressResolver.Mode.CROSS_ROUTE_ALIGNED
                        || decision.mode == RouteProgressResolver.Mode.CROSS_ROUTE_PROVISIONAL) {
                    host.onToast("已定位至上次观看进度");
                } else if (decision.mode == RouteProgressResolver.Mode.DURATION_MISMATCH) {
                    host.onToast("线路片长差异较大，从头播放");
                }
                return decision.positionMs;
            }
        };
    }

    private EpisodeKey resolveEpisodeKey(String encodedKey) {
        EpisodeKey decoded = EpisodeKey.decode(encodedKey);
        if (decoded != null) return decoded;
        VodInfo vod = host.vodInfo();
        if (vod == null || vod.id == null) return null;
        String effectiveSource = (vod.sourceKey != null && !vod.sourceKey.isEmpty())
                ? vod.sourceKey : host.sourceKey();
        String workKey = WorkKey.of(vod.name, effectiveSource, vod.id);
        EpisodeKey fallback = new EpisodeKey(workKey, effectiveSource, vod.id, vod.playFlag, vod.getplayIndex());
        return fallback.isValid() ? fallback : null;
    }

    public void onProgressTick(int positionMs, int durationMs) {
        onProgressTick(positionMs, durationMs, -1L, false, false);
    }

    public void onProgressTick(MyVideoView videoView, int positionMs, int durationMs) {
        long bufferedPositionMs = -1L;
        boolean paused = false;
        boolean buffering = false;
        if (videoView != null) {
            MediaPlayerAdapter mediaPlayer = videoView.getMediaPlayer();
            if (mediaPlayer != null) {
                bufferedPositionMs = mediaPlayer.getBufferedPositionMs();
                if (bufferedPositionMs < 0L && durationMs > 0) {
                    bufferedPositionMs = positionMs + 60_000L;
                }
            }
            int playState = videoView.getCurrentPlayState();
            paused = playState == PlaybackState.STATE_PAUSED;
            buffering = playState == PlaybackState.STATE_BUFFERING;
        }
        onProgressTick(positionMs, durationMs, bufferedPositionMs, paused, buffering);
    }

    public void onProgressTick(int positionMs, int durationMs, long bufferedPositionMs,
                               boolean paused, boolean buffering) {
        VodInfo vod = host.vodInfo();
        if (vod == null || vod.seriesMap == null || durationMs <= 0) return;
        long nowMs = SystemClock.elapsedRealtime();
        List<VodInfo.VodSeries> list = vod.seriesMap.get(vod.playFlag);
        boolean hasNext = list != null && vod.getplayIndex() + 1 < list.size();
        JSONObject cfg = host.playerConfig();
        int et = cfg == null ? 0 : cfg.optInt("et", 0);

        PlaybackSessionState.ProgressActions actions = state.onProgressTick(
                nowMs, positionMs, durationMs, et, hasNext);

        if (bufferedPositionMs >= 0L) {
            double bufferAheadSec = Math.max(0.0d, (bufferedPositionMs - positionMs) / 1000.0d);
            boolean hasAlt = PlaybackAssistant.findNextHealthyPlayLine(vod, state.switchBudget(), nowMs) != null;
            if (state.shouldProactivelyFailover(nowMs, positionMs / 1000.0d, bufferAheadSec, paused, buffering, hasAlt)) {
                PlaybackTrace.event(host.activeSessionId(), "BUFFER_PROACTIVE_FAILOVER",
                        "aheadSec=" + (int) bufferAheadSec);
                executeAutoRetry();
                return;
            }
        }

        if (actions.triggerNextPreload) {
            PlaybackAssistant.preloadNextEpisodeAsync(
                    vod, host.sourceKey(), host.lastPlaybackHeaders(),
                    state.preloadCache(), state.preloadCache().currentRevision());
        }
        if (actions.upNextCountdownSec > 0 && hasNext) {
            VodInfo.VodSeries next = list.get(vod.getplayIndex() + 1);
            host.onToast("即将播放下一集：" + (next == null ? "" : next.name));
        }
        if (actions.triggerRollover && hasNext) {
            EpisodeKey curKey = resolveEpisodeKey(host.progressKey());
            if (curKey != null) {
                AppGraph.get().watchHistory().clearEpisodeProgress(curKey);
            }
            String effectiveSource = (vod.sourceKey != null && !vod.sourceKey.isEmpty())
                    ? vod.sourceKey : host.sourceKey();
            String workKey = WorkKey.of(vod.name, effectiveSource, vod.id);
            EpisodeKey nextKey = new EpisodeKey(workKey, effectiveSource, vod.id, vod.playFlag, vod.getplayIndex() + 1);
            AppGraph.get().watchHistory().saveEpisodeProgress(nextKey, 0L, 0L);
        }
    }

    /**
     * Unified retry + SwitchBudget-guarded auto playFlag failover.
     * Returns true if recovery/switch was dispatched, false if exhausted.
     */
    public boolean executeAutoRetry() {
        host.onSwitchPlayerKernel();
        long nowMs = SystemClock.elapsedRealtime();
        VodInfo vod = host.vodInfo();
        String currentFlag = vod == null ? null : vod.playFlag;
        PlaybackSessionState.RetryAction action = state.decideRetry(
                nowMs, host.hasSniffedCandidate(), currentFlag);
        switch (action) {
            case DRAIN_SNIFFED_URL:
                host.onDrainSniffedCandidate();
                return true;
            case RETRY_CURRENT_EPISODE:
                host.onReplayCurrent();
                return true;
            case TRY_NEXT_PLAY_LINE: {
                PlaybackAssistant.LineSwitchCandidate candidate =
                        PlaybackAssistant.findNextHealthyPlayLine(vod, state.switchBudget(), nowMs);
                if (candidate != null && vod != null) {
                    state.recordAutoLineSwitch(nowMs);
                    vod.playFlag = candidate.playFlag;
                    PlaybackAssistant.applyEpisodeIndex(vod, candidate.episodeIndex);
                    host.onToast("当前线路异常，已自动切换至 " + candidate.playFlag);
                    host.onPlayEpisodeOrLineChanged();
                    return true;
                }
                return false;
            }
            case GIVE_UP:
            default:
                return false;
        }
    }

    /**
     * Dispatches external players (MXPlayer=10, ReexPlayer=11, Kodi=12) safely using getplayIndex().
     * Returns true if handled externally, false to proceed with internal player.
     */
    public boolean dispatchExternalPlayerIfConfigured(String expectedSessionId, String url,
                                                      String playSubtitle, HashMap<String, String> headers) {
        JSONObject cfg = host.playerConfig();
        VodInfo vod = host.vodInfo();
        Activity activity = host.activity();
        if (cfg == null || vod == null || activity == null) return false;
        int playerType = cfg.optInt("pl", -1);
        if (playerType < 10) return false;

        PlaybackTrace.event(expectedSessionId, "EXTERNAL_PLAYER", "player=" + playerType);
        List<VodInfo.VodSeries> list = vod.seriesMap == null ? null : vod.seriesMap.get(vod.playFlag);
        int idx = vod.getplayIndex();
        String epName = (list != null && idx >= 0 && idx < list.size() && list.get(idx) != null)
                ? list.get(idx).name : "";
        String playTitle = vod.name + " : " + epName;
        host.onTip("调用外部播放器" + PlayerHelper.getPlayerName(playerType) + "进行播放", true, false);
        boolean callResult = false;
        switch (playerType) {
            case 10:
                callResult = MXPlayer.run(activity, url, playTitle, playSubtitle, headers);
                break;
            case 11:
                callResult = ReexPlayer.run(activity, url, playTitle, playSubtitle, headers);
                break;
            case 12:
                callResult = Kodi.run(activity, url, playTitle, playSubtitle, headers);
                break;
            default:
                break;
        }
        host.onTip("调用外部播放器" + PlayerHelper.getPlayerName(playerType) + (callResult ? "成功" : "失败"),
                callResult, !callResult);
        return true;
    }

    /**
     * Unified HLS fetch -> single-variant forward hop -> bounded read -> 5-tier ad purify ->
     * warm first segment -> local opaque proxy registration pipeline (including recursive sub-playlists).
     */
    public void prepareAndPlayUrl(final String expectedSessionId, final PlaybackGeneration generation,
                                  final String url, final HashMap<String, String> upstreamHeaders) {
        if (generation == null || !host.isSessionActive(expectedSessionId)) return;
        boolean adPurifyOn = AppGraph.get().settings().playback().adPurifyEnabled;
        boolean m3u8Like = url.contains("://127.0.0.1/") || M3U8.isM3u8Like(url);
        boolean dynamicHttpCandidate = !m3u8Like
                && (url.startsWith("http://") || url.startsWith("https://"))
                && !M3U8.isDirectNonHlsMediaUrl(url);
        if ((!m3u8Like && !dynamicHttpCandidate) || !adPurifyOn) {
            host.onPlayReadyUrl(expectedSessionId, url, upstreamHeaders);
            return;
        }
        cancelM3u8Fetch(expectedSessionId);
        final HttpHeaders hheaders = new HttpHeaders();
        if (upstreamHeaders != null) {
            for (Map.Entry<String, String> s : upstreamHeaders.entrySet()) {
                hheaders.put(s.getKey(), s.getValue());
            }
        }
        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_START", "url=" + PlaybackTrace.type(url));
        final long fetchStart = System.currentTimeMillis();
        final boolean probeHeaderFirst = dynamicHttpCandidate;
        OkGo.<FetchedPlaylist>get(url)
                .tag("m3u8-1:" + expectedSessionId)
                .headers(hheaders)
                .execute(new AbsCallback<FetchedPlaylist>() {
                    @Override
                    public void onSuccess(Response<FetchedPlaylist> response) {
                        if (!host.isSessionActive(expectedSessionId)) return;
                        FetchedPlaylist fetched = response.body();
                        String content = fetched == null ? null : fetched.content;
                        String effectiveUrl = (fetched != null && fetched.finalUrl != null && !fetched.finalUrl.isEmpty())
                                ? fetched.finalUrl : url;
                        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_DONE",
                                "bytes=" + (content == null ? -1 : content.length())
                                        + " ms=" + (System.currentTimeMillis() - fetchStart));
                        if (!M3U8.isM3u8Content(content)) {
                            host.onPlayReadyUrl(expectedSessionId, url, upstreamHeaders);
                            return;
                        }
                        String cleanContent = M3U8.stripBomAndLeadingWhitespace(content);
                        String forwardUrl = extractSingleVariantForwardUrl(effectiveUrl, cleanContent);
                        if (forwardUrl.length() == 0) {
                            submitPurifyAndProxy(expectedSessionId, generation, effectiveUrl, cleanContent, upstreamHeaders);
                            return;
                        }
                        fetchForwardHop(expectedSessionId, generation, url, forwardUrl, hheaders, upstreamHeaders);
                    }

                    @Override
                    public FetchedPlaylist convertResponse(okhttp3.Response response) throws Throwable {
                        String body = PlaybackAssistant.readBoundedPlaylistString(
                                response, M3U8.MAX_PURIFY_CHARS, probeHeaderFirst);
                        String finalUrl = response.request() == null ? url : response.request().url().toString();
                        return new FetchedPlaylist(body, finalUrl);
                    }

                    @Override
                    public void onError(Response<FetchedPlaylist> response) {
                        super.onError(response);
                        if (!host.isSessionActive(expectedSessionId)) return;
                        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_FAIL", "");
                        host.onPlayReadyUrl(expectedSessionId, url, upstreamHeaders);
                    }
                });
    }

    public void cancelM3u8Fetch(String sessionId) {
        if (sessionId == null) return;
        OkGo.getInstance().cancelTag("m3u8-1:" + sessionId);
        OkGo.getInstance().cancelTag("m3u8-2:" + sessionId);
    }

    public void shutdown() {
        BoundedPreparationQueue queue = m3u8PrepQueue;
        m3u8PrepQueue = null;
        if (queue != null) queue.close();
    }

    private void fetchForwardHop(final String expectedSessionId, final PlaybackGeneration generation,
                                 final String originalUrl, final String forwardUrl,
                                 final HttpHeaders hheaders, final HashMap<String, String> upstreamHeaders) {
        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_START",
                "url=" + PlaybackTrace.type(forwardUrl) + " hop=forward");
        final long forwardFetchStart = System.currentTimeMillis();
        OkGo.<FetchedPlaylist>get(forwardUrl)
                .tag("m3u8-2:" + expectedSessionId)
                .headers(hheaders)
                .execute(new AbsCallback<FetchedPlaylist>() {
                    @Override
                    public void onSuccess(Response<FetchedPlaylist> response) {
                        if (!host.isSessionActive(expectedSessionId)) return;
                        FetchedPlaylist fetched = response.body();
                        String content = fetched == null ? null : fetched.content;
                        String effectiveUrl = (fetched != null && fetched.finalUrl != null && !fetched.finalUrl.isEmpty())
                                ? fetched.finalUrl : forwardUrl;
                        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_DONE",
                                "bytes=" + (content == null ? -1 : content.length())
                                        + " ms=" + (System.currentTimeMillis() - forwardFetchStart)
                                        + " hop=forward");
                        if (!M3U8.isM3u8Content(content)) {
                            host.onPlayReadyUrl(expectedSessionId, originalUrl, upstreamHeaders);
                            return;
                        }
                        submitPurifyAndProxy(expectedSessionId, generation, effectiveUrl,
                                M3U8.stripBomAndLeadingWhitespace(content), upstreamHeaders);
                    }

                    @Override
                    public FetchedPlaylist convertResponse(okhttp3.Response response) throws Throwable {
                        String body = PlaybackAssistant.readBoundedString(response, M3U8.MAX_PURIFY_CHARS);
                        String finalUrl = response.request() == null ? forwardUrl : response.request().url().toString();
                        return new FetchedPlaylist(body, finalUrl);
                    }

                    @Override
                    public void onError(Response<FetchedPlaylist> response) {
                        super.onError(response);
                        if (!host.isSessionActive(expectedSessionId)) return;
                        PlaybackTrace.event(expectedSessionId, "M3U8_FETCH_FAIL", "hop=forward");
                        host.onPlayReadyUrl(expectedSessionId, originalUrl, upstreamHeaders);
                    }
                });
    }

    private void submitPurifyAndProxy(final String expectedSessionId, final PlaybackGeneration generation,
                                      final String sourceUrl, final String content,
                                      final HashMap<String, String> headers) {
        if (!host.isSessionActive(expectedSessionId)) return;
        int qIdx = sourceUrl.indexOf('?');
        String cleanUrl = qIdx >= 0 ? sourceUrl.substring(0, qIdx) : sourceUrl;
        int lastSlash = cleanUrl.lastIndexOf('/');
        final String baseUrl = lastSlash >= 0 ? cleanUrl.substring(0, lastSlash + 1) : cleanUrl;
        final String currentSourceKey = host.sourceKey();
        final boolean preserveTimeline = M3U8.hasSynchronizedTracks(content);
        if (m3u8PrepQueue == null) {
            m3u8PrepQueue = new BoundedPreparationQueue(ownerTag + "-m3u8-prep", 4);
        }
        m3u8PrepQueue.submit(
                () -> host.isSessionActive(expectedSessionId) && RemoteServer.isPlaybackActive(generation),
                () -> {
                    M3U8.PurifyOutcome outcome = preserveTimeline
                            ? null
                            : M3U8.purifyDetailed(baseUrl, content, currentSourceKey);
                    String outcomeMode = outcome == null ? "sync-tracks" : outcome.mode;
                    int outcomeAds = outcome == null ? 0 : outcome.adCount;
                    long outcomeCost = outcome == null ? 0L : outcome.costMs;
                    String outcomeError = outcome == null ? "" : outcome.error;
                    PlaybackTrace.event(expectedSessionId, "M3U8_PURIFY_RESULT",
                            "mode=" + outcomeMode + " ads=" + outcomeAds
                                    + " ms=" + outcomeCost
                                    + (outcomeError.length() == 0 ? "" : " error=" + outcomeError));
                    PlaybackTrace.dumpPlaylist(expectedSessionId, "raw", content);
                    if (outcome != null && outcome.content != null) {
                        PlaybackTrace.dumpPlaylist(expectedSessionId, "purified", outcome.content);
                    }
                    String effectivePlaylist = (outcome == null || outcome.content == null) ? content : outcome.content;
                    double candidateDurationSec = M3u8EvidenceFilter.totalDurationSeconds(effectivePlaylist);
                    if (!state.acceptCandidatePlaylistDuration(candidateDurationSec)) {
                        PlaybackTrace.event(expectedSessionId, "M3U8_ALIGNMENT_REJECT",
                                "candidateSec=" + (int) candidateDurationSec);
                        return new PreparedPlaylist(null, null, "alignment-reject", "duration-mismatch",
                                0, outcomeCost, java.util.Collections.<String, String>emptyMap());
                    }
                    PlaybackAssistant.warmFirstSegmentAsync(M3U8.resolveAll(baseUrl, effectivePlaylist), headers);
                    Map<String, String> targets = new LinkedHashMap<>();
                    String proxyBase = "http://127.0.0.1:" + RemoteServer.serverPort
                            + "/m3u8-proxy/" + expectedSessionId + "/";
                    String proxyContent = M3U8.resolveAndProxyAll(baseUrl, effectivePlaylist, upstream -> {
                        String id = java.util.UUID.randomUUID().toString();
                        targets.put(id, upstream);
                        return proxyBase + id;
                    });
                    return new PreparedPlaylist(proxyContent, outcome == null ? null : outcome.content,
                            outcomeMode, outcomeError, outcomeAds, outcomeCost, targets);
                },
                new BoundedPreparationQueue.Callback<PreparedPlaylist>() {
                    @Override
                    public void onReady(PreparedPlaylist prepared) {
                        if (!host.isSessionActive(expectedSessionId) || !RemoteServer.isPlaybackActive(generation)) {
                            return;
                        }
                        if ("alignment-reject".equals(prepared.mode)) {
                            if (!executeAutoRetry()) {
                                host.onPlayReadyUrl(expectedSessionId, sourceUrl, headers);
                            }
                            return;
                        }
                        if (RemoteServer.putM3u8Session(generation, prepared.proxyContent, headers,
                                prepared.targets, currentSourceKey, preserveTimeline) == null) {
                            return;
                        }
                        PlaybackTrace.event(expectedSessionId, "M3U8_PROXY_READY",
                                "base=" + PlaybackTrace.type(baseUrl));
                        host.onPlayReadyUrl(expectedSessionId,
                                "http://127.0.0.1:" + RemoteServer.serverPort + "/m3u8/" + expectedSessionId + ".m3u8",
                                headers);
                    }

                    @Override
                    public void onDropped(String reason) {
                        if (("QUEUE_FULL".equals(reason) || (!"STALE".equals(reason) && !"CLOSED".equals(reason)))
                                && host.isSessionActive(expectedSessionId)) {
                            PlaybackTrace.event(expectedSessionId, "M3U8_PREP_FALLBACK", "reason=" + reason);
                            host.onPlayReadyUrl(expectedSessionId, sourceUrl, headers);
                        }
                    }
                });
    }

    private static String extractSingleVariantForwardUrl(String url, String content) {
        String[] lines = content.contains("\r\n") ? content.split("\r\n", 10) : content.split("\n", 10);
        String forwardUrl = "";
        boolean dealedFirst = false;
        for (String line : lines) {
            if (line.length() > 0 && line.charAt(0) != '#') {
                if (dealedFirst) return "";
                if (line.endsWith(".m3u8") || line.contains(".m3u8?")) {
                    if (line.startsWith("http://") || line.startsWith("https://")) {
                        forwardUrl = line;
                    } else if (line.charAt(0) == '/') {
                        int firstSlash = url.indexOf('/', 9);
                        forwardUrl = firstSlash > 0 ? url.substring(0, firstSlash) + line : line;
                    } else {
                        int lastSlash = url.lastIndexOf('/');
                        forwardUrl = lastSlash >= 0 ? url.substring(0, lastSlash + 1) + line : line;
                    }
                }
                dealedFirst = true;
            }
        }
        return forwardUrl;
    }

    private static final class FetchedPlaylist {
        final String content;
        final String finalUrl;

        FetchedPlaylist(String content, String finalUrl) {
            this.content = content;
            this.finalUrl = finalUrl;
        }
    }
}
