package com.github.tvbox.osc.core.proxy;

import com.github.tvbox.osc.server.M3u8ProxyEngine;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class WarmCacheAndPathConfinementTest {

    @Test
    public void warmSegmentCacheEnforcesLruAndTtlAndProxyEngineServesHitWithoutUpstreamCall() {
        AtomicLong now = new AtomicLong(1_000L);
        WarmSegmentCache cache = new WarmSegmentCache(10, 8, 5_000L, now::get);
        assertTrue(cache.put("https://cdn/1.ts", new byte[]{1, 2, 3, 4}, "video/mp2t"));
        assertTrue(cache.put("https://cdn/2.ts", new byte[]{5, 6, 7, 8}, "video/mp2t"));
        assertEquals(8, cache.sizeBytes());
        // Adding 6 bytes evicts oldest entry (1.ts)
        assertTrue(cache.put("https://cdn/3.ts", new byte[]{1, 2, 3, 4, 5, 6}, "video/mp2t"));
        assertNull(cache.get("https://cdn/1.ts"));
        assertNotNull(cache.get("https://cdn/3.ts"));

        AtomicInteger upstreamCalls = new AtomicInteger(0);
        ProxyAdmissionController admission = new ProxyAdmissionController(4, 4);
        M3u8ProxyEngine engine = new M3u8ProxyEngine(1, 5000L, 100L, admission,
                (target, headers) -> {
                    upstreamCalls.incrementAndGet();
                    throw new AssertionError("Should not hit upstream on warm cache hit");
                }, now::get, (sid, ev, detail) -> {}, cache);

        M3u8ProxyEngine.Result hit = engine.open("s1", "https://cdn/3.ts", Collections.<String, String>emptyMap());
        assertEquals(200, hit.statusCode());
        assertTrue(hit.isUpstreamStream());
        assertEquals(6L, hit.contentLength());
        assertEquals(0, upstreamCalls.get());

        // Expire TTL
        now.addAndGet(6_000L);
        assertNull(cache.get("https://cdn/3.ts"));
        engine.close();
    }

    @Test
    public void pathConfinementBlocksDirectoryTraversalAndAllowsNormalSubpaths() throws IOException {
        File tmpRoot = new File(System.getProperty("java.io.tmpdir"), "box-path-test-" + System.nanoTime());
        assertTrue(tmpRoot.mkdirs());
        try {
            File ok = PathConfinement.resolveSafe(tmpRoot, "configs/my.json");
            assertNotNull(ok);
            assertTrue(ok.getPath().startsWith(tmpRoot.getCanonicalPath()));

            assertNull(PathConfinement.resolveSafe(tmpRoot, "../etc/passwd"));
            assertNull(PathConfinement.resolveSafe(tmpRoot, "a/../../outside.txt"));
            assertNull(PathConfinement.resolveSafe(tmpRoot, "bad\0name"));
            assertNotNull(PathConfinement.resolveSafe(tmpRoot, ""));
            assertFalse(PathConfinement.resolveSafe(tmpRoot, "sub/file.txt") == null);
        } finally {
            tmpRoot.delete();
        }
    }
}
