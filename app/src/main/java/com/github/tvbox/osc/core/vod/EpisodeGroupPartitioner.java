package com.github.tvbox.osc.core.vod;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java VOD episode grouping and index mapping engine.
 * Fixes reverse-sort boundary label overlap (e.g. "40-21" and "20-1" instead of "40-20")
 * and clamps stale group/episode indices safely when switching to shorter play lines.
 */
public final class EpisodeGroupPartitioner {
    private EpisodeGroupPartitioner() {}

    public static final class Group<T> {
        public final String label;
        public final List<T> items;
        public final int startIndex;
        public final int endIndexExclusive;

        Group(String label, List<T> items, int startIndex, int endIndexExclusive) {
            this.label = label;
            this.items = items;
            this.startIndex = startIndex;
            this.endIndexExclusive = endIndexExclusive;
        }
    }

    public static final class Partition<T> {
        public final int groupSize;
        public final int activeGroupIndex;
        public final int activeIndexInGroup;
        public final int activeAbsoluteIndex;
        public final List<Group<T>> groups;

        Partition(int groupSize, int activeGroupIndex, int activeIndexInGroup,
                  int activeAbsoluteIndex, List<Group<T>> groups) {
            this.groupSize = groupSize;
            this.activeGroupIndex = activeGroupIndex;
            this.activeIndexInGroup = activeIndexInGroup;
            this.activeAbsoluteIndex = activeAbsoluteIndex;
            this.groups = groups;
        }
    }

    public static int groupSizeForTotal(int totalEpisodes) {
        if (totalEpisodes > 2500) return 300;
        if (totalEpisodes > 1500) return 200;
        if (totalEpisodes > 1000) return 150;
        if (totalEpisodes > 500) return 100;
        if (totalEpisodes > 300) return 50;
        if (totalEpisodes > 100) return 30;
        return 20;
    }

    public static <T> Partition<T> partition(List<T> episodes, boolean reverseSort, int requestedAbsoluteIndex) {
        if (episodes == null || episodes.isEmpty()) {
            return new Partition<>(20, 0, 0, 0, Collections.<Group<T>>emptyList());
        }
        int total = episodes.size();
        int groupSize = groupSizeForTotal(total);
        int clampedAbs = (requestedAbsoluteIndex >= 0 && requestedAbsoluteIndex < total) ? requestedAbsoluteIndex : 0;
        int activeGroup = clampedAbs / groupSize;
        int activeInGroup = clampedAbs % groupSize;

        int groupCount = (total + groupSize - 1) / groupSize;
        List<Group<T>> groups = new ArrayList<>(groupCount);
        for (int i = 0; i < groupCount; i++) {
            int startIdx = i * groupSize;
            int endIdx = Math.min(total, startIdx + groupSize);
            List<T> slice = new ArrayList<>(episodes.subList(startIdx, endIdx));
            String label;
            if (reverseSort) {
                int high = total - startIdx;
                int low = Math.max(1, total - endIdx + 1);
                label = high + "-" + low;
            } else {
                label = (startIdx + 1) + "-" + endIdx;
            }
            groups.add(new Group<>(label, slice, startIdx, endIdx));
        }
        return new Partition<>(groupSize, activeGroup, activeInGroup, clampedAbs, groups);
    }

    public static int clampGroupIndex(int requestedIndex, int groupSize, int groupCount) {
        if (groupSize <= 0 || groupCount <= 0) return 0;
        int idx = requestedIndex / groupSize;
        if (idx < 0) return 0;
        if (idx >= groupCount) return groupCount - 1;
        return idx;
    }
}
