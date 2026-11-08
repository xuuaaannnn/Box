package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PlaybackSessionTest {
    @Test public void activityAndFragmentShareStaleCallbackSemantics() {
        for (String host : Arrays.asList("activity", "fragment")) {
            PlaybackSessionRegistry registry = new PlaybackSessionRegistry();
            PlaybackGeneration a = registry.activate(host, "sessionA-" + host);
            PlaybackGeneration b = registry.activate(host, "sessionB-" + host);
            AtomicInteger uiEffects = new AtomicInteger();
            Map<String, String> targets = new HashMap<>();
            targets.put("segmentA", "https://a/segment.ts?sign=secret");
            assertNull(registry.putIfActive(a, "A", HeaderSnapshot.EMPTY, targets));
            for (String callback : Arrays.asList("thunder", "system-webview", "xwalk", "parser",
                    "m3u8-hop-1", "m3u8-hop-2", "ui", "first-frame", "destroy")) {
                runIfActive(registry, a, uiEffects::incrementAndGet);
                runIfActive(registry, a, () -> registry.removeIfSame(a, 1));
            }
            assertEquals(0, uiEffects.get());
            assertEquals(0, registry.entryCount());
            assertNotNull(registry.putIfActive(b, "B", HeaderSnapshot.EMPTY, targets));
            runIfActive(registry, b, uiEffects::incrementAndGet);
            assertEquals(1, uiEffects.get());
            assertFalse(registry.deactivate(a));
            assertEquals("B", registry.readPlaylist(b.opaque()));
            assertTrue(registry.deactivate(b));
            assertNull(registry.readPlaylist(b.opaque()));
        }
    }

    @Test public void duplicateOpaqueTokensCannotAliasActivityAndFragmentBeforePlaylistPublish() {
        PlaybackSessionRegistry registry = new PlaybackSessionRegistry();
        String token = "shared-playback-token";
        PlaybackGeneration activity = registry.activate("activity", token);
        try {
            registry.activate("fragment", token);
            fail("duplicate opaque token must be rejected before either owner publishes a playlist");
        } catch (IllegalArgumentException expected) {
            assertTrue(registry.isActive(activity));
            assertNull(registry.readPlaylist(token));
        }
    }

    @Test public void segmentUsesDownstreamRangeAndUpstreamSecretsWithoutLeakingThemIntoPath() {
        PlaybackSessionRegistry registry = new PlaybackSessionRegistry();
        PlaybackGeneration generation = registry.activate("activity", "opaque-playback-1");
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", " upstream-ua ");
        headers.put("Referer", "https://upstream/private-referer");
        headers.put("Cookie", "session=secret-cookie");
        headers.put("Range", "bytes=999-1000");
        Map<String, String> targets = new HashMap<>();
        targets.put("opaque-segment-1", "https://upstream/video.ts?token=secret-query");
        PlaylistEntry entry = registry.putIfActive(generation, "playlist", new HeaderSnapshot(headers), targets);
        assertNotNull(entry);
        headers.put("Cookie", "mutated-after-publish");
        targets.put("opaque-segment-1", "https://mutated-after-publish/segment.ts");
        SegmentRequest request = SegmentRequest.create(entry, "opaque-segment-1", "bytes=0-99", " ");
        assertEquals("https://upstream/video.ts?token=secret-query", request.target());
        assertEquals("bytes=0-99", request.headers().get("Range"));
        assertEquals("upstream-ua", request.headers().get("User-Agent"));
        assertEquals("https://upstream/private-referer", request.headers().get("Referer"));
        assertEquals("session=secret-cookie", request.headers().get("Cookie"));
        String path = "/m3u8-proxy/" + generation.opaque() + "/opaque-segment-1";
        assertFalse(path.contains("secret"));
        assertFalse(path.contains("Cookie"));
        assertFalse(path.contains("Referer"));
        assertFalse(entry.upstreamHeaders().toString().contains("secret-cookie"));
        assertFalse(entry.upstreamHeaders().toString().contains("private-referer"));

        SegmentRequest downstreamUa = SegmentRequest.create(entry, "opaque-segment-1", null, "player-ua");
        assertEquals("player-ua", downstreamUa.headers().get("User-Agent"));
        assertFalse(downstreamUa.headers().containsKey("Range"));
    }

    @Test public void duplicateOpaqueTokenCannotAliasActiveOwnersBeforeEitherPublishes() {
        PlaybackSessionRegistry registry = new PlaybackSessionRegistry();
        PlaybackGeneration activity = registry.activate("activity", "shared-opaque-token");
        try {
            registry.activate("fragment", "shared-opaque-token");
            fail("an opaque segment token must not alias Activity and Fragment sessions");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("duplicate"));
        }
        assertTrue(registry.isActive(activity));
        assertFalse(registry.isActive("fragment", "shared-opaque-token"));
    }

    private static void runIfActive(PlaybackSessionRegistry registry, PlaybackGeneration generation,
                                    Runnable effect) {
        if (registry.isActive(generation)) effect.run();
    }
}
