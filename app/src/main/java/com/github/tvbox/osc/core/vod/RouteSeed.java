package com.github.tvbox.osc.core.vod;

import java.io.Serializable;

/**
 * Lightweight immutable route candidate passed from Search results to Detail playback
 * so already-discovered sites appear immediately with zero redundant re-probing.
 */
public final class RouteSeed implements Serializable {
    private static final long serialVersionUID = 1L;

    public final String sourceKey;
    public final String vodId;
    public final String title;
    public final String note;

    public RouteSeed(String sourceKey, String vodId, String title, String note) {
        this.sourceKey = sourceKey == null ? "" : sourceKey;
        this.vodId = vodId == null ? "" : vodId;
        this.title = title == null ? "" : title;
        this.note = note == null ? "" : note;
    }

    public boolean isValid() {
        return !sourceKey.isEmpty() && !vodId.isEmpty();
    }

    public String identityKey() {
        return sourceKey + "\u0000" + vodId;
    }
}
