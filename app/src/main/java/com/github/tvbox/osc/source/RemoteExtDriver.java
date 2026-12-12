package com.github.tvbox.osc.source;

import android.util.Base64;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.core.search.SearchResultCache;
import com.github.tvbox.osc.network.HttpClientFactory;
import com.github.tvbox.osc.util.PlaybackResourceGuard;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Type-4 Remote HTTP JSON VOD driver supporting asynchronous remote `extend` parameter resolution.
 */
public final class RemoteExtDriver implements VodSourceDriver {
    private static final int SEARCH_MAX_TRANSIENT_RETRIES = 1;

    private final HttpClientFactory http;
    private final SourcePayloadParser parser;
    private final ExtendConfigResolver extendResolver;

    public RemoteExtDriver(HttpClientFactory http, SourcePayloadParser parser,
                           ExtendConfigResolver extendResolver) {
        this.http = http;
        this.parser = parser;
        this.extendResolver = extendResolver;
    }

    @Override
    public void fetchSort(SourceBean source, ResultCallback<AbsSortXml> callback) {
        extendResolver.resolveAsync(source.getExt(), extend -> {
            HttpUrl base = HttpUrl.parse(source.getApi());
            if (base == null) {
                callback.onResult(null);
                return;
            }
            HttpUrl url = base.newBuilder()
                    .addQueryParameter("filter", "true")
                    .addQueryParameter("extend", extend == null ? "" : extend)
                    .build();
            Request request = new Request.Builder()
                    .url(url)
                    .tag(source.getKey() + "_sort")
                    .build();
            http.defaultClient().newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(@NonNull Call call, @NonNull IOException e) {
                    callback.onResult(null);
                }

                @Override
                public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                    try (Response r = response) {
                        if (!r.isSuccessful() || r.body() == null) {
                            callback.onResult(null);
                            return;
                        }
                        callback.onResult(parser.parseSortJson(r.body().string()));
                    }
                }
            });
        });
    }

    @Override
    public void fetchCategoryList(SourceBean source, MovieSort.SortData sortData, int page,
                                  ResultCallback<AbsXml> callback) {
        HttpUrl base = HttpUrl.parse(source.getApi());
        if (base == null) {
            callback.onResult(null);
            return;
        }
        String ext = "";
        if (sortData.filterSelect != null && !sortData.filterSelect.isEmpty()) {
            byte[] utf8 = new JSONObject(sortData.filterSelect).toString().getBytes(StandardCharsets.UTF_8);
            ext = Base64.encodeToString(utf8, Base64.DEFAULT | Base64.NO_WRAP);
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("ac", "detail")
                .addQueryParameter("filter", "true")
                .addQueryParameter("t", sortData.id)
                .addQueryParameter("pg", String.valueOf(page))
                .addQueryParameter("ext", ext)
                .build();
        Request request = new Request.Builder().url(url).tag(source.getApi()).build();
        http.defaultClient().newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                callback.onResult(null);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (!r.isSuccessful() || r.body() == null) {
                        callback.onResult(null);
                        return;
                    }
                    callback.onResult(parser.parseVodJson(r.body().string(), source.getKey()));
                }
            }
        });
    }

    @Override
    public void fetchHomeRecList(SourceBean source, List<String> ids,
                                 ResultCallback<List<Movie.Video>> callback) {
        callback.onResult(null);
    }

    @Override
    public void fetchDetail(SourceBean source, String vodId, ResultCallback<AbsXml> callback) {
        extendResolver.resolveAsync(source.getExt(), extend -> {
            HttpUrl base = HttpUrl.parse(source.getApi());
            if (base == null) {
                callback.onResult(null);
                return;
            }
            HttpUrl url = base.newBuilder()
                    .addQueryParameter("ac", "detail")
                    .addQueryParameter("ids", vodId)
                    .addQueryParameter("extend", extend == null ? "" : extend)
                    .build();
            Request request = new Request.Builder().url(url).tag("detail").build();
            http.defaultClient().newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(@NonNull Call call, @NonNull IOException e) {
                    callback.onResult(null);
                }

                @Override
                public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                    try (Response r = response) {
                        if (!r.isSuccessful() || r.body() == null) {
                            callback.onResult(null);
                            return;
                        }
                        callback.onResult(parser.parseVodJson(r.body().string(), source.getKey()));
                    }
                }
            });
        });
    }

    @Override
    public void search(SourceBean source, String keyword, boolean quick, boolean allowDuringPlayback,
                       SearchCallback callback) {
        executeHttpSearch(source, keyword, quick, allowDuringPlayback, 0, callback);
    }

    private void executeHttpSearch(final SourceBean source, final String keyword, final boolean quick,
                                   final boolean allowDuringPlayback, final int attempt,
                                   final SearchCallback callback) {
        HttpUrl base = HttpUrl.parse(source.getApi());
        if (base == null) {
            callback.onResult(null, false, false);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("wd", keyword)
                .addQueryParameter("ac", "detail")
                .addQueryParameter("quick", quick ? "true" : "false")
                .build();
        final String tag = allowDuringPlayback ? "route_probe" : (quick ? "quick_search" : "search");
        Request request = new Request.Builder().url(url).tag(tag).build();
        http.searchClient().newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                if (!call.isCanceled() && attempt < SEARCH_MAX_TRANSIENT_RETRIES
                        && (allowDuringPlayback || !PlaybackResourceGuard.isExclusive())) {
                    executeHttpSearch(source, keyword, quick, allowDuringPlayback, attempt + 1, callback);
                    return;
                }
                callback.onResult(null, false, false);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    int code = r.code();
                    if (code == 404 || code == 410) {
                        callback.onResult(null, false, true);
                        return;
                    }
                    if (!r.isSuccessful() || r.body() == null) {
                        callback.onResult(null, false, false);
                        return;
                    }
                    String body = r.body().string();
                    if (SearchResultCache.isUnsupportedResponsePayload(body)) {
                        callback.onResult(null, false, true);
                        return;
                    }
                    if (SearchResultCache.isRateLimitedPayload(body)) {
                        callback.onResult(null, false, false);
                        return;
                    }
                    AbsXml parsed = parser.parseVodJson(body, source.getKey());
                    callback.onResult(parsed, parsed != null, false);
                }
            }
        });
    }

    @Override
    public JSONObject resolvePlaySync(SourceBean source, String resolvedExtend, String playFlag,
                                      String url, String requestTag) throws Exception {
        HttpUrl base = HttpUrl.parse(source.getApi());
        if (base == null) throw new IOException("invalid remote ext api url");
        HttpUrl reqUrl = base.newBuilder()
                .addQueryParameter("play", url)
                .addQueryParameter("flag", playFlag)
                .addQueryParameter("extend", resolvedExtend == null ? "" : resolvedExtend)
                .build();
        Request request = new Request.Builder().url(reqUrl).tag(requestTag).build();
        try (Response response = http.defaultClient().newCall(request).execute()) {
            if (response.body() == null) throw new IOException("empty play response");
            return new JSONObject(response.body().string());
        }
    }
}
