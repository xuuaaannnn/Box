package com.github.tvbox.osc.core.playback;

/** Identity captured at asynchronous ingress; never look up a replacement from a late callback. */
public final class PlaybackGeneration {
    private final String ownerId;
    private final long sequence;
    private final String opaque;

    public PlaybackGeneration(String ownerId, long sequence, String opaque) {
        if (ownerId == null || ownerId.length() == 0) throw new IllegalArgumentException("ownerId empty");
        if (sequence <= 0) throw new IllegalArgumentException("sequence <= 0");
        if (opaque == null || !opaque.matches("[A-Za-z0-9_-]{8,128}")) {
            throw new IllegalArgumentException("opaque token invalid");
        }
        this.ownerId = ownerId;
        this.sequence = sequence;
        this.opaque = opaque;
    }

    public String ownerId() { return ownerId; }
    public long sequence() { return sequence; }
    public String opaque() { return opaque; }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof PlaybackGeneration)) return false;
        PlaybackGeneration that = (PlaybackGeneration) other;
        return sequence == that.sequence && ownerId.equals(that.ownerId) && opaque.equals(that.opaque);
    }

    @Override public int hashCode() {
        int result = ownerId.hashCode();
        result = 31 * result + (int) (sequence ^ (sequence >>> 32));
        return 31 * result + opaque.hashCode();
    }

    @Override public String toString() {
        return "PlaybackGeneration{owner=" + ownerId + ", sequence=" + sequence + "}";
    }
}
