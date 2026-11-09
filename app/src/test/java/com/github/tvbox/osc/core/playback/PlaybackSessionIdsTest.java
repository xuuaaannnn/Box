package com.github.tvbox.osc.core.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlaybackSessionIdsTest {
    @Test
    public void earlyBootIdsAlwaysSatisfyOpaqueTokenContract() {
        for (long elapsed : new long[]{0, 1, 999, 50_000, 99_999}) {
            String id = PlaybackSessionIds.create(elapsed, 1);
            assertTrue(id, id.matches("[A-Za-z0-9_-]{8,128}"));
            // Constructor validation is the same boundary used by Activity/Fragment playback.
            assertEquals(id, new PlaybackGeneration("activity", 1, id).opaque());
        }
    }

    @Test
    public void sequenceKeepsIdsUniqueAtTheSameMillisecond() {
        String first = PlaybackSessionIds.create(1, 1);
        String second = PlaybackSessionIds.create(1, 2);
        assertNotEquals(first, second);
        assertEquals("play-000000000001-000001", first);
    }

    @Test(expected = IllegalArgumentException.class)
    public void negativeElapsedRealtimeIsRejected() {
        PlaybackSessionIds.create(-1, 1);
    }

    @Test(expected = IllegalArgumentException.class)
    public void nonPositiveSequenceIsRejected() {
        PlaybackSessionIds.create(0, 0);
    }
}
