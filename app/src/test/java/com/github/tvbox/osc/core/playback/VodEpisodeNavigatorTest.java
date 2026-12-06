package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class VodEpisodeNavigatorTest {

    @Test
    public void stepsAcrossGroupsAndStopsAtBounds() {
        VodEpisodeNavigator.StepResult s1 = VodEpisodeNavigator.stepNext(0, 19, 20, 45);
        assertTrue(s1.moved);
        assertEquals(1, s1.playGroup);
        assertEquals(0, s1.playIndex);

        VodEpisodeNavigator.StepResult s2 = VodEpisodeNavigator.stepNext(2, 4, 20, 45);
        assertFalse(s2.moved);

        VodEpisodeNavigator.StepResult p1 = VodEpisodeNavigator.stepPrevious(1, 0, 20, 45);
        assertTrue(p1.moved);
        assertEquals(0, p1.playGroup);
        assertEquals(19, p1.playIndex);

        VodEpisodeNavigator.StepResult p0 = VodEpisodeNavigator.stepPrevious(0, 0, 20, 45);
        assertFalse(p0.moved);
    }

    @Test
    public void handlesSegmentsDashAndRecoveryHelpers() {
        List<String> segs = Arrays.asList("https://a/1.mp4", "https://a/2.mp4", "https://a/3.mp4");
        assertEquals("https://a/2.mp4", VodEpisodeNavigator.nextSegmentUrl(segs, "https://a/1.mp4"));
        assertNull(VodEpisodeNavigator.nextSegmentUrl(segs, "https://a/3.mp4"));
        assertEquals("https://a/2.mp4", VodEpisodeNavigator.previousSegmentUrl(segs, "https://a/3.mp4"));
        assertNull(VodEpisodeNavigator.previousSegmentUrl(segs, "https://a/1.mp4"));

        assertEquals("已经是第一集了", VodEpisodeNavigator.boundaryMessage(true, true));
        assertEquals("已经是最后一集了", VodEpisodeNavigator.boundaryMessage(true, false));
        assertTrue(VodEpisodeNavigator.isDashUrl("data:application/dash+xml;base64,abc"));
        assertTrue(VodEpisodeNavigator.isDashUrl("https://cdn.example/live.mpd"));
        assertFalse(VodEpisodeNavigator.isDashUrl("https://cdn.example/index.m3u8"));
        assertTrue(VodEpisodeNavigator.shouldRecoverViaRemoteM3u8("https://cdn.example/a.m3u8", true));
        assertFalse(VodEpisodeNavigator.shouldRecoverViaRemoteM3u8("http://127.0.0.1:9978/m3u8/1.m3u8", true));
    }
}
