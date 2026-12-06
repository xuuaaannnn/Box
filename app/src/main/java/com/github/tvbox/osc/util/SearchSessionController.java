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
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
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
    };

    private final String okGoSearchTag;
    private final BackgroundTaskGate gate;
    private final PlaybackResourceGuard.BackgroundListener exclusiveListener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger remainingSources = new AtomicInteger(0);

    private EarlyReturnSearchCoordinator earlyCoordinator;
    private SearchAggregator<Movie.Video> aggregator;
    private final List<Movie.Video> pendingFlatBatch = new ArrayList<>();
    private Runnable earlyFlushRunnable;
    private ResultListener activeListener;
    private boolean deduplicateMode = false;
    private boolean deliveredAny = false;
    private String excludeSourceKey;
    private String excludeVodId;

    public SearchSessionController(String poolName, String okGoSearchTag) {
        this.okGoSearchTag = okGoSearchTag;
        this.gate = new BackgroundTaskGate(
                () -> AppExecutors.newSearchPool(poolName),
                ExecutorService::shutdownNow,
                PlaybackResourceGuard::isExclusive);
        this.exclusiveListener = exclusive -> {
            if (exclusive) cancel();
        };
        PlaybackResourceGuard.addBackgroundListener(this.exclusiveListener);
    }

    public long currentToken() {
        return gate.token();
    }

    public boolean accepts(long requestId) {
        return gate.accepts(requestId);
    }

    public static List<String> selectHealthySources(List<SourceBean> orderedSources,
                                                    Map<String, String> checkedSources,
                                                    boolean quickSearchOnly,
                                                    String query) {
        ArrayList<String> candidates = new ArrayList<>();
        if (orderedSources != null) {
            for (SourceBean bean : orderedSources) {
                if (bean == null || !bean.isSearchable()) continue;
                if (quickSearchOnly && !bean.isQuickSearch()) continue;
                if (checkedSources != null && !checkedSources.containsKey(bean.getKey())) continue;
                candidates.add(bean.getKey());
            }
        }
        return SourceHealthManager.selectHealthyOrFallback(candidates, query);
    }

    /**
     * Starts a parallel search across the provided healthy source keys.
     * Returns the generation requestId (>0) on launch, or 0 if gate is exclusive or no sources exist.
     */
    public long start(final String query, final List<String> siteKeys, boolean deduplicate,
                      String excludeSourceKey, String excludeVodId,
                      final SourceDispatcher dispatcher, final ResultListener listener) {
        cancel();
        if (siteKeys == null || siteKeys.isEmpty() || !gate.begin()) {
            return 0L;
        }
        final long requestId = gate.token();
        this.deduplicateMode = deduplicate;
        this.excludeSourceKey = excludeSourceKey;
        this.excludeVodId = excludeVodId;
        this.activeListener = listener;
        this.deliveredAny = false;
        this.pendingFlatBatch.clear();
        this.aggregator = deduplicate
                ? new SearchAggregator<>(query, VIDEO_ADAPTER, SourceHealthManager::score, M3u8AdRuleSet.getActive(), true)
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
        List<Movie.Video> validItems = filterValidVideos(absXml, excludeSourceKey, excludeVodId);
        if (!validItems.isEmpty() && listener != null) {
            listener.onValidSourceItems(validItems);
        }

        List<Movie.Video> newForFeed = new ArrayList<>();
        if (deduplicateMode && aggregator != null) {
            for (Movie.Video video : validItems) {
                if (aggregator.add(video)) {
                    newForFeed.add(video);
                }
            }
        } else {
            newForFeed.addAll(validItems);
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
        activeListener = null;
        gate.cancel();
        if (!TextUtils.isEmpty(okGoSearchTag)) {
            OkGo.getInstance().cancelTag(okGoSearchTag);
        }
        OkGo.getInstance().cancelTag("fenci");
    }

    public void destroy() {
        PlaybackResourceGuard.removeBackgroundListener(exclusiveListener);
        cancel();
    }

    public static List<Movie.Video> filterValidVideos(AbsXml absXml, String excludeSourceKey, String excludeVodId) {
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
                batch.add(group.primary);
            }
        } else {
            if (pendingFlatBatch.isEmpty()) return;
            batch = new ArrayList<>(pendingFlatBatch);
            pendingFlatBatch.clear();
            Collections.sort(batch, new Comparator<Movie.Video>() {
                @Override
                public int compare(Movie.Video a, Movie.Video b) {
                    return Double.compare(
                            SourceHealthManager.score(b == null ? null : b.sourceKey),
                            SourceHealthManager.score(a == null ? null : a.sourceKey));
                }
            });
        }
        deliverInitialBatch(batch, listener);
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
