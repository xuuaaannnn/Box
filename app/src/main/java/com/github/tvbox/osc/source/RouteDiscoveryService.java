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
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.network.HttpClientFactory;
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
    public static final int MAX_DYNAMIC_ROUTES = 12;
    private static final int MAX_ROUTE_PROBE_SOURCES = 24;
    private static final long PREVIEW_PRIORITY_DELAY_MS = 800L;

    public interface ProbeLauncher {
        void launchProbe(String sourceKey, String query, long requestId);
    }

    public interface Listener {
        void onRoutesUpdated(List<VodInfo.VodSeriesFlag> rankedRoutes, int selectedIndex);
    }

    private final SearchSessionController probeController =
            new SearchSessionController("detail-search", "route_probe", false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<VodInfo.VodSeriesFlag> routes = new ArrayList<>();
    private final Set<String> discoveredSourceKeys = new HashSet<>();

    private Runnable delayedDiscoveryTask;
    private String activeWorkKey = "";
    private boolean routeSwitchInFlight = false;
    private int pendingRouteIndex = -1;
    private int pendingResumeEpisodeIndex = -1;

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
        if (!TextUtils.isEmpty(sourceKey)) {
            discoveredSourceKeys.add(sourceKey);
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
            // Pin currently selected/preferred route at slot 0 ("线路 1") and rank sibling local routes.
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
        if (!delayForPreview) {
            startDiscovery(rawTitle, currentSourceKey, currentVodId, launcher, listener);
            return;
        }
        delayedDiscoveryTask = () -> {
            delayedDiscoveryTask = null;
            startDiscovery(rawTitle, currentSourceKey, currentVodId, launcher, listener);
        };
        mainHandler.postDelayed(delayedDiscoveryTask, PREVIEW_PRIORITY_DELAY_MS);
    }

    private void startDiscovery(String rawTitle, String currentSourceKey, String currentVodId,
                                ProbeLauncher launcher, Listener listener) {
        if (TextUtils.isEmpty(rawTitle) || routes.size() >= MAX_DYNAMIC_ROUTES) return;
        String queryTitle = WorkKey.cleanTitle(rawTitle);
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

        probeController.start(queryTitle, probeKeys, false, false, currentSourceKey, currentVodId,
                launcher::launchProbe,
                new SearchSessionController.ResultListener() {
                    @Override
                    public void onValidSourceItems(List<Movie.Video> validItems) {
                        appendAndRank(validItems, listener);
                    }

                    @Override
                    public void onInitialFlush(List<Movie.Video> rankedBatch) {
                        appendAndRank(rankedBatch, listener);
                    }

                    @Override
                    public void onLateAppend(List<Movie.Video> additionalItems) {
                        appendAndRank(additionalItems, listener);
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
            if (!discoveredSourceKeys.add(item.sourceKey)) {
                continue;
            }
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
        cancelDelayedTask();
        probeController.destroy();
        if (AppGraph.isInitialized()) {
            HttpClientFactory.cancelTag(AppGraph.get().http().searchClient(), "route_probe");
        }
    }

    private void cancelDelayedTask() {
        if (delayedDiscoveryTask != null) {
            mainHandler.removeCallbacks(delayedDiscoveryTask);
            delayedDiscoveryTask = null;
        }
    }
}
