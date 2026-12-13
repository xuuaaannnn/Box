package com.github.tvbox.osc.core.playback;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Shared Activity/Fragment generation semantics and atomic active-entry store. */
public final class PlaybackSessionRegistry {
    private final Map<String, PlaybackGeneration> activeByOwner = new HashMap<>();
    private final Map<String, PlaylistEntry> entries = new HashMap<>();
    private final Map<String, Long> sequences = new HashMap<>();
    private final Set<String> reservedTokens = new HashSet<>();
    private final AtomicLong entryVersions = new AtomicLong();

    public synchronized PlaybackGeneration activate(String ownerId, String opaqueToken) {
        // Reusing an opaque token is forbidden even across owners; fail before changing active state.
        if (reservedTokens.contains(opaqueToken)) {
            throw new IllegalArgumentException("duplicate opaque playback token");
        }
        Long previous = sequences.get(ownerId);
        long next = previous == null ? 1L : previous + 1L;
        PlaybackGeneration generation = new PlaybackGeneration(ownerId, next, opaqueToken);
        // Reservation is permanent: neither a live owner nor a retired tombstone can be aliased.
        reservedTokens.add(opaqueToken);
        PlaybackGeneration old = activeByOwner.put(ownerId, generation);
        sequences.put(ownerId, next);
        if (old != null) entries.remove(old.opaque());
        return generation;
    }

    public synchronized boolean isActive(PlaybackGeneration generation) {
        return generation != null && generation.equals(activeByOwner.get(generation.ownerId()));
    }

    public synchronized boolean isActive(String ownerId, String opaqueToken) {
        return findActive(ownerId, opaqueToken) != null;
    }

    public synchronized PlaybackGeneration findActive(String ownerId, String opaqueToken) {
        PlaybackGeneration active = activeByOwner.get(ownerId);
        return active != null && active.opaque().equals(opaqueToken) ? active : null;
    }

    public synchronized PlaylistEntry putIfActive(PlaybackGeneration generation, String playlist,
                                                  HeaderSnapshot headers, Map<String, String> targets) {
        return putIfActive(generation, playlist, headers, targets, "", false);
    }

    public synchronized PlaylistEntry putIfActive(PlaybackGeneration generation, String playlist,
                                                  HeaderSnapshot headers, Map<String, String> targets,
                                                  String sourceKey, boolean preserveTimeline) {
        if (!isActive(generation)) return null;
        PlaylistEntry entry = new PlaylistEntry(generation, entryVersions.incrementAndGet(),
                playlist, headers, targets, sourceKey, preserveTimeline);
        entries.put(generation.opaque(), entry);
        return entry;
    }

    public synchronized boolean putIfActive(PlaylistEntry entry) {
        if (entry == null || !isActive(entry.generation())) return false;
        entries.put(entry.generation().opaque(), entry);
        return true;
    }

    public synchronized boolean removeIfSame(PlaybackGeneration generation, long entryVersion) {
        if (generation == null) return false;
        PlaylistEntry entry = entries.get(generation.opaque());
        if (entry == null || entry.entryVersion() != entryVersion || !entry.generation().equals(generation)) return false;
        entries.remove(generation.opaque());
        return true;
    }

    public synchronized boolean deactivate(PlaybackGeneration generation) {
        if (!isActive(generation)) return false;
        activeByOwner.remove(generation.ownerId());
        entries.remove(generation.opaque());
        return true;
    }

    public synchronized PlaylistEntry readEntry(String opaqueToken) {
        PlaylistEntry entry = entries.get(opaqueToken);
        return entry != null && isActive(entry.generation()) ? entry : null;
    }

    public synchronized String readPlaylist(String opaqueToken) {
        PlaylistEntry entry = readEntry(opaqueToken);
        return entry == null ? null : entry.playlist();
    }

    public synchronized String readTarget(String opaqueToken, String segmentId) {
        PlaylistEntry entry = readEntry(opaqueToken);
        return entry == null || segmentId == null ? null : entry.target(segmentId);
    }

    public synchronized int entryCount() { return entries.size(); }
}
