package com.github.tvbox.osc.core.player;

/** Stable low-cardinality trace origins; never includes URLs, headers or device data. */
public final class PlaybackOrigin {
    private PlaybackOrigin() {}

    public static String forPlayerType(int playerType) {
        switch (playerType) {
            case 1: return "ijk";
            case 2: return "exo";
            case 0: return "android";
            case 3: return "ali";
            default: return playerType >= 10 ? "external" : "unknown";
        }
    }
}
