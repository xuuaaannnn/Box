package com.github.tvbox.osc.core.playback;

import java.util.Locale;

/** Opaque playback IDs remain valid even during the first milliseconds after a device reboot. */
public final class PlaybackSessionIds {
    private PlaybackSessionIds() {
    }

    public static String create(long elapsedRealtime, long sequence) {
        if (elapsedRealtime < 0) throw new IllegalArgumentException("elapsedRealtime < 0");
        if (sequence <= 0) throw new IllegalArgumentException("sequence <= 0");
        return String.format(Locale.US, "play-%012d-%06d", elapsedRealtime, sequence);
    }
}
