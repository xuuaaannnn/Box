package com.github.tvbox.osc.core.playback;

import java.util.List;

/**
 * Pure-Java VOD episode and segment navigation helpers shared by fullscreen Activity
 * and detail preview Fragment hosts.
 */
public final class VodEpisodeNavigator {
    private VodEpisodeNavigator() {}

    public static final class StepResult {
        public final boolean moved;
        public final int playGroup;
        public final int playIndex;

        public StepResult(boolean moved, int playGroup, int playIndex) {
            this.moved = moved;
            this.playGroup = playGroup;
            this.playIndex = playIndex;
        }
    }

    public static StepResult stepNext(int playGroup, int playIndex, int playGroupCount, int totalEpisodes) {
        int groupSize = playGroupCount <= 0 ? 1 : playGroupCount;
        int currentAbs = Math.max(0, playGroup) * groupSize + Math.max(0, playIndex);
        if (totalEpisodes <= 0 || currentAbs + 1 >= totalEpisodes) {
            return new StepResult(false, playGroup, playIndex);
        }
        int nextAbs = currentAbs + 1;
        return new StepResult(true, nextAbs / groupSize, nextAbs % groupSize);
    }

    public static StepResult stepPrevious(int playGroup, int playIndex, int playGroupCount, int totalEpisodes) {
        int groupSize = playGroupCount <= 0 ? 1 : playGroupCount;
        int currentAbs = Math.max(0, playGroup) * groupSize + Math.max(0, playIndex);
        if (totalEpisodes <= 0 || currentAbs - 1 < 0) {
            return new StepResult(false, playGroup, playIndex);
        }
        int prevAbs = currentAbs - 1;
        return new StepResult(true, prevAbs / groupSize, prevAbs % groupSize);
    }

    public static String nextSegmentUrl(List<String> segments, String currentUrl) {
        if (segments == null || currentUrl == null || segments.size() < 2) return null;
        for (int i = 0; i < segments.size() - 1; i++) {
            if (currentUrl.equals(segments.get(i))) {
                return segments.get(i + 1);
            }
        }
        return null;
    }

    public static String previousSegmentUrl(List<String> segments, String currentUrl) {
        if (segments == null || currentUrl == null || segments.size() < 2) return null;
        for (int i = 1; i < segments.size(); i++) {
            if (currentUrl.equals(segments.get(i))) {
                return segments.get(i - 1);
            }
        }
        return null;
    }

    public static String boundaryMessage(boolean isNext, boolean reverseSort) {
        if (isNext) {
            return reverseSort ? "已经是第一集了" : "已经是最后一集了";
        }
        return reverseSort ? "已经是最后一集了" : "已经是第一集了";
    }

    public static boolean isDataUriDash(String url) {
        return url != null && url.startsWith("data:application/dash+xml;base64,");
    }

    public static boolean isDashUrl(String url) {
        if (url == null) return false;
        return isDataUriDash(url) || url.contains(".mpd") || url.contains("type=mpd");
    }

    public static boolean shouldRecoverViaRemoteM3u8(String lastPlayUrl, boolean isM3u8Like) {
        return lastPlayUrl != null
                && lastPlayUrl.length() > 0
                && !lastPlayUrl.contains("://127.0.0.1/")
                && !lastPlayUrl.contains("://127.0.0.1:")
                && isM3u8Like;
    }
}
