package com.github.tvbox.osc.source;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.core.search.SearchSuggestCache;
import com.github.tvbox.osc.core.search.SuggestParsers;
import com.github.tvbox.osc.network.HttpClientFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Composable online search suggestion & hot-search service.
 *
 * Encapsulates LRU session caching, 100ms typing debounce, primary (Tencent TV SmartBox) ->
 * fallback (iQIYI Suggest) provider chaining, and stale-generation cancellation.
 */
public final class SuggestService {
    private static final String SUGGEST_TAG = "rec_suggest";
    private static final int MAX_SUGGESTIONS = 50;
    private static final long DEBOUNCE_MS = 100L;

    public interface SuggestCallback {
        void onSuggestions(String query, List<String> suggestions);
    }

    public interface HotSearchCallback {
        void onHotSearchLoaded(List<String> hotKeywords);
    }

    private final HttpClientFactory http;
    private final SearchSuggestCache cache = new SearchSuggestCache();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicLong generation = new AtomicLong();
    private Runnable pendingDebounce;
    private volatile List<String> cachedHotKeywords = new ArrayList<>();

    public SuggestService(HttpClientFactory http) {
        this.http = http;
    }

    public void suggest(final String query, final List<String> recentHistory, final SuggestCallback callback) {
        cancelPendingSuggest();
        if (query == null || query.isEmpty() || callback == null) return;
        final long token = generation.incrementAndGet();
        final List<String> historyHints = SearchSuggestCache.matchHistory(query, recentHistory, 10);
        List<String> cached = cache.get(query);
        if (cached != null && !cached.isEmpty()) {
            callback.onSuggestions(query, SearchSuggestCache.mergeSuggestions(cached, historyHints, MAX_SUGGESTIONS));
            return;
        }
        if (!historyHints.isEmpty()) {
            callback.onSuggestions(query, historyHints);
        }
        pendingDebounce = () -> {
            pendingDebounce = null;
            if (generation.get() != token) return;
            fetchPrimarySuggest(token, query, historyHints, callback);
        };
        mainHandler.postDelayed(pendingDebounce, DEBOUNCE_MS);
    }

    public void cancelPendingSuggest() {
        generation.incrementAndGet();
        if (pendingDebounce != null) {
            mainHandler.removeCallbacks(pendingDebounce);
            pendingDebounce = null;
        }
        HttpClientFactory.cancelTag(http.searchClient(), SUGGEST_TAG);
    }

    public void fetchHotSearch(final HotSearchCallback callback) {
        if (callback == null) return;
        if (!cachedHotKeywords.isEmpty()) {
            callback.onHotSearchLoaded(new ArrayList<>(cachedHotKeywords));
            return;
        }
        HttpUrl url = HttpUrl.parse("https://node.video.qq.com/x/api/hot_search").newBuilder()
                .addQueryParameter("channdlId", "0")
                .addQueryParameter("_", String.valueOf(System.currentTimeMillis()))
                .build();
        Request request = new Request.Builder().url(url).tag("hot_search").build();
        http.defaultClient().newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                // Best-effort hot search list.
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response r = response) {
                    if (!r.isSuccessful() || r.body() == null) return;
                    String body = r.body().string();
                    boolean legacyBadges = Build.VERSION.SDK_INT <= Build.VERSION_CODES.N;
                    List<String> parsed = SuggestParsers.parseTencentHotSearch(body, legacyBadges, 10);
                    if (!parsed.isEmpty()) {
                        cachedHotKeywords = parsed;
                        mainHandler.post(() -> callback.onHotSearchLoaded(new ArrayList<>(parsed)));
                    }
                }
            }
        });
    }

    private void fetchPrimarySuggest(final long token, final String query,
                                     final List<String> historyHints, final SuggestCallback callback) {
        HttpUrl url = HttpUrl.parse("https://tv.aiseet.atianqi.com/i-tvbin/qtv_video/search/get_search_smart_box")
                .newBuilder()
                .addQueryParameter("format", "json")
                .addQueryParameter("page_num", "0")
                .addQueryParameter("page_size", String.valueOf(MAX_SUGGESTIONS))
                .addQueryParameter("key", query)
                .build();
        Request request = new Request.Builder().url(url).tag(SUGGEST_TAG).build();
        http.searchClient().newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                if (call.isCanceled() || generation.get() != token) return;
                fetchFallbackSuggest(token, query, historyHints, callback);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                String body = "";
                try (Response r = response) {
                    if (r.isSuccessful() && r.body() != null) {
                        body = r.body().string();
                    }
                }
                if (generation.get() != token) return;
                List<String> online = SuggestParsers.parseTencentSmartBox(body, MAX_SUGGESTIONS);
                if (!online.isEmpty()) {
                    cache.put(query, online);
                    List<String> merged = SearchSuggestCache.mergeSuggestions(online, historyHints, MAX_SUGGESTIONS);
                    mainHandler.post(() -> {
                        if (generation.get() == token) {
                            callback.onSuggestions(query, merged);
                        }
                    });
                } else {
                    fetchFallbackSuggest(token, query, historyHints, callback);
                }
            }
        });
    }

    private void fetchFallbackSuggest(final long token, final String query,
                                      final List<String> historyHints, final SuggestCallback callback) {
        HttpUrl url = HttpUrl.parse("https://suggest.video.iqiyi.com/")
                .newBuilder()
                .addQueryParameter("if", "mobile")
                .addQueryParameter("key", query)
                .build();
        Request request = new Request.Builder().url(url).tag(SUGGEST_TAG).build();
        http.searchClient().newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                // Keep existing history hints intact on fallback failure.
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                String body = "";
                try (Response r = response) {
                    if (r.isSuccessful() && r.body() != null) {
                        body = r.body().string();
                    }
                }
                if (generation.get() != token) return;
                List<String> online = SuggestParsers.parseIqiyiSuggest(body, MAX_SUGGESTIONS);
                if (!online.isEmpty()) {
                    cache.put(query, online);
                    List<String> merged = SearchSuggestCache.mergeSuggestions(online, historyHints, MAX_SUGGESTIONS);
                    mainHandler.post(() -> {
                        if (generation.get() == token) {
                            callback.onSuggestions(query, merged);
                        }
                    });
                }
            }
        });
    }
}
