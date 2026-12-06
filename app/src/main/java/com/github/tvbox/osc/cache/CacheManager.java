package com.github.tvbox.osc.cache;

import com.github.tvbox.osc.core.history.CacheValueCodec;
import com.github.tvbox.osc.data.AppDataManager;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Room-backed KV cache for playback progress and subtitle paths.
 * Uses lightweight tagged UTF-8 encoding via {@link CacheValueCodec} (with transparent fallback
 * for legacy Java-serialized rows) plus a bounded in-memory LRU read-through cache.
 */
public class CacheManager {
    private static final int MEMORY_CACHE_MAX = 256;
    private static final LinkedHashMap<String, Object> MEMORY_CACHE =
            new LinkedHashMap<String, Object>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
                    return size() > MEMORY_CACHE_MAX;
                }
            };

    public static <T> void delete(String key, T body) {
        if (key == null) return;
        synchronized (MEMORY_CACHE) {
            MEMORY_CACHE.remove(key);
        }
        Cache cache = new Cache();
        cache.key = key;
        cache.data = CacheValueCodec.encode(body);
        AppDataManager.get().getCacheDao().delete(cache);
    }

    public static <T> void save(String key, T body) {
        if (key == null) return;
        synchronized (MEMORY_CACHE) {
            if (body == null) MEMORY_CACHE.remove(key);
            else MEMORY_CACHE.put(key, body);
        }
        Cache cache = new Cache();
        cache.key = key;
        cache.data = CacheValueCodec.encode(body);
        AppDataManager.get().getCacheDao().save(cache);
    }

    public static Object getCache(String key) {
        if (key == null) return null;
        synchronized (MEMORY_CACHE) {
            if (MEMORY_CACHE.containsKey(key)) {
                return MEMORY_CACHE.get(key);
            }
        }
        Cache cache = AppDataManager.get().getCacheDao().getCache(key);
        if (cache != null && cache.data != null) {
            Object decoded = CacheValueCodec.decode(cache.data);
            if (decoded != null) {
                synchronized (MEMORY_CACHE) {
                    MEMORY_CACHE.put(key, decoded);
                }
            }
            return decoded;
        }
        return null;
    }
}
