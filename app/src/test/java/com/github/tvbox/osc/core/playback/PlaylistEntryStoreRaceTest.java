package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PlaylistEntryStoreRaceTest {
    @Test public void putRemoveReadCannotResurrectOrDeleteAnotherGeneration() throws Exception {
        PlaybackSessionRegistry registry = new PlaybackSessionRegistry();
        PlaybackGeneration a = registry.activate("activity", "race-session-A");
        PlaylistEntry old = registry.putIfActive(a, "A", HeaderSnapshot.EMPTY,
                Collections.singletonMap("s", "https://a/s.ts"));
        assertNotNull(old);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger stalePuts = new AtomicInteger();
        Thread staleWriter = new Thread(() -> {
            ready.countDown();
            await(start);
            if (registry.putIfActive(a, "late-A", HeaderSnapshot.EMPTY,
                    Collections.singletonMap("s", "https://a/late.ts")) != null) stalePuts.incrementAndGet();
        });
        final boolean[] removed = new boolean[1];
        Thread staleRemover = new Thread(() -> {
            ready.countDown();
            await(start);
            removed[0] = registry.removeIfSame(a, old.entryVersion());
        });
        staleWriter.start();
        staleRemover.start();
        assertTrue(ready.await(1, TimeUnit.SECONDS));
        PlaybackGeneration b = registry.activate("activity", "race-session-B");
        PlaylistEntry current = registry.putIfActive(b, "B", HeaderSnapshot.EMPTY,
                Collections.singletonMap("s", "https://b/s.ts"));
        assertNotNull(current);
        start.countDown();
        staleWriter.join(1000);
        staleRemover.join(1000);
        assertFalse(staleWriter.isAlive());
        assertFalse(staleRemover.isAlive());
        assertEquals(0, stalePuts.get());
        assertFalse(removed[0]);
        assertEquals("B", registry.readPlaylist(b.opaque()));
        assertEquals("https://b/s.ts", registry.readTarget(b.opaque(), "s"));
        assertNull(registry.readPlaylist(a.opaque()));
    }

    @Test public void dynamicSubPlaylistTargetsStayScopedToActiveSessionGeneration() {
        PlaybackSessionRegistry registry = new PlaybackSessionRegistry();
        PlaybackGeneration gen = registry.activate("activity", "sub-playlist-sess");
        PlaylistEntry entry = registry.putIfActive(gen, "#EXTM3U\n", HeaderSnapshot.EMPTY,
                Collections.singletonMap("child0", "https://cdn.example.com/1080p/index.m3u8"),
                "cms_360", true);
        assertNotNull(entry);
        assertEquals("cms_360", entry.sourceKey());
        assertTrue(entry.preserveTimeline());
        assertTrue(entry.registerDynamicTarget("seg1", "https://cdn.example.com/1080p/seg1.ts"));
        assertEquals("https://cdn.example.com/1080p/seg1.ts", registry.readTarget(gen.opaque(), "seg1"));

        registry.deactivate(gen);
        assertNull(registry.readTarget(gen.opaque(), "seg1"));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(1, TimeUnit.SECONDS)) throw new AssertionError("barrier timeout");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }
}
