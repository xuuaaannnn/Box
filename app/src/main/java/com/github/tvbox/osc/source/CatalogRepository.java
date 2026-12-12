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
import com.github.tvbox.osc.core.source.FixUrlResolver;
import com.github.tvbox.osc.network.HttpClientFactory;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.PlaybackResourceGuard;
import com.google.gson.Gson;

import org.json.JSONObject;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Deep VOD catalog & playback-resolution repository composed of pluggable {@link VodSourceDriver}
 * strategies keyed by source protocol type (0=CMS XML, 1=CMS JSON, 3=JAR Spider, 4=Remote Ext).
 */
public final class CatalogRepository {
    private static final int SORT_CACHE_MAX = 5;

    private final HttpClientFactory http;
    private final SourcePayloadParser parser;
    private final ExtendConfigResolver extendResolver;
    private final ExecutorService spiderPool;
    private final Map<Integer, VodSourceDriver> drivers;

    private final SearchResultCache<AbsXml> searchCache = new SearchResultCache<>();
    private final LinkedHashMap<String, AbsSortXml> sortCache =
            new LinkedHashMap<String, AbsSortXml>(SORT_CACHE_MAX, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, AbsSortXml> eldest) {
                    return size() > SORT_CACHE_MAX;
                }
            };

    public CatalogRepository(HttpClientFactory http, Gson gson) {
        this.http = http;
        this.spiderPool = AppExecutors.newSpiderPool("source");
        this.parser = new SourcePayloadParser(gson, http);
        this.extendResolver = new ExtendConfigResolver(http, gson, spiderPool);

        Map<Integer, VodSourceDriver> registry = new HashMap<>();
        registry.put(0, new CmsHttpDriver(CmsHttpDriver.Format.XML, http, parser));
        registry.put(1, new CmsHttpDriver(CmsHttpDriver.Format.JSON, http, parser));
        registry.put(3, new JarSpiderDriver(spiderPool, parser));
        registry.put(4, new RemoteExtDriver(http, parser, extendResolver));
        this.drivers = Collections.unmodifiableMap(registry);
    }

    public ExecutorService spiderPool() {
        return spiderPool;
    }

    public FixUrlResolver createPlayExtendResolver(long timeoutMs) {
        return extendResolver.createResolver("fix-url", timeoutMs);
    }

    public VodSourceDriver driverFor(int type) {
        return drivers.get(type);
    }

    public void clearSearchCache() {
        searchCache.clear();
    }

    public boolean isSourceSearchUnsupported(String sourceKey) {
        return searchCache.isUnsupported(sourceKey);
    }

    public void cancelPlayTag(String requestTag) {
        if (requestTag == null) return;
        HttpClientFactory.cancelTag(http.defaultClient(), requestTag);
        HttpClientFactory.cancelTag(http.defaultClient(), requestTag + "_share");
    }

    public void fetchSort(String sourceKey, VodSourceDriver.ResultCallback<AbsSortXml> callback) {
        if (PlaybackResourceGuard.isExclusive()) return;
        if (sourceKey == null) {
            callback.onResult(null);
            return;
        }
        AbsSortXml cached;
        synchronized (sortCache) {
            cached = sortCache.get(sourceKey);
        }
        if (cached != null) {
            callback.onResult(cached);
            return;
        }
        SourceBean source = ApiConfig.get().getSource(sourceKey);
        VodSourceDriver driver = source == null ? null : drivers.get(source.getType());
        if (driver == null) {
            callback.onResult(null);
            return;
        }
        driver.fetchSort(source, sortXml -> {
            if (sortXml != null) {
                synchronized (sortCache) {
                    sortCache.put(sourceKey, sortXml);
                }
            }
            callback.onResult(sortXml);
        });
    }

    public void fetchCategoryList(MovieSort.SortData sortData, int page,
                                  VodSourceDriver.ResultCallback<AbsXml> callback) {
        if (PlaybackResourceGuard.isExclusive()) return;
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        VodSourceDriver driver = home == null ? null : drivers.get(home.getType());
        if (driver == null) {
            callback.onResult(null);
            return;
        }
        driver.fetchCategoryList(home, sortData, page, callback);
    }

    public void fetchHomeRecList(SourceBean source, List<String> ids,
                                 VodSourceDriver.ResultCallback<List<Movie.Video>> callback) {
        VodSourceDriver driver = source == null ? null : drivers.get(source.getType());
        if (driver == null) {
            callback.onResult(null);
            return;
        }
        driver.fetchHomeRecList(source, ids, callback);
    }

    public void fetchDetail(String sourceKey, String urlId, VodSourceDriver.ResultCallback<AbsXml> callback) {
        String effectiveSourceKey = sourceKey;
        String effectiveId = urlId;
        if (urlId != null && urlId.startsWith("push://") && ApiConfig.get().getSource("push_agent") != null) {
            effectiveSourceKey = "push_agent";
            effectiveId = SourcePayloadParser.decodePushPayload(urlId);
        }
        SourceBean source = ApiConfig.get().getSource(effectiveSourceKey);
        VodSourceDriver driver = source == null ? null : drivers.get(source.getType());
        if (driver == null) {
            callback.onResult(null);
            return;
        }
        driver.fetchDetail(source, effectiveId, data -> {
            if (data == null) {
                callback.onResult(null);
                return;
            }
            callback.onResult(resolvePushDetailIfNeeded(data));
        });
    }

    public void search(String sourceKey, String keyword, boolean quick, boolean allowDuringPlayback,
                       VodSourceDriver.ResultCallback<AbsXml> callback) {
        if (!allowDuringPlayback && PlaybackResourceGuard.isExclusive()) {
            callback.onResult(null);
            return;
        }
        SourceBean source = ApiConfig.get().getSource(sourceKey);
        VodSourceDriver driver = source == null ? null : drivers.get(source.getType());
        if (driver == null) {
            callback.onResult(null);
            return;
        }
        SearchResultCache.Lookup<AbsXml> cached = searchCache.get(sourceKey, keyword);
        if (cached.hit) {
            callback.onResult(cached.value);
            return;
        }
        driver.search(source, keyword, quick, allowDuringPlayback, (parsed, cacheable, unsupported) -> {
            if (unsupported) {
                searchCache.markUnsupported(sourceKey);
            } else if (cacheable && parsed != null) {
                searchCache.put(sourceKey, keyword, parsed);
            }
            callback.onResult(parsed);
        });
    }

    public JSONObject resolvePlaySync(SourceBean source, String resolvedExtend, String playFlag,
                                      String url, String requestTag) throws Exception {
        VodSourceDriver driver = source == null ? null : drivers.get(source.getType());
        if (driver == null) return null;
        return driver.resolvePlaySync(source, resolvedExtend, playFlag, url, requestTag);
    }

    private AbsXml resolvePushDetailIfNeeded(AbsXml data) {
        if (data.movie == null || data.movie.videoList == null || data.movie.videoList.isEmpty()) {
            return data;
        }
        Movie.Video video = data.movie.videoList.get(0);
        if (video == null || video.urlBean == null || video.urlBean.infoList == null) {
            return data;
        }
        for (int i = 0; i < video.urlBean.infoList.size(); i++) {
            Movie.Video.UrlBean.UrlInfo urlInfo = video.urlBean.infoList.get(i);
            if (urlInfo == null || urlInfo.beanList == null || urlInfo.beanList.isEmpty()) continue;
            for (Movie.Video.UrlBean.UrlInfo.InfoBean infoBean : urlInfo.beanList) {
                if (infoBean.url == null || !infoBean.url.startsWith("push://")) continue;
                String pushUrl = SourcePayloadParser.decodePushPayload(infoBean.url);
                AbsXml resolved = fetchViaPushAgentSync(pushUrl);
                if (resolved != null && resolved.movie != null && resolved.movie.videoList != null
                        && !resolved.movie.videoList.isEmpty()) {
                    Movie.Video resVideo = resolved.movie.videoList.get(0);
                    if (resVideo != null && resVideo.urlBean != null && resVideo.urlBean.infoList != null
                            && !resVideo.urlBean.infoList.isEmpty()) {
                        if (urlInfo.beanList.size() == 1) {
                            video.urlBean.infoList.remove(i);
                        } else {
                            urlInfo.beanList.remove(infoBean);
                        }
                        for (Movie.Video.UrlBean.UrlInfo resUrlInfo : resVideo.urlBean.infoList) {
                            if (resUrlInfo != null && resUrlInfo.beanList != null && !resUrlInfo.beanList.isEmpty()) {
                                video.urlBean.infoList.add(resUrlInfo);
                            }
                        }
                        video.sourceKey = "push_agent";
                        return data;
                    }
                }
                infoBean.name = "解析失败 >>> " + infoBean.name;
            }
        }
        return data;
    }

    private AbsXml fetchViaPushAgentSync(String pushUrl) {
        final SourceBean sb = ApiConfig.get().getSource("push_agent");
        if (sb == null) return null;
        final AbsXml[] holder = {null};
        final CountDownLatch latch = new CountDownLatch(1);
        ExecutorService executor = AppExecutors.newSingle("source-push-agent");
        executor.execute(() -> {
            try {
                String raw = null;
                if (sb.getType() == 4) {
                    HttpUrl base = HttpUrl.parse(sb.getApi());
                    if (base != null) {
                        HttpUrl url = base.newBuilder()
                                .addQueryParameter("ac", "detail")
                                .addQueryParameter("ids", pushUrl)
                                .build();
                        try (Response r = http.defaultClient().newCall(new Request.Builder().url(url).tag("detail").build()).execute()) {
                            if (r.isSuccessful() && r.body() != null) {
                                raw = r.body().string();
                            }
                        }
                    }
                } else {
                    Spider sp = ApiConfig.get().getCSP(sb);
                    raw = sp.detailContent(Collections.singletonList(pushUrl));
                }
                if (!TextUtils.isEmpty(raw)) {
                    holder[0] = parser.parseVodJson(raw, sb.getKey());
                }
            } catch (Throwable ignored) {
                // Best-effort push agent resolution.
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            executor.shutdownNow();
        }
        return holder[0];
    }
}
