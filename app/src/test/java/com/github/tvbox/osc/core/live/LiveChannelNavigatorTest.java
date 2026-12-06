package com.github.tvbox.osc.core.live;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class LiveChannelNavigatorTest {

    @Test
    public void crossGroupStepSkipsLockedGroupsAndNeverInfiniteLoops() {
        // Single unlocked group + locked group must wrap within group 0 instead of looping forever
        List<LiveChannelNavigator.GroupDescriptor> oneUnlocked = Arrays.asList(
                new LiveChannelNavigator.GroupDescriptor(3, false),
                new LiveChannelNavigator.GroupDescriptor(5, true));
        LiveChannelNavigator.ChannelPos wrappedNext = LiveChannelNavigator.stepChannel(oneUnlocked, 0, 2, 1, true);
        assertNotNull(wrappedNext);
        assertEquals(0, wrappedNext.groupIndex);
        assertEquals(0, wrappedNext.channelIndex);

        LiveChannelNavigator.ChannelPos wrappedPrev = LiveChannelNavigator.stepChannel(oneUnlocked, 0, 0, -1, true);
        assertNotNull(wrappedPrev);
        assertEquals(0, wrappedPrev.groupIndex);
        assertEquals(2, wrappedPrev.channelIndex);

        // Single group alone with crossGroup=true also terminates cleanly
        List<LiveChannelNavigator.GroupDescriptor> single = Collections.singletonList(
                new LiveChannelNavigator.GroupDescriptor(2, false));
        LiveChannelNavigator.ChannelPos singleWrap = LiveChannelNavigator.stepChannel(single, 0, 1, 1, true);
        assertEquals(0, singleWrap.groupIndex);
        assertEquals(0, singleWrap.channelIndex);

        // Multiple unlocked groups skip locked group in the middle
        List<LiveChannelNavigator.GroupDescriptor> multi = Arrays.asList(
                new LiveChannelNavigator.GroupDescriptor(2, false),
                new LiveChannelNavigator.GroupDescriptor(4, true),
                new LiveChannelNavigator.GroupDescriptor(3, false));
        LiveChannelNavigator.ChannelPos jumped = LiveChannelNavigator.stepChannel(multi, 0, 1, 1, true);
        assertEquals(2, jumped.groupIndex);
        assertEquals(0, jumped.channelIndex);

        LiveChannelNavigator.ChannelPos jumpedBack = LiveChannelNavigator.stepChannel(multi, 2, 0, -1, true);
        assertEquals(0, jumpedBack.groupIndex);
        assertEquals(1, jumpedBack.channelIndex);
    }

    @Test
    public void resolvesChannelNumbersBoundsSafelyAndTimeshiftModesCleanly() {
        List<LiveChannelNavigator.GroupDescriptor> groups = Arrays.asList(
                new LiveChannelNavigator.GroupDescriptor(3, false),
                new LiveChannelNavigator.GroupDescriptor(5, true),
                new LiveChannelNavigator.GroupDescriptor(2, false));
        LiveChannelNavigator.ChannelPos ch1 = LiveChannelNavigator.resolveChannelNumber(groups, 1);
        assertEquals(0, ch1.groupIndex);
        assertEquals(0, ch1.channelIndex);

        LiveChannelNavigator.ChannelPos ch4 = LiveChannelNavigator.resolveChannelNumber(groups, 4);
        assertEquals(2, ch4.groupIndex);
        assertEquals(0, ch4.channelIndex);

        assertNull(LiveChannelNavigator.resolveChannelNumber(groups, 999));
        assertNull(LiveChannelNavigator.resolveChannelNumber(groups, 0));

        assertFalse(LiveChannelNavigator.shouldAdvanceChannelAfterSourceTimeout(1, 3));
        assertTrue(LiveChannelNavigator.shouldAdvanceChannelAfterSourceTimeout(3, 3));

        assertEquals(LiveChannelNavigator.TimeshiftAction.IGNORE_FUTURE,
                LiveChannelNavigator.selectTimeshiftAction(100L, 200L, 300L));
        assertEquals(LiveChannelNavigator.TimeshiftAction.PLAY_LIVE,
                LiveChannelNavigator.selectTimeshiftAction(250L, 200L, 300L));
        assertEquals(LiveChannelNavigator.TimeshiftAction.PLAY_TIMESHIFT,
                LiveChannelNavigator.selectTimeshiftAction(350L, 200L, 300L));
    }
}
