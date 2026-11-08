package com.github.tvbox.osc.core.playback;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Bounded trigger-to-milestone timeline using caller-provided monotonic elapsed time. */
public final class PlaybackTriggerTimeline {
    private static final Set<String> MILESTONES = new HashSet<>(Arrays.asList(
            "PLAY_INIT", "SOURCE_PLAY_START", "SOURCE_PLAY_RESULT",
            "PLAYER_PREPARED", "PLAYER_START", "PLAYER_FIRST_FRAME"));
    private final int capacity;
    private final LinkedHashMap<String, Trigger> triggers = new LinkedHashMap<>();

    private static final class Trigger {
        final String origin;
        final long startedAt;
        Trigger(String origin, long startedAt) { this.origin = origin; this.startedAt = startedAt; }
    }

    public PlaybackTriggerTimeline(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity <= 0");
        this.capacity = capacity;
    }

    public synchronized void start(String sessionId, String origin, long startedAt) {
        if (sessionId == null || sessionId.length() == 0 || origin == null || origin.length() == 0 || startedAt < 0) {
            throw new IllegalArgumentException("invalid trigger");
        }
        triggers.remove(sessionId);
        triggers.put(sessionId, new Trigger(origin, startedAt));
        while (triggers.size() > capacity) {
            Iterator<String> oldest = triggers.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }

    /** Links a fresh per-play session to the original click/preview origin without sharing its identity. */
    public synchronized void link(String sessionId, String originSessionId) {
        if (sessionId == null || sessionId.length() == 0 || originSessionId == null) {
            throw new IllegalArgumentException("invalid trigger link");
        }
        Trigger origin = triggers.get(originSessionId);
        if (origin == null) return;
        triggers.remove(sessionId);
        triggers.put(sessionId, new Trigger(origin.origin, origin.startedAt));
        while (triggers.size() > capacity) {
            Iterator<String> oldest = triggers.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }

    /** Empty for non-milestones/unknown sessions; first frame consumes its trigger exactly once. */
    public synchronized String timing(String sessionId, String event, long now) {
        Trigger trigger = triggers.get(sessionId);
        if (trigger == null || !MILESTONES.contains(event)) return "";
        long elapsed = Math.max(0L, now - trigger.startedAt);
        if ("PLAYER_FIRST_FRAME".equals(event)) triggers.remove(sessionId);
        return " trigger=" + trigger.origin + " sinceTriggerMs=" + elapsed;
    }

    public synchronized void discard(String sessionId) { triggers.remove(sessionId); }
    public synchronized int size() { return triggers.size(); }
}
