package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlaybackUiContractTest {
    @Test public void activityAndFragmentBindLateCallbacksToCapturedGeneration() throws Exception {
        for (String path : new String[]{
                "src/main/java/com/github/tvbox/osc/ui/activity/PlayActivity.java",
                "src/main/java/com/github/tvbox/osc/ui/fragment/PlayFragment.java"}) {
            String source = read(path);
            assertTrue(source.contains("playUrl(String expectedSessionId"));
            assertTrue(source.contains("startPlayUrl(String expectedSessionId"));
            assertTrue(source.contains("thunderSessionId"));
            assertTrue(source.contains("SourceViewModel.PLAY_SESSION_KEY"));
            assertTrue(source.contains("isPlaybackActive(expectedSessionId)"));
            assertTrue(source.contains("MediaResolveCoordinator"));
            assertFalse(source.contains("SuperParse.stopJsonJx();"));
            assertFalse(source.contains(".tag(\"m3u8-1\")"));
            assertFalse(source.contains(".tag(\"m3u8-2\")"));
        }
        String resolver = read("src/main/java/com/github/tvbox/osc/player/session/MediaResolveCoordinator.java");
        assertTrue(resolver.contains("parseSessionId"));
        assertTrue(resolver.contains("SysWebClient(String sessionId)"));
        assertTrue(resolver.contains("XWalkWebClient(XWalkView view, String sessionId)"));
        assertTrue(resolver.contains("host.isSessionActive(parseSessionId)"));
        assertTrue(resolver.contains("host.isSessionActive(expectedSessionId)"));
        assertTrue(resolver.contains("host.isSessionActive(sessionId)"));
        assertFalse(resolver.contains("SuperParse.stopJsonJx();"));
        String server = read("src/main/java/com/github/tvbox/osc/server/RemoteServer.java");
        assertFalse(server.contains("m3u8Sessions.put"));
        assertFalse(server.contains("session.getParms().get(\"url\")"));
        assertTrue(server.contains("SegmentRequest.create"));
        assertTrue(server.contains("PLAYBACK_SESSIONS.putIfActive"));
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        assertTrue(file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
