package com.github.tvbox.osc.core.player;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlaybackWatchdogContractTest {
    @Test public void livenessCannotForgeRenderingAndBothHostsUseNativeSignal() throws Exception {
        String watchdog = read("src/main/java/com/github/tvbox/osc/util/PlaybackWatchdog.java");
        String media3 = read("src/main/java/com/github/tvbox/osc/player/media3/Media3PlayerAdapter.java");
        String hostView = read("src/main/java/com/github/tvbox/osc/player/host/PlaybackHostView.java");

        assertTrue("READY must dispatch onPrepared for saved-position resume",
                media3.contains("if (playbackState == Player.STATE_READY)") && media3.contains("listener.onPrepared()"));
        int firstFrameStart = media3.indexOf("public void onRenderedFirstFrame()");
        int firstFrameEnd = media3.indexOf("public void onVideoSizeChanged", firstFrameStart);
        assertTrue(firstFrameStart >= 0 && firstFrameEnd > firstFrameStart);
        assertFalse("rendered-frame callback before READY must not consume isPreparing",
                media3.substring(firstFrameStart, firstFrameEnd).contains("isPreparing"));

        assertTrue(watchdog.contains("public void onRenderedFirstFrame()"));
        assertTrue(watchdog.contains("WATCHDOG_LIVENESS"));
        assertFalse(watchdog.contains("position > 0) {\n            markFirstFrame"));
        assertTrue(hostView.contains("if (mMediaPlayer != adapter) return;"));
        assertTrue(hostView.contains("listener.onRenderedFirstFrame()"));

        String engine = read("src/main/java/com/github/tvbox/osc/player/session/VodPlaybackEngine.java");
        assertTrue(engine.contains("setRenderedFirstFrameListener"));
        assertTrue(engine.contains("PlaybackResourceGuard.switchPlayback"));
        for (String host : new String[]{"PlayActivity", "PlayFragment"}) {
            String path = "src/main/java/com/github/tvbox/osc/ui/"
                    + (host.equals("PlayActivity") ? "activity/" : "fragment/") + host + ".java";
            String source = read(path);
            assertTrue(source.contains("new VodPlaybackEngine("));
            assertTrue(source.contains("engine.attachViews("));
        }
    }

    @Test public void systemPlayerDoesNotSynthesizeFirstFrameFromOnPrepared() throws Exception {
        String sys = read("src/main/java/com/github/tvbox/osc/player/system/SystemMediaPlayerAdapter.java");
        int start = sys.indexOf("public void onPrepared(");
        int end = sys.indexOf("private boolean hasVideoTrack()", start);
        assertTrue("onPrepared/hasVideoTrack contract not found", start >= 0 && end > start);
        String preparedBody = sys.substring(start, end);
        assertFalse("SystemMediaPlayerAdapter must wait for native MEDIA_INFO_VIDEO_RENDERING_START",
                preparedBody.contains("onFirstFrameRendered"));
        assertTrue("Audio-only tracks must report audio liveness separately",
                preparedBody.contains("onAudioPlaybackStarted"));
    }

    @Test public void audioPlaybackStartIsSeparateFromRenderedFirstFrameMeasurement() throws Exception {
        String watchdog = read("src/main/java/com/github/tvbox/osc/util/PlaybackWatchdog.java");
        int start = watchdog.indexOf("public void onAudioPlaybackStarted()");
        int end = watchdog.indexOf("public void onRenderedFirstFrame()", start);
        assertTrue(start >= 0 && end > start);
        String audio = watchdog.substring(start, end);
        assertTrue(audio.contains("WATCHDOG_LIVENESS"));
        assertTrue(audio.contains("PlaybackResourceGuard.onAudioPlaybackStarted"));
        assertFalse(audio.contains("PLAYER_FIRST_FRAME"));
        assertFalse(audio.contains("PlaybackFirstFrameEvent"));
        assertFalse(audio.contains("markFirstFrame"));

        String hostView = read("src/main/java/com/github/tvbox/osc/player/host/PlaybackHostView.java");
        assertTrue(hostView.contains("setAudioPlaybackStartedListener"));
        int baseStart = hostView.lastIndexOf("public void onAudioPlaybackStarted()");
        int baseEnd = hostView.indexOf("public void pause()", baseStart);
        assertTrue(baseStart >= 0 && baseEnd > baseStart);
        assertFalse(hostView.substring(baseStart, baseEnd).contains("renderedFirstFrameListener"));

        String engine = read("src/main/java/com/github/tvbox/osc/player/session/VodPlaybackEngine.java");
        assertTrue(engine.contains("setAudioPlaybackStartedListener"));
        assertTrue(engine.contains("playbackWatchdog.onAudioPlaybackStarted()"));
    }

    @Test public void resumePositionIsIndependentFromLivePositionUpdates() throws Exception {
        String hostView = read("src/main/java/com/github/tvbox/osc/player/host/PlaybackHostView.java");
        assertTrue(hostView.contains("protected long mResumePosition"));
        assertTrue(hostView.contains("protected boolean mResumePending"));
        int prepared = hostView.lastIndexOf("public void onPrepared() {");
        int next = hostView.indexOf("public void onFirstFrameRendered()", prepared);
        assertTrue(prepared >= 0 && next > prepared);
        String body = hostView.substring(prepared, next);
        assertTrue(body.contains("mResumePending && mResumePosition > 0"));
        assertTrue(body.contains("seekTo(mResumePosition)"));
        assertFalse(body.contains("seekTo(mCurrentPosition)"));
        assertTrue(body.contains("mResumePending = false"));
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        assertTrue("missing " + file.getPath(), file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
