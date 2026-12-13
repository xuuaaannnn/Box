package com.github.tvbox.osc.util;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;

import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.core.playback.M3u8AdRuleSet;
import com.github.tvbox.osc.core.player.BackgroundTaskGate;
import com.github.tvbox.osc.core.search.SearchAggregator;
import com.github.tvbox.osc.core.search.TitleNormalizer;
import com.github.tvbox.osc.core.source.EarlyReturnSearchCoordinator;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unified multi-source search orchestrator shared by FastSearchActivity, SearchActivity,
 * and DetailActivity quick-search.
 * Consolidates BackgroundTaskGate + PlaybackResourceGuard exclusivity, healthy source ordering,
 * adult/ad-record filtering, EarlyReturnSearchCoordinator 1.2s grace batching,
 * SearchAggregator deduplication/ranking, and local-first tokenization.
 */
public final class SearchSessionController {
    public interface SourceDispatcher {
        void dispatch(String sourceKey, String query, long requestId);
    }

    public interface ResultListener {
        void onValidSourceItems(List<Movie.Video> validItems);
        void onInitialFlush(List<Movie.Video> rankedBatch);
        void onLateAppend(List<Movie.Video> additionalItems);
        void onAllFinished(boolean anyResultsDelivered);
        default void onSourceCountsUpdated() {}
    }

    public interface TokenListener {
        void onTokens(List<String> tokens, long requestId);
    }

    private static final SearchAggregator.Adapter<Movie.Video> VIDEO_ADAPTER = new SearchAggregator.Adapter<Movie.Video>() {
        @Override public String sourceKey(Movie.Video item) { return item.sourceKey; }
        @Override public String vodId(Movie.Video item) { return item.id; }
        @Override public String title(Movie.Video item) { return item.name; }
        @Override public String typeName(Movie.Video item) { return item.type; }
        @Override public String note(Movie.Video item) { return item.note; }
        @Override public int year(Movie.Video item) { return item.year; }
        @Override public String actor(Movie.Video item) { return item.actor; }
        @Override public String director(Movie.Video item) { return item.director; }
    };

    private final String okGoSearchTag;
    private final BackgroundTaskGate gate;
    private final PlaybackResourceGuard.BackgroundListener exclusiveListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger remainingSources = new AtomicInteger(0);

    private EarlyReturnSearchCoordinator earlyCoordinator;
    private SearchAggregator<Movie.Video> aggregator;
    private final List<Movie.Video> pendingFlatBatch = new ArrayList<>();
    private final Set<String> seenFlatKeys = new HashSet<>();
    private Runnable earlyFlushRunnable;
    private ResultListener activeListener;
    private String activeQuery = "";
    private boolean allowPersonMatch = true;
    private boolean deduplicateMode = false;
    private boolean deliveredAny = false;
    private String excludeSourceKey;
    private String excludeVodId;

    public SearchSessionController(String poolName, String okGoSearchTag) {
        this(poolName, okGoSearchTag, true);
    }

    public SearchSessionController(String poolName, String okGoSearchTag, boolean pauseDuringPlayback) {
        this.okGoSearchTag = okGoSearchTag;
        this.gate = new BackgroundTaskGate(
                () -> AppExecutors.newSearchPool(poolName),
                ExecutorService::shutdownNow,
                pauseDuringPlayback ? PlaybackResourceGuard::isExclusive : () -> false);
        if (pauseDuringPlayback) {
            this.exclusiveListener = exclusive -> {
                if (exclusive) cancel();
            };
            PlaybackResourceGuard.addBackgroundListener(this.exclusiveListener);
        } else {
            this.exclusiveListener = null;
        }
    }

    public long currentToken() {
        return gate.token();
    }

    /**
     * Returns all cross-site candidate videos aggregated into the same title group as {@code video}.
     */
    public List<Movie.Video> getMatchedAlternatives(Movie.Video video) {
        if (video == null) return Collections.emptyList();
        SearchAggregator<Movie.Video> agg = this.aggregator;
        if (agg == null) return Collections.singletonList(video);
        return agg.alternativesFor(video);
    }

    public boolean accepts(long requestId) {
        return gate.accepts(requestId);
    }

    public static List<String> selectHealthySources(List<SourceBean> orderedSources,
                                                    Map<String, String> checkedSources,
                                                    boolean quickSearchOnly,
                                                    String query) {
        ArrayList<String> allCandidates = new ArrayList<>();
        ArrayList<String> supportedCandidates = new ArrayList<>();
        if (orderedSources != null) {
            for (SourceBean bean : orderedSources) {
                if (bean == null || !bean.isSearchable()) continue;
                if (quickSearchOnly && !bean.isQuickSearch()) continue;
                if (checkedSources != null && !checkedSources.containsKey(bean.getKey())) continue;
                String key = bean.getKey();
                allCandidates.add(key);
                if (!SourceViewModel.isSourceSearchUnsupported(key)) {
                    supportedCandidates.add(key);
                }
            }
        }
        List<String> selected = supportedCandidates.isEmpty() ? allCandidates : supportedCandidates;
        return SourceHealthManager.rankSources(selected, query);
    }

    /**
     * Starts a parallel search across the provided healthy source keys.
     * Returns the generation requestId (>0) on launch, or 0 if gate is exclusive or no sources exist.
     */
    public long start(final String query, final List<String> siteKeys, boolean deduplicate,
                      String excludeSourceKey, String excludeVodId,
                      final SourceDispatcher dispatcher, final ResultListener listener) {
        return start(query, siteKeys, deduplicate, true, excludeSourceKey, excludeVodId, dispatcher, listener);
    }

    public long start(final String query, final List<String> siteKeys, boolean deduplicate,
                      boolean allowPersonMatch, String excludeSourceKey, String excludeVodId,
                      final SourceDispatcher dispatcher, final ResultListener listener) {
        cancel();
        if (siteKeys == null || siteKeys.isEmpty() || !gate.begin()) {
            return 0L;
        }
        final long requestId = gate.token();
        this.activeQuery = query == null ? "" : query;
        this.allowPersonMatch = allowPersonMatch;
        this.deduplicateMode = deduplicate;
        this.excludeSourceKey = excludeSourceKey;
        this.excludeVodId = excludeVodId;
        this.activeListener = listener;
        this.deliveredAny = false;
        this.pendingFlatBatch.clear();
        this.seenFlatKeys.clear();
        this.aggregator = deduplicate
                ? new SearchAggregator<>(this.activeQuery, VIDEO_ADAPTER, SourceHealthManager::score,
                M3u8AdRuleSet.getActive(), true, allowPersonMatch)
                : null;
        this.earlyCoordinator = new EarlyReturnSearchCoordinator(siteKeys.size());
        this.remainingSources.set(siteKeys.size());

        for (final String key : siteKeys) {
            boolean submitted = gate.execute(() -> {
                if (!gate.accepts(requestId)) return;
                try {
                    dispatcher.dispatch(key, query, requestId);
                } catch (Exception ignored) {
                    SourceHealthManager.recordFailure(key, query);
                    mainHandler.post(() -> {
                        if (gate.accepts(requestId)) {
                            onSourceResult(null);
                        }
                    });
                }
            });
            if (!submitted) {
                onSourceResult(null);
            }
        }
        return requestId;
    }

    public void onSourceResult(AbsXml absXml) {
        ResultListener listener = this.activeListener;
        List<Movie.Video> validItems = filterValidVideos(
                absXml, activeQuery, allowPersonMatch, excludeSourceKey, excludeVodId);
        if (!validItems.isEmpty() && listener != null) {
            listener.onValidSourceItems(validItems);
        }

        List<Movie.Video> newForFeed = new ArrayList<>();
        boolean countsChanged = false;
        if (deduplicateMode && aggregator != null) {
            for (Movie.Video video : validItems) {
                if (aggregator.add(video)) {
                    video.matchedSourceCount = 1;
                    newForFeed.add(video);
                } else {
                    countsChanged = true;
                }
            }
            if (countsChanged) {
                syncDedupSourceCounts();
            }
        } else {
            for (Movie.Video video : validItems) {
                String dedupKey = (video.sourceKey == null ? "" : video.sourceKey)
                        + "\u0000" + (video.id == null ? "" : video.id);
                if (seenFlatKeys.add(dedupKey)) {
                    newForFeed.add(video);
                }
            }
            if (newForFeed.size() > 1) {
                sortFlatByRelevanceAndHealth(newForFeed);
            }
        }

        boolean alreadyFlushed = earlyCoordinator == null || earlyCoordinator.isEarlyFlushed();
        long flushDelay = earlyCoordinator == null
                ? 0L
                : earlyCoordinator.onSourceCompleted(validItems.size(), SystemClock.elapsedRealtime());

        if (alreadyFlushed) {
            if (!newForFeed.isEmpty() && listener != null) {
                if (deliveredAny) {
                    listener.onLateAppend(newForFeed);
                } else {
                    deliverInitialBatch(newForFeed, listener);
                }
            } else if (countsChanged && deliveredAny && listener != null) {
                listener.onSourceCountsUpdated();
            }
        } else {
            if (!deduplicateMode) {
                pendingFlatBatch.addAll(newForFeed);
            }
            if (flushDelay == 0L) {
                clearEarlyFlushTimer();
                flushPendingInitialBatch(listener);
            } else if (flushDelay > 0L && earlyFlushRunnable == null) {
                final long expectedToken = gate.token();
                earlyFlushRunnable = () -> {
                    earlyFlushRunnable = null;
                    if (!gate.accepts(expectedToken)) return;
                    if (earlyCoordinator != null && earlyCoordinator.markEarlyFlushed()) {
                        flushPendingInitialBatch(activeListener);
                    }
                };
                mainHandler.postDelayed(earlyFlushRunnable, flushDelay);
            }
        }

        if (remainingSources.decrementAndGet() <= 0) {
            clearEarlyFlushTimer();
            if (!deliveredAny) {
                flushPendingInitialBatch(listener);
            }
            boolean hasAny = deliveredAny;
            cancel();
            if (listener != null) {
                listener.onAllFinished(hasAny);
            }
        }
    }

    public void fetchTokensAsync(final String query, final long requestId, final TokenListener listener) {
        if (TextUtils.isEmpty(query) || !gate.accepts(requestId) || listener == null) return;
        List<String> localTokens = TitleNormalizer.tokenizeLocal(query);
        if (!localTokens.isEmpty()) {
            listener.onTokens(new ArrayList<>(localTokens), requestId);
        }
        OkGo.<String>get("https://api.yesapi.cn/?service=App.Scws.GetWords&text=" + query
                + "&app_key=CEE4B8A091578B252AC4C92FB4E893C3&sign=CB7602F3AC922808AF5D475D8DA33302")
                .tag("fenci")
                .execute(new AbsCallback<String>() {
                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        if (response.body() != null) {
                            return response.body().string();
                        }
                        throw new IllegalStateException("网络请求错误");
                    }

                    @Override
                    public void onSuccess(Response<String> response) {
                        if (!gate.accepts(requestId)) return;
                        String json = response.body();
                        ArrayList<String> remoteWords = new ArrayList<>();
                        try {
                            JsonObject resJson = JsonParser.parseString(json).getAsJsonObject();
                            JsonElement wordsJson = resJson.get("data").getAsJsonObject().get("words");
                            for (JsonElement je : wordsJson.getAsJsonArray()) {
                                remoteWords.add(je.getAsJsonObject().get("word").getAsString());
                            }
                        } catch (Throwable ignored) {
                            // Remote tokenizer failure falls back cleanly to already-emitted local tokens.
                        }
                        if (!remoteWords.isEmpty()) {
                            if (!remoteWords.contains(query)) remoteWords.add(query);
                            listener.onTokens(remoteWords, requestId);
                        }
                    }

                    @Override
                    public void onError(Response<String> response) {
                        super.onError(response);
                    }
                });
    }

    public void cancel() {
        clearEarlyFlushTimer();
        earlyCoordinator = null;
        pendingFlatBatch.clear();
        seenFlatKeys.clear();
        activeListener = null;
        gate.cancel();
        if (!TextUtils.isEmpty(okGoSearchTag)) {
            OkGo.getInstance().cancelTag(okGoSearchTag);
            com.github.tvbox.osc.network.HttpClientFactory.cancelTag(OkGoHelper.getSearchClient(), okGoSearchTag);
        }
        OkGo.getInstance().cancelTag("fenci");
    }

    public void destroy() {
        PlaybackResourceGuard.removeBackgroundListener(exclusiveListener);
        cancel();
    }

    public static List<Movie.Video> filterValidVideos(AbsXml absXml, String query, boolean allowPersonMatch,
                                                      String excludeSourceKey, String excludeVodId) {
        List<Movie.Video> valid = new ArrayList<>();
        if (absXml == null || absXml.movie == null || absXml.movie.videoList == null) {
            return valid;
        }
        M3u8AdRuleSet adRules = M3u8AdRuleSet.getActive();
        for (Movie.Video video : absXml.movie.videoList) {
            if (video == null) continue;
            if (excludeSourceKey != null && excludeVodId != null
                    && excludeSourceKey.equals(video.sourceKey) && excludeVodId.equals(video.id)) {
                continue;
            }
            if (TitleNormalizer.isAdultContent(video.type, video.name)) continue;
            if (adRules.isExcludedRecord(video.sourceKey, null, video.id)) continue;
            if (!TitleNormalizer.matchesSearchQuery(query, video.name, video.actor, video.director, allowPersonMatch)) {
                continue;
            }
            valid.add(video);
        }
        return valid;
    }

    private void flushPendingInitialBatch(ResultListener listener) {
        if (listener == null) return;
        List<Movie.Video> batch;
        if (deduplicateMode && aggregator != null) {
            List<SearchAggregator.Group<Movie.Video>> groups = aggregator.rankedGroups();
            if (groups.isEmpty()) return;
            batch = new ArrayList<>(groups.size());
            for (SearchAggregator.Group<Movie.Video> group : groups) {
                group.primary.matchedSourceCount = group.sourceCount();
                batch.add(group.primary);
            }
        } else {
            if (pendingFlatBatch.isEmpty()) return;
            batch = new ArrayList<>(pendingFlatBatch);
            pendingFlatBatch.clear();
            sortFlatByRelevanceAndHealth(batch);
        }
        deliverInitialBatch(batch, listener);
    }

    private void sortFlatByRelevanceAndHealth(List<Movie.Video> list) {
        final String querySnapshot = activeQuery;
        Collections.sort(list, new Comparator<Movie.Video>() {
            @Override
            public int compare(Movie.Video a, Movie.Video b) {
                double scoreA = a == null ? -1.0d : (TitleNormalizer.titleRelevanceScore(
                        querySnapshot, a.name, a.note, a.actor, a.director)
                        + SourceHealthManager.score(a.sourceKey));
                double scoreB = b == null ? -1.0d : (TitleNormalizer.titleRelevanceScore(
                        querySnapshot, b.name, b.note, b.actor, b.director)
                        + SourceHealthManager.score(b.sourceKey));
                return Double.compare(scoreB, scoreA);
            }
        });
    }

    private void syncDedupSourceCounts() {
        if (aggregator == null) return;
        for (SearchAggregator.Group<Movie.Video> group : aggregator.rankedGroups()) {
            int count = group.sourceCount();
            for (Movie.Video item : group.alternatives) {
                item.matchedSourceCount = count;
            }
        }
    }

    private void deliverInitialBatch(List<Movie.Video> batch, ResultListener listener) {
        if (batch == null || batch.isEmpty()) return;
        deliveredAny = true;
        listener.onInitialFlush(batch);
    }

    private void clearEarlyFlushTimer() {
        if (earlyFlushRunnable != null) {
            mainHandler.removeCallbacks(earlyFlushRunnable);
            earlyFlushRunnable = null;
        }
    }
}
