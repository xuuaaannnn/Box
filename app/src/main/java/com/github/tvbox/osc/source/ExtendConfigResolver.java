package com.github.tvbox.osc.source;

import com.github.tvbox.osc.core.source.FixUrlResolver;
import com.github.tvbox.osc.network.HttpClientFactory;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.MD5;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Resolves and caches remote `ext` configuration URLs for Type-4 VOD sources without
 * blocking the UI thread or leaking unbounded cache entries.
 */
public final class ExtendConfigResolver {
    private static final int EXTEND_CACHE_MAX_ENTRIES = 128;

    private final HttpClientFactory http;
    private final Gson gson;
    private final ExecutorService ioPool;
    private final LinkedHashMap<String, String> cache =
            new LinkedHashMap<String, String>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > EXTEND_CACHE_MAX_ENTRIES;
                }
            };

    public ExtendConfigResolver(HttpClientFactory http, Gson gson, ExecutorService ioPool) {
        this.http = http;
        this.gson = gson;
        this.ioPool = ioPool;
    }

    public FixUrlResolver createResolver(String threadPrefix, long timeoutMs) {
        return new FixUrlResolver(
                ioPool,
                AppExecutors.newSingle(threadPrefix + "-wait"),
                AppExecutors.newSingleScheduled(threadPrefix + "-timeout"),
                timeoutMs,
                this::loadExtendSync);
    }

    public void resolveAsync(String extend, FixUrlResolver.Callback callback) {
        final FixUrlResolver resolver = createResolver("extend", 5_000L);
        try {
            resolver.resolve(extend, value -> {
                try {
                    callback.onResolved(value);
                } finally {
                    resolver.close();
                }
            });
        } catch (RuntimeException error) {
            resolver.close();
            throw error;
        }
    }

    public String loadExtendSync(String extend) {
        if (extend == null || !extend.startsWith("http")) return extend;
        final String key = MD5.string2MD5(extend);
        synchronized (cache) {
            String cached = cache.get(key);
            if (cached != null) {
                LOG.i("echo-extendCache hit");
                return cached;
            }
        }
        String result;
        if (extend.startsWith("http://127.0.0.1")) {
            String path = extend.replaceAll("^http.+/file/", FileUtils.getRootPath() + "/");
            path = path.replaceAll("localhost/", "/");
            result = tryMinifyJson(FileUtils.readFileToString(path, "UTF-8"));
        } else {
            result = http.getStringSync(extend, null);
            if (result == null || result.isEmpty()) return extend;
            result = tryMinifyJson(result);
        }
        synchronized (cache) {
            if (!cache.containsKey(key)) {
                cache.put(key, result);
            }
        }
        return result;
    }

    private String tryMinifyJson(String raw) {
        try {
            JsonElement jsonElement = JsonParser.parseString(raw.trim());
            return gson.toJson(jsonElement);
        } catch (Exception e) {
            return raw;
        }
    }
}
