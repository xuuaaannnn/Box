package com.github.tvbox.osc.source;

import android.text.TextUtils;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.core.search.SearchResultCache;
import com.github.tvbox.osc.network.HttpClientFactory;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.PlaybackResourceGuard;

import org.apache.commons.lang3.BooleanUtils;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Configurable HTTP CMS driver serving both Type-0 (CMS XML) and Type-1 (CMS JSON) VOD endpoints.
 */
public final class CmsHttpDriver implements VodSourceDriver {
    public enum Format {
        XML("videolist"),
        JSON("detail");

        final String listAction;

        Format(String listAction) {
            this.listAction = listAction;
        }
    }

    private static final int SEARCH_MAX_TRANSIENT_RETRIES = 1;

    private final Format format;
    private final HttpClientFactory http;
    private final SourcePayloadParser parser;

    public CmsHttpDriver(Format format, HttpClientFactory http, SourcePayloadParser parser) {
        this.format = format;
        this.http = http;
        this.parser = parser;
    }

    @Override
    public void fetchSort(SourceBean source, ResultCallback<AbsSortXml> callback) {
        HttpUrl url = HttpUrl.parse(source.getApi());
        if (url == null) {
            callback.onResult(null);
            return;
        }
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
                    String body = r.body().string();
                    AbsSortXml parsed = format == Format.XML
                            ? parser.parseSortXml(body)
                            : parser.parseSortJson(body);
                    callback.onResult(parsed);
                }
            }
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
        HttpUrl.Builder ub = base.newBuilder()
                .addQueryParameter("ac", format.listAction)
                .addQueryParameter("t", sortData.id)
                .addQueryParameter("pg", String.valueOf(page));
        if (sortData.filterSelect != null && !sortData.filterSelect.isEmpty()) {
            for (Map.Entry<String, String> entry : sortData.filterSelect.entrySet()) {
                ub.addQueryParameter(entry.getKey(), entry.getValue());
            }
            ub.addQueryParameter("f", new JSONObject(sortData.filterSelect).toString());
        } else {
            ub.addQueryParameter("f", "");
        }
        Request request = new Request.Builder()
                .url(ub.build())
                .tag(source.getApi())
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
                    String body = r.body().string();
                    callback.onResult(parseVod(body, source.getKey()));
                }
            }
        });
    }

    @Override
    public void fetchHomeRecList(SourceBean source, List<String> ids,
                                 ResultCallback<List<Movie.Video>> callback) {
        HttpUrl base = HttpUrl.parse(source.getApi());
        if (base == null || ids == null || ids.isEmpty()) {
            callback.onResult(null);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("ac", format.listAction)
                .addQueryParameter("ids", TextUtils.join(",", ids))
                .build();
        Request request = new Request.Builder()
                .url(url)
                .tag("detail")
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
                    AbsXml absXml = parseVod(r.body().string(), source.getKey());
                    if (absXml != null && absXml.movie != null && absXml.movie.videoList != null) {
                        callback.onResult(absXml.movie.videoList);
                    } else {
                        callback.onResult(null);
                    }
                }
            }
        });
    }

    @Override
    public void fetchDetail(SourceBean source, String vodId, ResultCallback<AbsXml> callback) {
        HttpUrl base = HttpUrl.parse(source.getApi());
        if (base == null) {
            callback.onResult(null);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("ac", format.listAction)
                .addQueryParameter("ids", vodId)
                .build();
        Request request = new Request.Builder()
                .url(url)
                .tag("detail")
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
                    callback.onResult(parseVod(r.body().string(), source.getKey()));
                }
            }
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
        HttpUrl.Builder ub = base.newBuilder().addQueryParameter("wd", keyword);
        if (format == Format.JSON) {
            ub.addQueryParameter("ac", "detail");
        }
        final String tag = allowDuringPlayback ? "route_probe" : (quick ? "quick_search" : "search");
        Request request = new Request.Builder().url(ub.build()).tag(tag).build();
        http.searchClient().newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                boolean canceled = call.isCanceled();
                if (!canceled && attempt < SEARCH_MAX_TRANSIENT_RETRIES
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
                    AbsXml parsed = parseVod(body, source.getKey());
                    callback.onResult(parsed, parsed != null, false);
                }
            }
        });
    }

    @Override
    public JSONObject resolvePlaySync(SourceBean source, String resolvedExtend, String playFlag,
                                      String url, String requestTag) throws Exception {
        JSONObject result = new JSONObject();
        String playUrl = source.getPlayerUrl() == null ? "" : source.getPlayerUrl().trim();
        String resolvedUrl = parser.resolveKnownShareUrl(url, requestTag + "_share");
        boolean directPlayable = DefaultConfig.isVideoFormat(resolvedUrl) && playUrl.isEmpty();
        result.put("parse", BooleanUtils.toInteger(!directPlayable));
        result.put("url", resolvedUrl);
        result.put("playUrl", playUrl);
        return result;
    }

    private AbsXml parseVod(String body, String sourceKey) {
        return format == Format.XML
                ? parser.parseVodXml(body, sourceKey)
                : parser.parseVodJson(body, sourceKey);
    }
}
