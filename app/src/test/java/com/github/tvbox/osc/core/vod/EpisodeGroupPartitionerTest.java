package com.github.tvbox.osc.core.vod;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class EpisodeGroupPartitionerTest {

    @Test
    public void partitionsForwardAndReverseWithoutBoundaryOverlap() {
        List<String> eps = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            eps.add("E" + i);
        }

        EpisodeGroupPartitioner.Partition<String> fwd = EpisodeGroupPartitioner.partition(eps, false, 25);
        assertEquals(20, fwd.groupSize);
        assertEquals(2, fwd.groups.size());
        assertEquals("1-20", fwd.groups.get(0).label);
        assertEquals("21-40", fwd.groups.get(1).label);
        assertEquals(1, fwd.activeGroupIndex);
        assertEquals(5, fwd.activeIndexInGroup);

        EpisodeGroupPartitioner.Partition<String> rev = EpisodeGroupPartitioner.partition(eps, true, 0);
        assertEquals("40-21", rev.groups.get(0).label);
        assertEquals("20-1", rev.groups.get(1).label);

        // Out-of-range index from switching to a shorter line clamps safely to 0
        EpisodeGroupPartitioner.Partition<String> clamped = EpisodeGroupPartitioner.partition(eps.subList(0, 5), false, 35);
        assertEquals(0, clamped.activeGroupIndex);
        assertEquals(0, clamped.activeIndexInGroup);
        assertEquals(0, clamped.activeAbsoluteIndex);
    }

    @Test
    public void selectsAdaptiveGroupSizesForLargeSeries() {
        assertEquals(20, EpisodeGroupPartitioner.groupSizeForTotal(40));
        assertEquals(30, EpisodeGroupPartitioner.groupSizeForTotal(120));
        assertEquals(50, EpisodeGroupPartitioner.groupSizeForTotal(350));
        assertEquals(100, EpisodeGroupPartitioner.groupSizeForTotal(600));
        assertEquals(150, EpisodeGroupPartitioner.groupSizeForTotal(1200));
        assertEquals(200, EpisodeGroupPartitioner.groupSizeForTotal(1800));
        assertEquals(300, EpisodeGroupPartitioner.groupSizeForTotal(3000));
    }
}
