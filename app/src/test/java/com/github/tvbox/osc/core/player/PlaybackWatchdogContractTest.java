package com.github.tvbox.osc.core.player;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PlaybackWatchdogContractTest {
    @Test public void livenessCannotForgeRenderingAndBothHostsUseNativeSignal() throws Exception {
        String watchdog = read("src/main/java/com/github/tvbox/osc/util/PlaybackWatchdog.java");
        String exo = read("src/main/java/xyz/doikki/videoplayer/exo/ExoMediaPlayer.java");
        String base = read("src/main/java/xyz/doikki/videoplayer/player/BaseVideoView.java");
        String readyBranch = "mPlayerEventListener.onPrepared();\n                mPlayerEventListener.onInfo(MEDIA_INFO_RENDERING_START";
        assertTrue("READY must still dispatch prepared for saved-position resume", exo.contains(readyBranch));
        assertTrue(exo.contains("void onRenderedFirstFrame()"));
        int firstFrameStart = exo.indexOf("void onRenderedFirstFrame()");
        int firstFrameEnd = exo.indexOf("void onVideoSizeChanged", firstFrameStart);
        assertTrue(firstFrameStart >= 0 && firstFrameEnd > firstFrameStart);
        assertFalse("a rendered-frame callback before READY must not consume prepared",
                exo.substring(firstFrameStart, firstFrameEnd).contains("mIsPreparing"));
        assertTrue(watchdog.contains("public void onRenderedFirstFrame()"));
        assertTrue(watchdog.contains("WATCHDOG_LIVENESS"));
        assertFalse(watchdog.contains("position > 0) {\n            markFirstFrame"));
        assertTrue(base.contains("mMediaPlayer == eventPlayer"));
        assertTrue(base.contains("renderedFirstFrameListener.onRenderedFirstFrame()"));
        String engine = read("src/main/java/com/github/tvbox/osc/player/session/VodPlaybackEngine.java");
        assertTrue(engine.contains("setRenderedFirstFrameListener"));
        assertTrue(engine.contains("PlaybackResourceGuard.switchPlayback"));
        for (String host : new String[]{"PlayActivity", "PlayFragment"}) {
            String path = "src/main/java/com/github/tvbox/osc/ui/" +
                    (host.equals("PlayActivity") ? "activity/" : "fragment/") + host + ".java";
            String source = read(path);
            assertTrue(source.contains("new VodPlaybackEngine("));
            assertTrue(source.contains("engine.attachViews("));
        }
    }

    @Test public void preparedAudioCannotForgeNativeRenderingInfo() throws Exception {
        List<String> violators = new ArrayList<>();
        for (String path : new String[]{
                "src/main/java/xyz/doikki/videoplayer/ijk/IjkPlayer.java",
                "src/main/java/xyz/doikki/videoplayer/player/AndroidMediaPlayer.java"}) {
            String source = read(path);
            int start = source.indexOf("public void onPrepared(");
            int end = source.indexOf("private boolean isVideo(", start);
            assertTrue("onPrepared/isVideo contract not found in " + path, start >= 0 && end > start);
            String prepared = source.substring(start, end);
            if (prepared.contains("MEDIA_INFO_RENDERING_START")) violators.add(path);
        }
        assertTrue("prepared is not native rendering-info and must not release preparing/measure first-frame: "
                + violators, violators.isEmpty());
    }

    @Test public void androidAndIjkDoNotSynthesizeFirstFrameFromOnPrepared() throws Exception {
        for (String path : new String[]{
                "src/main/java/xyz/doikki/videoplayer/player/AndroidMediaPlayer.java",
                "src/main/java/xyz/doikki/videoplayer/ijk/IjkPlayer.java"}) {
            String source = read(path);
            int prepared = source.indexOf("public void onPrepared(");
            int nextHelper = source.indexOf("private boolean isVideo()", prepared);
            assertTrue("onPrepared/isVideo contract not found in " + path, prepared >= 0 && nextHelper > prepared);
            String preparedBody = source.substring(prepared, nextHelper);
            assertFalse(path + " must wait for native MEDIA_INFO_VIDEO_RENDERING_START, not onPrepared",
                    preparedBody.contains("MEDIA_INFO_RENDERING_START"));
        }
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
        String base = read("src/main/java/xyz/doikki/videoplayer/player/BaseVideoView.java");
        assertTrue(base.contains("setAudioPlaybackStartedListener"));
        int baseStart = base.indexOf("public void onAudioPlaybackStarted()");
        int baseEnd = base.indexOf("public void stopPlay()", baseStart);
        assertTrue(baseStart >= 0 && baseEnd > baseStart);
        assertFalse(base.substring(baseStart, baseEnd).contains("renderedFirstFrameListener"));
        String engine = read("src/main/java/com/github/tvbox/osc/player/session/VodPlaybackEngine.java");
        assertTrue(engine.contains("setAudioPlaybackStartedListener"));
        assertTrue(engine.contains("playbackWatchdog.onAudioPlaybackStarted()"));
        for (String host : new String[]{"PlayActivity", "PlayFragment"}) {
            String source = read("src/main/java/com/github/tvbox/osc/ui/"
                    + (host.equals("PlayActivity") ? "activity/" : "fragment/") + host + ".java");
            assertTrue(source.contains("new VodPlaybackEngine("));
        }
    }

    @Test public void resumePositionIsIndependentFromLivePositionUpdates() throws Exception {
        String base = read("src/main/java/xyz/doikki/videoplayer/player/BaseVideoView.java");
        assertTrue(base.contains("protected long mResumePosition"));
        assertTrue(base.contains("protected boolean mResumePending"));
        int prepared = base.indexOf("\n    public void onPrepared() {");
        assertTrue("prepared callback not found", prepared >= 0);
        int next = base.indexOf("\n    public void onAudioPlaybackStarted()", prepared);
        assertTrue(prepared >= 0 && next > prepared);
        String body = base.substring(prepared, next);
        assertTrue(body.contains("mResumePending && mResumePosition > 0"));
        assertTrue(body.contains("seekTo(mResumePosition)"));
        assertFalse(body.contains("seekTo(mCurrentPosition)"));
        assertTrue(body.contains("mResumePending = false"));
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        assertTrue(file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
