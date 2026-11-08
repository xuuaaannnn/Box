package com.github.tvbox.osc.core.playback;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Playlist, headers and opaque target map are published as one immutable value. */
public final class PlaylistEntry {
    private final PlaybackGeneration generation;
    private final long entryVersion;
    private final String playlist;
    private final HeaderSnapshot upstreamHeaders;
    private final Map<String, String> segmentTargets;

    public PlaylistEntry(PlaybackGeneration generation, long entryVersion, String playlist,
                         HeaderSnapshot upstreamHeaders, Map<String, String> segmentTargets) {
        if (generation == null || entryVersion <= 0 || playlist == null || upstreamHeaders == null || segmentTargets == null) {
            throw new IllegalArgumentException("invalid playlist entry");
        }
        this.generation = generation;
        this.entryVersion = entryVersion;
        this.playlist = playlist;
        this.upstreamHeaders = upstreamHeaders;
        this.segmentTargets = Collections.unmodifiableMap(new LinkedHashMap<>(segmentTargets));
    }

    public PlaybackGeneration generation() { return generation; }
    public long entryVersion() { return entryVersion; }
    public String playlist() { return playlist; }
    public HeaderSnapshot upstreamHeaders() { return upstreamHeaders; }
    public Map<String, String> segmentTargets() { return segmentTargets; }
    public String target(String segmentId) { return segmentTargets.get(segmentId); }
}
