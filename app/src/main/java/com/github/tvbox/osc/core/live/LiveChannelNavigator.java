package com.github.tvbox.osc.core.live;

import java.util.List;

/**
 * Pure-Java Live TV channel navigation, numeric channel lookup, source failover,
 * and EPG timeshift mode rules.
 * Guarantees termination when crossing locked/empty groups and bounds-checked lookups.
 */
public final class LiveChannelNavigator {
    private LiveChannelNavigator() {}

    public static final class GroupDescriptor {
        public final int channelCount;
        public final boolean locked;

        public GroupDescriptor(int channelCount, boolean locked) {
            this.channelCount = Math.max(0, channelCount);
            this.locked = locked;
        }
    }

    public static final class ChannelPos {
        public final int groupIndex;
        public final int channelIndex;

        public ChannelPos(int groupIndex, int channelIndex) {
            this.groupIndex = groupIndex;
            this.channelIndex = channelIndex;
        }
    }

    public enum TimeshiftAction {
        IGNORE_FUTURE,
        PLAY_LIVE,
        PLAY_TIMESHIFT
    }

    /**
     * Computes next or previous channel position, skipping locked or empty groups safely
     * when crossGroup is enabled (never infinite-loops even with 1 group or all other groups locked).
     */
    public static ChannelPos stepChannel(List<GroupDescriptor> groups, int currentGroup, int currentChannel,
                                         int direction, boolean crossGroup) {
        if (groups == null || groups.isEmpty()) return null;
        int groupCount = groups.size();
        int groupIndex = clamp(currentGroup, 0, groupCount - 1);
        GroupDescriptor cur = groups.get(groupIndex);
        int curSize = cur == null ? 0 : cur.channelCount;

        if (direction >= 0) {
            int nextChannel = currentChannel + 1;
            if (curSize > 0 && nextChannel < curSize) {
                return new ChannelPos(groupIndex, nextChannel);
            }
            if (crossGroup) {
                int targetGroup = findAdjacentPlayableGroup(groups, groupIndex, 1);
                if (targetGroup >= 0) {
                    return new ChannelPos(targetGroup, 0);
                }
            }
            return curSize > 0 ? new ChannelPos(groupIndex, 0) : null;
        } else {
            int prevChannel = currentChannel - 1;
            if (curSize > 0 && prevChannel >= 0) {
                return new ChannelPos(groupIndex, Math.min(prevChannel, curSize - 1));
            }
            if (crossGroup) {
                int targetGroup = findAdjacentPlayableGroup(groups, groupIndex, -1);
                if (targetGroup >= 0) {
                    int targetSize = groups.get(targetGroup).channelCount;
                    return new ChannelPos(targetGroup, Math.max(0, targetSize - 1));
                }
            }
            return curSize > 0 ? new ChannelPos(groupIndex, curSize - 1) : null;
        }
    }

    /**
     * Resolves a 1-based remote numeric channel entry across all unlocked groups safely.
     */
    public static ChannelPos resolveChannelNumber(List<GroupDescriptor> groups, int channelNumber) {
        if (groups == null || groups.isEmpty() || channelNumber <= 0) return null;
        int cursor = 1;
        for (int g = 0; g < groups.size(); g++) {
            GroupDescriptor desc = groups.get(g);
            if (desc == null || desc.locked || desc.channelCount <= 0) continue;
            int max = cursor + desc.channelCount - 1;
            if (channelNumber >= cursor && channelNumber <= max) {
                return new ChannelPos(g, channelNumber - cursor);
            }
            cursor = max + 1;
        }
        return null;
    }

    /**
     * Returns true when all sources on the current channel have timed out and failover should
     * advance to the next channel instead of looping on the same channel.
     */
    public static boolean shouldAdvanceChannelAfterSourceTimeout(int attemptedSources, int totalSources) {
        return totalSources <= 1 || attemptedSources >= totalSources;
    }

    /**
     * Determines what clicking an EPG item should do based on current time vs program window.
     */
    public static TimeshiftAction selectTimeshiftAction(long nowMs, long startMs, long endMs) {
        if (nowMs < startMs) return TimeshiftAction.IGNORE_FUTURE;
        if (nowMs <= endMs) return TimeshiftAction.PLAY_LIVE;
        return TimeshiftAction.PLAY_TIMESHIFT;
    }

    private static int findAdjacentPlayableGroup(List<GroupDescriptor> groups, int startGroup, int step) {
        int n = groups.size();
        for (int offset = 1; offset < n; offset++) {
            int idx = ((startGroup + step * offset) % n + n) % n;
            GroupDescriptor desc = groups.get(idx);
            if (desc != null && !desc.locked && desc.channelCount > 0) {
                return idx;
            }
        }
        return -1;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
