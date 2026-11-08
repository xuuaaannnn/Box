package com.github.tvbox.osc.core.playback;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable output of background m3u8 purification/transformation. */
public final class PreparedPlaylist {
    public final String proxyContent;
    public final String purifiedContent;
    public final String mode;
    public final String error;
    public final int adCount;
    public final long costMs;
    public final Map<String, String> targets;

    public PreparedPlaylist(String proxyContent, String purifiedContent, String mode, String error,
                            int adCount, long costMs, Map<String, String> targets) {
        this.proxyContent = proxyContent;
        this.purifiedContent = purifiedContent;
        this.mode = mode;
        this.error = error;
        this.adCount = adCount;
        this.costMs = costMs;
        this.targets = Collections.unmodifiableMap(new LinkedHashMap<>(targets));
    }
}
