package com.github.tvbox.osc.core.playback;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Playlist, headers and opaque target map are published as one immutable value, with bounded dynamic child targets for recursive sub-playlists. */
public final class PlaylistEntry {
    private static final int MAX_DYNAMIC_TARGETS = 40_000;

    private final PlaybackGeneration generation;
    private final long entryVersion;
    private final String playlist;
    private final HeaderSnapshot upstreamHeaders;
    private final Map<String, String> segmentTargets;
    private final String sourceKey;
    private final boolean preserveTimeline;
    private final ConcurrentHashMap<String, String> dynamicTargets = new ConcurrentHashMap<>();

    public PlaylistEntry(PlaybackGeneration generation, long entryVersion, String playlist,
                         HeaderSnapshot upstreamHeaders, Map<String, String> segmentTargets) {
        this(generation, entryVersion, playlist, upstreamHeaders, segmentTargets, "", false);
    }

    public PlaylistEntry(PlaybackGeneration generation, long entryVersion, String playlist,
                         HeaderSnapshot upstreamHeaders, Map<String, String> segmentTargets,
                         String sourceKey, boolean preserveTimeline) {
        if (generation == null || entryVersion <= 0 || playlist == null || upstreamHeaders == null || segmentTargets == null) {
            throw new IllegalArgumentException("invalid playlist entry");
        }
        this.generation = generation;
        this.entryVersion = entryVersion;
        this.playlist = playlist;
        this.upstreamHeaders = upstreamHeaders;
        this.segmentTargets = Collections.unmodifiableMap(new LinkedHashMap<>(segmentTargets));
        this.sourceKey = sourceKey == null ? "" : sourceKey;
        this.preserveTimeline = preserveTimeline;
    }

    public PlaybackGeneration generation() { return generation; }
    public long entryVersion() { return entryVersion; }
    public String playlist() { return playlist; }
    public HeaderSnapshot upstreamHeaders() { return upstreamHeaders; }
    public Map<String, String> segmentTargets() { return segmentTargets; }
    public String sourceKey() { return sourceKey; }
    public boolean preserveTimeline() { return preserveTimeline; }

    public String target(String segmentId) {
        if (segmentId == null) return null;
        String initial = segmentTargets.get(segmentId);
        return initial != null ? initial : dynamicTargets.get(segmentId);
    }

    public boolean registerDynamicTarget(String segmentId, String upstreamUrl) {
        if (segmentId == null || segmentId.isEmpty() || upstreamUrl == null || upstreamUrl.isEmpty()) {
            return false;
        }
        if (dynamicTargets.size() >= MAX_DYNAMIC_TARGETS) {
            return false;
        }
        dynamicTargets.putIfAbsent(segmentId, upstreamUrl);
        return true;
    }
}
