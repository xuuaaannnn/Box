package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class PlaybackTriggerTimelineTest {
    @Test public void monotonicMilestonesCorrelateAndFirstFrameConsumesOnce() {
        PlaybackTriggerTimeline timeline = new PlaybackTriggerTimeline(2);
        timeline.start("session-a", "detail-click", 100);
        assertEquals("", timeline.timing("session-a", "DETAIL_CLICK", 100));
        assertEquals(" trigger=detail-click sinceTriggerMs=40", timeline.timing("session-a", "SOURCE_PLAY_RESULT", 140));
        assertEquals(" trigger=detail-click sinceTriggerMs=100", timeline.timing("session-a", "PLAYER_PREPARED", 200));
        assertEquals(" trigger=detail-click sinceTriggerMs=150", timeline.timing("session-a", "PLAYER_START", 250));
        assertEquals(" trigger=detail-click sinceTriggerMs=250", timeline.timing("session-a", "PLAYER_FIRST_FRAME", 350));
        assertEquals(0, timeline.size());
        assertEquals("", timeline.timing("session-a", "PLAYER_FIRST_FRAME", 351));
    }

    @Test public void retriesHaveFreshIdentitiesButShareTheOriginalMonotonicOrigin() {
        PlaybackTriggerTimeline timeline = new PlaybackTriggerTimeline(4);
        timeline.start("trigger-0001", "detail-click", 100);
        timeline.link("play-000001", "trigger-0001");
        timeline.link("play-000002", "trigger-0001");
        assertEquals(" trigger=detail-click sinceTriggerMs=20",
                timeline.timing("play-000001", "SOURCE_PLAY_RESULT", 120));
        assertEquals(" trigger=detail-click sinceTriggerMs=50",
                timeline.timing("play-000001", "PLAYER_FIRST_FRAME", 150));
        assertEquals("", timeline.timing("play-000001", "PLAYER_FIRST_FRAME", 151));
        assertEquals(" trigger=detail-click sinceTriggerMs=60",
                timeline.timing("play-000002", "PLAYER_PREPARED", 160));
        assertEquals(" trigger=detail-click sinceTriggerMs=70",
                timeline.timing("play-000002", "PLAYER_FIRST_FRAME", 170));
        timeline.discard("trigger-0001");
        assertEquals(0, timeline.size());
    }

    @Test public void automaticOriginAndCapacityAreExplicit() {
        PlaybackTriggerTimeline timeline = new PlaybackTriggerTimeline(1);
        timeline.start("a", "auto-preview", 5);
        timeline.start("b", "detail-click", 6);
        assertEquals("", timeline.timing("a", "PLAY_INIT", 7));
        assertEquals(" trigger=detail-click sinceTriggerMs=1", timeline.timing("b", "PLAY_INIT", 7));
        timeline.discard("b");
        assertEquals(0, timeline.size());
        assertTrue(timeline.timing("missing", "PLAY_INIT", 9).isEmpty());
    }
}
