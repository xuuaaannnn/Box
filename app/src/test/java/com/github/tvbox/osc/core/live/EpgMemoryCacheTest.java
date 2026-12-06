package com.github.tvbox.osc.core.live;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class EpgMemoryCacheTest {

    @Test
    public void evictsLeastRecentlyUsedAndExpiresAfterTtl() {
        EpgMemoryCache<String> cache = new EpgMemoryCache<>(2, 1_000L);
        cache.put("k1", "v1", 100L);
        cache.put("k2", "v2", 100L);
        // Touch k1 so k2 becomes least recently used
        assertEquals("v1", cache.get("k1", 200L));
        cache.put("k3", "v3", 300L);

        assertEquals(2, cache.size());
        assertNull(cache.get("k2", 350L));
        assertEquals("v1", cache.get("k1", 350L));
        assertEquals("v3", cache.get("k3", 350L));

        // k1 expires at 1100ms, k3 remains fresh until 1300ms
        assertFalse(cache.containsFresh("k1", 1_100L));
        assertTrue(cache.containsFresh("k3", 1_100L));
        assertNull(cache.get("k3", 1_300L));
    }
}
