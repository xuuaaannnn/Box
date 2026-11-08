package com.github.tvbox.osc.core.playback;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;

/** Instance-scoped subtitle ownership; equal URLs/paths never make an older load current. */
public final class SubtitleLoadGuard {
    public static final class Token {
        private final long loadId;
        private final String playbackGeneration;
        private final String cacheKey;
        private final String path;

        private Token(long loadId, String playbackGeneration, String cacheKey, String path) {
            this.loadId = loadId;
            this.playbackGeneration = playbackGeneration;
            this.cacheKey = cacheKey;
            this.path = path;
        }

        public long loadId() { return loadId; }
        public String playbackGeneration() { return playbackGeneration; }
        public String cacheKey() { return cacheKey; }
        public String path() { return path; }
    }

    private final AtomicLong ids = new AtomicLong();
    private Token active;

    public synchronized Token begin(String playbackGeneration, String cacheKey, String path) {
        if (path == null || path.length() == 0) throw new IllegalArgumentException("subtitle path empty");
        Token token = new Token(ids.incrementAndGet(), playbackGeneration == null ? "" : playbackGeneration,
                cacheKey, path);
        active = token;
        return token;
    }

    public synchronized boolean isActive(Token token) { return token != null && active == token; }

    public synchronized void invalidate() { active = null; }

    /**
     * Runs a cache publication while begin/invalidate are excluded. The target writer also
     * serializes same-target writers, so a stale rename cannot cross a newer generation's rename.
     */
    public synchronized boolean publishIfActive(Token token, SubtitleCacheWriter.PublishAction publication)
            throws IOException {
        if (token == null || publication == null || active != token) return false;
        publication.run();
        return true;
    }

    /** Production adapter: identity check and publication are one linearizable operation. */
    public SubtitleCacheWriter.Active publisher(final Token token) {
        if (token == null) throw new IllegalArgumentException("subtitle token == null");
        return new SubtitleCacheWriter.Active() {
            @Override public boolean isActive() { return SubtitleLoadGuard.this.isActive(token); }
            @Override public boolean publish(SubtitleCacheWriter.PublishAction publication) throws IOException {
                return publishIfActive(token, publication);
            }
        };
    }
}
