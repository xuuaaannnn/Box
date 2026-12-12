package com.github.tvbox.osc.source;

import android.text.TextUtils;

import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.core.search.SearchResultCache;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.PlaybackResourceGuard;

import org.json.JSONObject;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Type-3 JAR Spider VOD driver running dynamically loaded {@link Spider} plugins on bounded pools.
 */
public final class JarSpiderDriver implements VodSourceDriver {
    private final ExecutorService spiderPool;
    private final SourcePayloadParser parser;

    public JarSpiderDriver(ExecutorService spiderPool, SourcePayloadParser parser) {
        this.spiderPool = spiderPool;
        this.parser = parser;
    }

    @Override
    public void fetchSort(SourceBean source, ResultCallback<AbsSortXml> callback) {
        runWithTimeout("source-home-content", 20L, () -> {
            Spider sp = ApiConfig.get().getCSP(source);
            return sp.homeContent(true);
        }, rawJson -> callback.onResult(rawJson == null ? null : parser.parseSortJson(rawJson)));
    }

    @Override
    public void fetchCategoryList(SourceBean source, MovieSort.SortData sortData, int page,
                                  ResultCallback<AbsXml> callback) {
        spiderPool.execute(() -> {
            try {
                Spider sp = ApiConfig.get().getCSP(source);
                String raw = sp.categoryContent(sortData.id, String.valueOf(page), true, sortData.filterSelect);
                callback.onResult(parser.parseVodJson(raw, source.getKey()));
            } catch (Throwable th) {
                LOG.i("JarSpiderDriver.fetchCategoryList error: " + th.getClass().getSimpleName());
                callback.onResult(null);
            }
        });
    }

    @Override
    public void fetchHomeRecList(SourceBean source, List<String> ids, ResultCallback<List<Movie.Video>> callback) {
        runWithTimeout("source-home-video", 15L, () -> {
            Spider sp = ApiConfig.get().getCSP(source);
            return sp.homeVideoContent();
        }, rawJson -> {
            if (rawJson == null) {
                callback.onResult(null);
                return;
            }
            AbsXml absXml = parser.parseVodJson(rawJson, source.getKey());
            if (absXml != null && absXml.movie != null && absXml.movie.videoList != null) {
                callback.onResult(absXml.movie.videoList);
            } else {
                callback.onResult(null);
            }
        });
    }

    @Override
    public void fetchDetail(SourceBean source, String vodId, ResultCallback<AbsXml> callback) {
        runWithTimeout("source-detail", 15L, () -> {
            Spider sp = ApiConfig.get().getCSP(source);
            return sp.detailContent(Collections.singletonList(vodId));
        }, rawJson -> callback.onResult(parser.parseVodJson(rawJson, source.getKey())));
    }

    @Override
    public void search(SourceBean source, String keyword, boolean quick, boolean allowDuringPlayback,
                       SearchCallback callback) {
        if (allowDuringPlayback && PlaybackResourceGuard.isExclusive()) {
            callback.onResult(null, false, false);
            return;
        }
        try {
            Spider sp = ApiConfig.get().getCSP(source);
            String raw = sp.searchContent(keyword, quick);
            if (SearchResultCache.isUnsupportedResponsePayload(raw)) {
                callback.onResult(null, false, true);
                return;
            }
            if (TextUtils.isEmpty(raw)) {
                callback.onResult(null, false, false);
                return;
            }
            AbsXml parsed = parser.parseVodJson(raw, source.getKey());
            boolean cacheable = parsed != null && !SearchResultCache.isRateLimitedPayload(raw);
            callback.onResult(parsed, cacheable, false);
        } catch (Throwable th) {
            LOG.i("JarSpiderDriver.search error: " + th.getClass().getSimpleName());
            callback.onResult(null, false, false);
        }
    }

    @Override
    public JSONObject resolvePlaySync(SourceBean source, String resolvedExtend, String playFlag,
                                      String url, String requestTag) throws Exception {
        Spider sp = ApiConfig.get().getCSP(source);
        String json = sp.playerContent(playFlag, url, ApiConfig.get().getVipParseFlags());
        return new JSONObject(json);
    }

    private void runWithTimeout(String threadName, long timeoutSec, Callable<String> task,
                                ResultCallback<String> onDone) {
        spiderPool.execute(() -> {
            ExecutorService executor = AppExecutors.newSingle(threadName);
            Future<String> future = executor.submit(task);
            String result = null;
            try {
                result = future.get(timeoutSec, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                future.cancel(true);
            } catch (Throwable ignored) {
                // Bounded failure surfaces as null result.
            } finally {
                onDone.onResult(result);
                try {
                    executor.shutdownNow();
                } catch (Throwable ignored) {
                    // Best-effort cleanup.
                }
            }
        });
    }
}
