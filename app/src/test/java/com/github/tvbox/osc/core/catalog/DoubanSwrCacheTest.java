package com.github.tvbox.osc.core.catalog;

import org.junit.Test;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DoubanSwrCacheTest {

    @Test
    public void servesFreshThenStaleAndPersistsAtomicallyAcrossRestarts() {
        File tmpDir = new File(System.getProperty("java.io.tmpdir"), "box-douban-swr-" + System.nanoTime());
        AtomicLong clock = new AtomicLong(1_000_000L);
        try {
            DoubanSwrCache cache = new DoubanSwrCache(tmpDir, 60_000L, 300_000L, 8, clock::get);

            Map<String, String> q1 = new HashMap<>();
            q1.put("tags", "电影");
            q1.put("sort", "U");
            Map<String, String> q2 = new HashMap<>();
            q2.put("sort", "U");
            q2.put("tags", "电影");
            String key1 = DoubanSwrCache.cacheKeyFor("movie", 1, q1);
            String key2 = DoubanSwrCache.cacheKeyFor("movie", 1, q2);
            assertEquals("Query param order must not affect cache key", key1, key2);

            cache.put(key1, "{\"data\":[{\"title\":\"流浪地球\"}]}");

            // Fresh hit within 60s
            clock.addAndGet(30_000L);
            DoubanSwrCache.CachedPage fresh = cache.get(key1);
            assertNotNull(fresh);
            assertTrue(fresh.isFresh());
            assertTrue(fresh.payload.contains("流浪地球"));

            // New instance simulates cold restart reading from disk in stale window (90s > 60s)
            clock.addAndGet(60_000L);
            DoubanSwrCache restarted = new DoubanSwrCache(tmpDir, 60_000L, 300_000L, 8, clock::get);
            DoubanSwrCache.CachedPage stale = restarted.get(key1);
            assertNotNull(stale);
            assertFalse(stale.isFresh());
            assertEquals(DoubanSwrCache.Freshness.STALE, stale.freshness);

            // Past stale TTL -> evicted and returns null
            clock.addAndGet(400_000L);
            assertNull(restarted.get(key1));
        } finally {
            if (tmpDir.isDirectory()) {
                File[] files = tmpDir.listFiles();
                if (files != null) {
                    for (File f : files) f.delete();
                }
            }
            tmpDir.delete();
        }
    }
}
