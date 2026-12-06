package com.github.tvbox.osc.core.player;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlaybackObservabilityContractTest {
    @Test public void playerOriginIsStableAndLowCardinality() {
        assertEquals("ijk", PlaybackOrigin.forPlayerType(1));
        assertEquals("exo", PlaybackOrigin.forPlayerType(2));
        assertEquals("android", PlaybackOrigin.forPlayerType(0));
        assertEquals("external", PlaybackOrigin.forPlayerType(10));
        assertEquals("unknown", PlaybackOrigin.forPlayerType(-1));
    }

    @Test public void realRenderingSignalCarriesOriginThroughBothHosts() throws Exception {
        String watchdog = read("src/main/java/com/github/tvbox/osc/util/PlaybackWatchdog.java");
        assertTrue(watchdog.contains("PLAYER_FIRST_FRAME\", \"origin=\" + playerOrigin + \" signal=rendered-first-frame"));
        assertTrue(watchdog.contains("PLAYER_BUFFERING_START"));
        assertTrue(watchdog.contains("PLAYER_BUFFERING_END"));
        assertTrue(watchdog.contains("durationMs="));
        assertTrue(watchdog.contains("SystemClock.elapsedRealtime()"));
        String engine = read("src/main/java/com/github/tvbox/osc/player/session/VodPlaybackEngine.java");
        assertTrue(engine.contains("PlaybackOrigin.forPlayerType"));
        assertTrue(engine.contains("playbackWatchdog.start(expectedSessionId, playTarget, traceOrigin)"));
        assertTrue(engine.contains("PLAYER_PREPARED\", \"origin=\" + playbackOrigin"));
        for (String host : new String[]{"PlayActivity", "PlayFragment"}) {
            String source = read("src/main/java/com/github/tvbox/osc/ui/" +
                    (host.equals("PlayActivity") ? "activity/" : "fragment/") + host + ".java");
            assertTrue(source.contains("VodPlaybackEngine"));
        }
    }

    @Test public void detailAndAutomaticPreviewShareTriggerSessionWithBothPlayers() throws Exception {
        String detail = read("src/main/java/com/github/tvbox/osc/ui/activity/DetailActivity.java");
        String trace = read("src/main/java/com/github/tvbox/osc/util/PlaybackTrace.java");
        assertTrue(detail.contains("PlaybackTrace.beginTrigger"));
        assertTrue(detail.contains("jumpToPlay(true)"));
        assertTrue(trace.contains("AUTO_PREVIEW_START"));
        assertTrue(trace.contains("DETAIL_CLICK"));
        assertTrue(trace.contains("SystemClock.elapsedRealtime()"));
        assertTrue(trace.contains("String sessionId = newSessionId()"));
        assertTrue(trace.contains("TRIGGERS.link(sessionId, requestedSessionId)"));
        String engine = read("src/main/java/com/github/tvbox/osc/player/session/VodPlaybackEngine.java");
        assertTrue(engine.contains("bundle.getString(\"playbackTraceSessionId\")"));
        assertTrue(engine.contains("PlaybackTrace.begin(requestedTraceSessionId"));
        for (String host : new String[]{"PlayActivity", "PlayFragment"}) {
            String source = read("src/main/java/com/github/tvbox/osc/ui/" +
                    (host.equals("PlayActivity") ? "activity/" : "fragment/") + host + ".java");
            assertTrue(source.contains("engine.loadFromBundle("));
        }
    }

    @Test public void proxyFailuresAreSessionCorrelatedWithoutUrlsOrHeaders() throws Exception {
        String server = read("src/main/java/com/github/tvbox/osc/server/RemoteServer.java");
        String engine = read("src/main/java/com/github/tvbox/osc/server/M3u8ProxyEngine.java");
        for (String source : new String[]{server, engine}) {
            assertFalse(source.contains("PlaybackTrace.event(null, \"M3U8_PROXY"));
            assertFalse(source.contains("emit(null, \"M3U8_PROXY"));
            for (String line : source.split("\\R")) {
                if ((line.contains("PlaybackTrace.event") || line.contains("emit(")) && line.contains("M3U8_PROXY")) {
                    assertFalse(line.contains("url="));
                    assertFalse(line.contains("headers="));
                    assertFalse(line.contains("Cookie"));
                    assertFalse(line.contains("Referer"));
                }
            }
        }
        assertTrue(server.contains("traceSessionId = entry.generation().opaque()"));
        assertTrue(engine.contains("M3U8_PROXY_SEGMENT_RETRY\", \"origin=local-proxy"));
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        assertTrue(file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
