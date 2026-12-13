package com.github.tvbox.osc.source;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.core.history.WorkKey;
import com.github.tvbox.osc.core.vod.RouteRanker;
import com.github.tvbox.osc.core.vod.RouteSeed;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.network.HttpClientFactory;
import com.github.tvbox.osc.util.PlaybackResourceGuard;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.SearchSessionController;
import com.github.tvbox.osc.util.SourceHealthManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Orchestrates cross-site playback route discovery, deterministic {@link RouteRanker} scoring,
 * and route-switch rollback state on behalf of DetailActivity.
 */
public final class RouteDiscoveryService {
    public static final int MAX_DYNAMIC_ROUTES = 30;
    private static final int MAX_ROUTE_PROBE_SOURCES = 40;
    private static final int SEEDED_SUFFICIENT_THRESHOLD = 12;
    private static final long PREVIEW_PRIORITY_DELAY_MS = 800L;
    private static final long POST_FIRST_FRAME_DELAY_MS = 250L;
    private static final long EXCLUSIVE_FALLBACK_TIMEOUT_MS = 6_000L;

    public interface ProbeLauncher {
        void launchProbe(String sourceKey, String query, long requestId);
    }

    public interface Listener {
        void onRoutesUpdated(List<VodInfo.VodSeriesFlag> rankedRoutes, int selectedIndex);
    }

    private static final class PendingProbe {
        final String rawTitle;
        final String currentSourceKey;
        final String currentVodId;
        final ProbeLauncher launcher;
        final Listener listener;

        PendingProbe(String rawTitle, String currentSourceKey, String currentVodId,
                     ProbeLauncher launcher, Listener listener) {
            this.rawTitle = rawTitle;
            this.currentSourceKey = currentSourceKey;
            this.currentVodId = currentVodId;
            this.launcher = launcher;
            this.listener = listener;
        }
    }

    private final SearchSessionController probeController =
            new SearchSessionController("detail-search", "route_probe", false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<VodInfo.VodSeriesFlag> routes = new ArrayList<>();
    private final Set<String> discoveredSourceKeys = new HashSet<>();
    private final Set<String> discoveredRouteIds = new HashSet<>();
    private final List<RouteSeed> pendingSeeds = new ArrayList<>();

    private Runnable delayedDiscoveryTask;
    private Runnable exclusiveFallbackTask;
    private PendingProbe awaitingPlaybackProbe;
    private String activeWorkKey = "";
    private int lastSeededAppliedCount = 0;
    private boolean routeSwitchInFlight = false;
    private int pendingRouteIndex = -1;
    private int pendingResumeEpisodeIndex = -1;

    private final PlaybackResourceGuard.BackgroundListener exclusiveListener = exclusive -> {
        if (!exclusive) {
            mainHandler.post(this::onPlaybackReadyForProbe);
        }
    };

    public RouteDiscoveryService() {
        PlaybackResourceGuard.addBackgroundListener(exclusiveListener);
    }

    public void setSeededRoutes(List<RouteSeed> seeds) {
        pendingSeeds.clear();
        if (seeds != null && !seeds.isEmpty()) {
            pendingSeeds.addAll(seeds);
        }
    }

    public List<VodInfo.VodSeriesFlag> routes() {
        return Collections.unmodifiableList(routes);
    }

    public boolean isRouteSwitchInFlight() {
        return routeSwitchInFlight;
    }

    public int consumePendingResumeEpisodeIndex() {
        int val = pendingResumeEpisodeIndex;
        pendingResumeEpisodeIndex = -1;
        return val;
    }

    public boolean acceptEvent(long requestId) {
        return probeController.accepts(requestId);
    }

    public void onProbeResult(AbsXml result) {
        probeController.onSourceResult(result);
    }

    public boolean isSameWorkSwitch(String title, String sourceKey, String vodId) {
        String candidateKey = WorkKey.of(title, sourceKey, vodId);
        return routeSwitchInFlight
                && !activeWorkKey.isEmpty()
                && activeWorkKey.equals(candidateKey)
                && !routes.isEmpty();
    }

    public void beginRemoteSwitch(int routeIndex, int currentEpisodeIndex) {
        pendingResumeEpisodeIndex = Math.max(0, currentEpisodeIndex);
        pendingRouteIndex = routeIndex;
        routeSwitchInFlight = true;
        for (int i = 0; i < routes.size(); i++) {
            routes.get(i).selected = (i == routeIndex);
        }
    }

    public void clearSwitchState() {
        routeSwitchInFlight = false;
        pendingRouteIndex = -1;
        pendingResumeEpisodeIndex = -1;
    }

    public int applyLoadedWork(VodInfo vodInfo, String sourceKey, String vodId, boolean isSameTitleSwitch) {
        String workKey = WorkKey.of(vodInfo.name, sourceKey, vodId);
        int selectedIndex = 0;
        if (isSameTitleSwitch) {
            int targetIdx = pendingRouteIndex;
            pendingRouteIndex = -1;
            routeSwitchInFlight = false;
            if (targetIdx < 0 || targetIdx >= routes.size()) {
                for (int i = 0; i < routes.size(); i++) {
                    if (TextUtils.equals(routes.get(i).remoteSourceKey, sourceKey)) {
                        targetIdx = i;
                        break;
                    }
                }
            }
            for (int i = 0; i < routes.size(); i++) {
                VodInfo.VodSeriesFlag route = routes.get(i);
                boolean selected = (i == targetIdx);
                route.selected = selected;
                if (selected) {
                    route.name = vodInfo.playFlag;
                    route.remoteSourceKey = sourceKey;
                    route.remoteVodId = vodId;
                    route.qualityBadge = RouteRanker.extractQualityBadge(vodInfo.note, vodInfo.playFlag);
                    selectedIndex = i;
                }
            }
            return selectedIndex;
        }

        activeWorkKey = workKey;
        clearSwitchState();
        routes.clear();
        discoveredSourceKeys.clear();
        discoveredRouteIds.clear();
        lastSeededAppliedCount = 0;
        if (!TextUtils.isEmpty(sourceKey)) {
            discoveredSourceKeys.add(sourceKey);
            if (!TextUtils.isEmpty(vodId)) {
                discoveredRouteIds.add(routeIdentity(sourceKey, vodId));
            }
        }
        if (vodInfo.seriesFlags != null) {
            for (int i = 0; i < vodInfo.seriesFlags.size(); i++) {
                VodInfo.VodSeriesFlag flag = vodInfo.seriesFlags.get(i);
                flag.remoteSourceKey = sourceKey;
                flag.remoteVodId = vodId;
                flag.routeNote = vodInfo.note;
                flag.qualityBadge = RouteRanker.extractQualityBadge(vodInfo.note, flag.name);
                flag.selected = TextUtils.equals(flag.name, vodInfo.playFlag);
                routes.add(flag);
            }
        }
        if (!pendingSeeds.isEmpty()) {
            for (RouteSeed seed : pendingSeeds) {
                if (routes.size() >= MAX_DYNAMIC_ROUTES) break;
                if (seed == null || !seed.isValid()) continue;
                if (!TextUtils.isEmpty(seed.title)
                        && !activeWorkKey.equals(WorkKey.of(seed.title, seed.sourceKey, seed.vodId))) {
                    continue;
                }
                if (!discoveredRouteIds.add(seed.identityKey())) {
                    continue;
                }
                discoveredSourceKeys.add(seed.sourceKey);
                VodInfo.VodSeriesFlag route = new VodInfo.VodSeriesFlag("");
                route.remoteSourceKey = seed.sourceKey;
                route.remoteVodId = seed.vodId;
                route.routeNote = seed.note;
                route.qualityBadge = RouteRanker.extractQualityBadge(seed.note, "");
                route.selected = false;
                routes.add(route);
                lastSeededAppliedCount++;
            }
            pendingSeeds.clear();
        }
        // Pin currently selected/preferred route at slot 0 ("线路 1") and rank sibling & seeded routes.
        if (!routes.isEmpty()) {
            selectedIndex = rerankKeepingSelectedPinned();
        }
        return selectedIndex;
    }

    public int rollbackFailedSwitch(VodInfo fallbackVod) {
        if (!routeSwitchInFlight || fallbackVod == null) return -1;
        clearSwitchState();
        int restored = 0;
        for (int i = 0; i < routes.size(); i++) {
            VodInfo.VodSeriesFlag f = routes.get(i);
            boolean sel = TextUtils.equals(f.remoteSourceKey, fallbackVod.sourceKey)
                    && (TextUtils.isEmpty(f.name) || TextUtils.equals(f.name, fallbackVod.playFlag));
            f.selected = sel;
            if (sel) restored = i;
        }
        return restored;
    }

    public void selectLocalRoute(int position) {
        for (int i = 0; i < routes.size(); i++) {
            routes.get(i).selected = (i == position);
        }
    }

    public void scheduleDiscovery(String rawTitle, String currentSourceKey, String currentVodId,
                                  boolean delayForPreview, ProbeLauncher launcher, Listener listener) {
        cancelDelayedTask();
        if (TextUtils.isEmpty(rawTitle) || routes.size() >= MAX_DYNAMIC_ROUTES) return;
        if (lastSeededAppliedCount >= SEEDED_SUFFICIENT_THRESHOLD) return;
        PendingProbe probe = new PendingProbe(rawTitle, currentSourceKey, currentVodId, launcher, listener);
        if (!delayForPreview) {
            startDiscovery(probe);
            return;
        }
        if (PlaybackResourceGuard.isExclusive()) {
            // Defer spider & HTTP probing until first frame leaves playback-exclusive mode,
            // preventing Type-3 JAR spider probes from being silently dropped at 800ms.
            awaitingPlaybackProbe = probe;
            exclusiveFallbackTask = () -> {
                exclusiveFallbackTask = null;
                PendingProbe fallback = awaitingPlaybackProbe;
                awaitingPlaybackProbe = null;
                if (fallback != null) {
                    startDiscovery(fallback);
                }
            };
            mainHandler.postDelayed(exclusiveFallbackTask, EXCLUSIVE_FALLBACK_TIMEOUT_MS);
            return;
        }
        delayedDiscoveryTask = () -> {
            delayedDiscoveryTask = null;
            startDiscovery(probe);
        };
        mainHandler.postDelayed(delayedDiscoveryTask, PREVIEW_PRIORITY_DELAY_MS);
    }

    private void onPlaybackReadyForProbe() {
        final PendingProbe probe = awaitingPlaybackProbe;
        if (probe == null) return;
        awaitingPlaybackProbe = null;
        if (exclusiveFallbackTask != null) {
            mainHandler.removeCallbacks(exclusiveFallbackTask);
            exclusiveFallbackTask = null;
        }
        delayedDiscoveryTask = () -> {
            delayedDiscoveryTask = null;
            startDiscovery(probe);
        };
        mainHandler.postDelayed(delayedDiscoveryTask, POST_FIRST_FRAME_DELAY_MS);
    }

    private void startDiscovery(PendingProbe probe) {
        if (probe == null || TextUtils.isEmpty(probe.rawTitle) || routes.size() >= MAX_DYNAMIC_ROUTES) return;
        String queryTitle = WorkKey.baseSearchQuery(probe.rawTitle);
        if (TextUtils.isEmpty(queryTitle)) return;

        HashMap<String, String> checkedSources = SearchHelper.getSourcesForSearch();
        List<SourceBean> allSources = new ArrayList<>(ApiConfig.get().getSourceBeanList());
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        allSources.remove(home);
        if (home != null) allSources.add(0, home);

        List<String> siteKeys = SearchSessionController.selectHealthySources(
                allSources, checkedSources, false, queryTitle);
        List<String> probeKeys = new ArrayList<>();
        for (String key : siteKeys) {
            if (!TextUtils.isEmpty(key) && !discoveredSourceKeys.contains(key)) {
                probeKeys.add(key);
                if (probeKeys.size() >= MAX_ROUTE_PROBE_SOURCES) break;
            }
        }
        if (probeKeys.isEmpty()) return;

        probeController.start(queryTitle, probeKeys, false, false, probe.currentSourceKey, probe.currentVodId,
                probe.launcher::launchProbe,
                new SearchSessionController.ResultListener() {
                    @Override
                    public void onValidSourceItems(List<Movie.Video> validItems) {
                        appendAndRank(validItems, probe.listener);
                    }

                    @Override
                    public void onInitialFlush(List<Movie.Video> rankedBatch) {
                        appendAndRank(rankedBatch, probe.listener);
                    }

                    @Override
                    public void onLateAppend(List<Movie.Video> additionalItems) {
                        appendAndRank(additionalItems, probe.listener);
                    }

                    @Override
                    public void onAllFinished(boolean anyResultsDelivered) {
                    }
                });
    }

    private void appendAndRank(List<Movie.Video> items, Listener listener) {
        if (items == null || items.isEmpty() || activeWorkKey.isEmpty()) return;
        boolean added = false;
        for (Movie.Video item : items) {
            if (routes.size() >= MAX_DYNAMIC_ROUTES) break;
            if (item == null || TextUtils.isEmpty(item.sourceKey)
                    || TextUtils.isEmpty(item.id) || TextUtils.isEmpty(item.name)) {
                continue;
            }
            if (!activeWorkKey.equals(WorkKey.of(item.name, item.sourceKey, item.id))) {
                continue;
            }
            if (!discoveredRouteIds.add(routeIdentity(item.sourceKey, item.id))) {
                continue;
            }
            discoveredSourceKeys.add(item.sourceKey);
            VodInfo.VodSeriesFlag route = new VodInfo.VodSeriesFlag("");
            route.remoteSourceKey = item.sourceKey;
            route.remoteVodId = item.id;
            route.routeNote = item.note;
            route.qualityBadge = RouteRanker.extractQualityBadge(item.note, "");
            route.selected = false;
            routes.add(route);
            added = true;
        }
        if (added) {
            int selectedIdx = rerankKeepingSelectedPinned();
            if (listener != null) {
                listener.onRoutesUpdated(new ArrayList<>(routes), selectedIdx);
            }
        }
    }

    private static String routeIdentity(String sourceKey, String vodId) {
        return (sourceKey == null ? "" : sourceKey) + "\u0000" + (vodId == null ? "" : vodId);
    }

    private int rerankKeepingSelectedPinned() {
        if (routes.size() <= 1) return 0;
        List<RouteRanker.RouteCandidate> candidates = new ArrayList<>(routes.size());
        MapByOrder lookup = new MapByOrder(routes);
        for (int i = 0; i < routes.size(); i++) {
            VodInfo.VodSeriesFlag f = routes.get(i);
            double health = TextUtils.isEmpty(f.remoteSourceKey)
                    ? 0.5d
                    : SourceHealthManager.score(f.remoteSourceKey, activeWorkKey);
            candidates.add(new RouteRanker.RouteCandidate(
                    f.remoteSourceKey, f.remoteVodId, f.name, f.routeNote, f.selected, health, i));
        }
        List<RouteRanker.RouteCandidate> ranked = RouteRanker.rank(candidates);
        routes.clear();
        int selectedIdx = 0;
        for (int i = 0; i < ranked.size(); i++) {
            RouteRanker.RouteCandidate c = ranked.get(i);
            VodInfo.VodSeriesFlag original = lookup.get(c.discoveryOrder);
            original.qualityBadge = c.qualityBadge;
            routes.add(original);
            if (original.selected) selectedIdx = i;
        }
        return selectedIdx;
    }

    private static final class MapByOrder {
        private final List<VodInfo.VodSeriesFlag> snapshot;

        MapByOrder(List<VodInfo.VodSeriesFlag> source) {
            this.snapshot = new ArrayList<>(source);
        }

        VodInfo.VodSeriesFlag get(int index) {
            return snapshot.get(index);
        }
    }

    public void cancel() {
        cancelDelayedTask();
        probeController.cancel();
        if (AppGraph.isInitialized()) {
            HttpClientFactory.cancelTag(AppGraph.get().http().searchClient(), "route_probe");
        }
    }

    public void destroy() {
        PlaybackResourceGuard.removeBackgroundListener(exclusiveListener);
        cancelDelayedTask();
        pendingSeeds.clear();
        probeController.destroy();
        if (AppGraph.isInitialized()) {
            HttpClientFactory.cancelTag(AppGraph.get().http().searchClient(), "route_probe");
        }
    }

    private void cancelDelayedTask() {
        awaitingPlaybackProbe = null;
        if (delayedDiscoveryTask != null) {
            mainHandler.removeCallbacks(delayedDiscoveryTask);
            delayedDiscoveryTask = null;
        }
        if (exclusiveFallbackTask != null) {
            mainHandler.removeCallbacks(exclusiveFallbackTask);
            exclusiveFallbackTask = null;
        }
    }
}
