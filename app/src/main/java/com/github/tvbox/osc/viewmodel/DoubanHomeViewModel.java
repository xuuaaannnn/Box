package com.github.tvbox.osc.viewmodel;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.core.catalog.DoubanCatalog;
import com.github.tvbox.osc.core.catalog.DoubanSwrCache;
import com.github.tvbox.osc.util.PlaybackResourceGuard;
import com.github.tvbox.osc.util.UA;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;

import java.io.File;
import java.util.concurrent.atomic.AtomicLong;

/** One instance belongs to one category fragment, so cancellation never touches another category. */
public class DoubanHomeViewModel extends ViewModel {
    private static volatile DoubanSwrCache swrCache;
    public final MutableLiveData<AbsXml> listResult = new MutableLiveData<>();
    private final AtomicLong generation = new AtomicLong();
    private final String requestTag = "douban_home_" + Integer.toHexString(System.identityHashCode(this));
    private final PlaybackResourceGuard.BackgroundListener backgroundListener = exclusive -> {
        if (exclusive) {
            generation.incrementAndGet();
            OkGo.getInstance().cancelTag(requestTag);
        }
    };

    private static DoubanSwrCache getSwrCache() {
        DoubanSwrCache cache = swrCache;
        if (cache == null) {
            synchronized (DoubanHomeViewModel.class) {
                cache = swrCache;
                if (cache == null) {
                    App app = App.getInstance();
                    File dir = app == null ? null : new File(app.getCacheDir(), "douban_swr");
                    swrCache = cache = new DoubanSwrCache(dir);
                }
            }
        }
        return cache;
    }

    public DoubanHomeViewModel() {
        PlaybackResourceGuard.addBackgroundListener(backgroundListener);
    }

    public void getList(MovieSort.SortData category, int page) {
        final long requestId = generation.incrementAndGet();
        OkGo.getInstance().cancelTag(requestTag);
        if (PlaybackResourceGuard.isExclusive()) return;

        final java.util.Map<String, String> query;
        try {
            query = DoubanCatalog.queryFor(category, page);
        } catch (RuntimeException error) {
            listResult.postValue(null);
            return;
        }
        final String categoryName = category.name;
        final String cacheKey = DoubanSwrCache.cacheKeyFor(category.id, page, query);
        final DoubanSwrCache cache = getSwrCache();
        final DoubanSwrCache.CachedPage cached = cache.get(cacheKey);
        boolean servedFromCache = false;
        if (cached != null) {
            try {
                AbsXml parsedCached = DoubanCatalog.parsePage(cached.payload, categoryName, page);
                if (parsedCached != null) {
                    listResult.postValue(parsedCached);
                    servedFromCache = true;
                    if (cached.isFresh()) {
                        return;
                    }
                }
            } catch (RuntimeException ignored) {
                // Corrupt cached JSON falls through to fresh network load.
            }
        }
        final boolean hadStaleCache = servedFromCache;
        final String previousPayload = cached == null ? null : cached.payload;
        OkGo.<String>get(DoubanCatalog.ENDPOINT)
                .tag(requestTag)
                .headers("User-Agent", UA.random())
                .headers("Referer", "https://movie.douban.com/")
                .params(query)
                .execute(new AbsCallback<String>() {
                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        if (response.body() == null) throw new IllegalStateException("Empty Douban response");
                        String body = response.body().string();
                        // Validate and persist to disk SWR cache on OkHttp background worker thread.
                        if (DoubanCatalog.parsePage(body, categoryName, page) != null) {
                            cache.put(cacheKey, body);
                        }
                        return body;
                    }

                    @Override
                    public void onSuccess(Response<String> response) {
                        if (generation.get() != requestId || PlaybackResourceGuard.isExclusive()) return;
                        try {
                            String body = response.body();
                            AbsXml fresh = DoubanCatalog.parsePage(body, categoryName, page);
                            if (!hadStaleCache || !body.equals(previousPayload)) {
                                listResult.setValue(fresh);
                            }
                        } catch (RuntimeException error) {
                            if (!hadStaleCache) listResult.setValue(null);
                        }
                    }

                    @Override
                    public void onError(Response<String> response) {
                        if (generation.get() == requestId && !PlaybackResourceGuard.isExclusive() && !hadStaleCache) {
                            listResult.setValue(null);
                        }
                    }
                });
    }

    @Override
    protected void onCleared() {
        generation.incrementAndGet();
        OkGo.getInstance().cancelTag(requestTag);
        PlaybackResourceGuard.removeBackgroundListener(backgroundListener);
        super.onCleared();
    }
}
