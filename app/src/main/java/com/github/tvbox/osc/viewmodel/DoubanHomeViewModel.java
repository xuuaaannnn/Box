package com.github.tvbox.osc.viewmodel;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.core.catalog.DoubanCatalog;
import com.github.tvbox.osc.util.PlaybackResourceGuard;
import com.github.tvbox.osc.util.UA;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;

import java.util.concurrent.atomic.AtomicLong;

/** One instance belongs to one category fragment, so cancellation never touches another category. */
public class DoubanHomeViewModel extends ViewModel {
    public final MutableLiveData<AbsXml> listResult = new MutableLiveData<>();
    private final AtomicLong generation = new AtomicLong();
    private final String requestTag = "douban_home_" + Integer.toHexString(System.identityHashCode(this));
    private final PlaybackResourceGuard.BackgroundListener backgroundListener = exclusive -> {
        if (exclusive) {
            generation.incrementAndGet();
            OkGo.getInstance().cancelTag(requestTag);
        }
    };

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
        OkGo.<String>get(DoubanCatalog.ENDPOINT)
                .tag(requestTag)
                .headers("User-Agent", UA.random())
                .headers("Referer", "https://movie.douban.com/")
                .params(query)
                .execute(new AbsCallback<String>() {
                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        if (response.body() == null) throw new IllegalStateException("Empty Douban response");
                        return response.body().string();
                    }

                    @Override
                    public void onSuccess(Response<String> response) {
                        if (generation.get() != requestId || PlaybackResourceGuard.isExclusive()) return;
                        try {
                            listResult.setValue(DoubanCatalog.parsePage(response.body(), categoryName, page));
                        } catch (RuntimeException error) {
                            listResult.setValue(null);
                        }
                    }

                    @Override
                    public void onError(Response<String> response) {
                        if (generation.get() == requestId && !PlaybackResourceGuard.isExclusive()) {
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
