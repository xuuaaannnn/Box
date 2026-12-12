package com.github.tvbox.osc.core.history;

import java.util.Objects;

/**
 * Strongly-typed composite key identifying one episode on one concrete route.
 */
public final class EpisodeKey {
    private static final String SEP = "\u001F";

    public final String workKey;
    public final String sourceKey;
    public final String vodId;
    public final String playFlag;
    public final int episodeIndex;

    public EpisodeKey(String workKey, String sourceKey, String vodId, String playFlag, int episodeIndex) {
        this.workKey = workKey == null ? "" : workKey;
        this.sourceKey = sourceKey == null ? "" : sourceKey;
        this.vodId = vodId == null ? "" : vodId;
        this.playFlag = playFlag == null ? "" : playFlag;
        this.episodeIndex = Math.max(0, episodeIndex);
    }

    public boolean isValid() {
        return !workKey.isEmpty() && !vodId.isEmpty();
    }

    public String encode() {
        return workKey + SEP + sourceKey + SEP + vodId + SEP + playFlag + SEP + episodeIndex;
    }

    public static EpisodeKey decode(String encoded) {
        if (encoded == null || encoded.isEmpty()) return null;
        String[] parts = encoded.split(SEP, -1);
        if (parts.length != 5) return null;
        try {
            int idx = Integer.parseInt(parts[4]);
            EpisodeKey key = new EpisodeKey(parts[0], parts[1], parts[2], parts[3], idx);
            return key.isValid() ? key : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof EpisodeKey)) return false;
        EpisodeKey that = (EpisodeKey) o;
        return episodeIndex == that.episodeIndex
                && workKey.equals(that.workKey)
                && sourceKey.equals(that.sourceKey)
                && vodId.equals(that.vodId)
                && playFlag.equals(that.playFlag);
    }

    @Override
    public int hashCode() {
        return Objects.hash(workKey, sourceKey, vodId, playFlag, episodeIndex);
    }
}
