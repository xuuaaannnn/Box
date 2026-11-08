package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Hostile identity-reuse and caller-mutation probes for the atomic playlist store. */
public class PlaybackSessionAdversarialTest {
    @Test public void opaqueTokenCannotBeSharedByLiveOwners() {
        PlaybackSessionRegistry registry = new PlaybackSessionRegistry();
        PlaybackGeneration activity = registry.activate("activity", "shared-token-0001");
        try {
            registry.activate("fragment", "shared-token-0001");
            fail("an active opaque token must remain unique across Activity and Fragment");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("duplicate"));
        }
        assertTrue(registry.isActive(activity));
    }

    @Test public void opaqueTokenCannotBeReusedAfterDeactivate() {
        PlaybackSessionRegistry registry = new PlaybackSessionRegistry();
        PlaybackGeneration retired = registry.activate("activity", "retired-token-0001");
        assertTrue(registry.deactivate(retired));
        try {
            registry.activate("activity", "retired-token-0001");
            fail("reusing a retired token lets stale owner/token callbacks resolve a new generation");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("duplicate"));
        }
    }

    @Test public void playlistHeadersTargetsAndRequestAreDetachedFromEveryCallerMutation() {
        PlaybackSessionRegistry registry = new PlaybackSessionRegistry();
        PlaybackGeneration generation = registry.activate("activity", "snapshot-token-0001");
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", "ua-A");
        headers.put("Referer", "https://private.example/referer");
        headers.put("Cookie", "session=secret");
        headers.put("Range", "bytes=900-999");
        Map<String, String> targets = new HashMap<>();
        targets.put("segment-A", "https://private.example/a.ts?token=original");
        PlaylistEntry entry = registry.putIfActive(generation, "playlist-A", new HeaderSnapshot(headers), targets);
        assertNotNull(entry);

        headers.put("Referer", "https://attacker.example/");
        headers.put("Cookie", "session=poisoned");
        targets.put("segment-A", "https://attacker.example/poisoned.ts");
        targets.put("__proto__", "https://attacker.example/prototype.ts");
        assertEquals("https://private.example/referer", entry.upstreamHeaders().values().get("Referer"));
        assertEquals("session=secret", entry.upstreamHeaders().values().get("Cookie"));
        assertEquals("https://private.example/a.ts?token=original", entry.target("segment-A"));
        assertEquals(1, entry.segmentTargets().size());
        assertFalse(entry.upstreamHeaders().toString().contains("secret"));
        assertFalse(entry.upstreamHeaders().toString().contains("private.example/referer"));

        SegmentRequest request = SegmentRequest.create(entry, "segment-A", "bytes=0-1", "downstream-UA");
        assertEquals("bytes=0-1", request.headers().get("Range"));
        assertEquals("downstream-UA", request.headers().get("User-Agent"));
        assertEquals("session=secret", request.headers().get("Cookie"));
        assertImmutable(entry.segmentTargets(), "segment-A");
        assertImmutable(entry.upstreamHeaders().values(), "Referer");
        assertImmutable(request.headers(), "Cookie");
    }

    private static void assertImmutable(Map<String, String> map, String key) {
        try {
            map.put(key, "poisoned");
            fail("returned map must be structurally immutable");
        } catch (UnsupportedOperationException expected) {
            // Expected at every public snapshot boundary.
        }
    }
}
