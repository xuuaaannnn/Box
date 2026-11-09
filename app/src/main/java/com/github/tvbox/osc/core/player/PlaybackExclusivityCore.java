package com.github.tvbox.osc.core.player;

import java.util.LinkedHashSet;
import java.util.Set;

/** Owns background-resource suspension for the whole playback session, not only first frame. */
public final class PlaybackExclusivityCore {
    public interface Effect {
        void apply(boolean exclusive);
    }

    private final Set<String> sessions = new LinkedHashSet<>();
    private final Effect effect;
    private Boolean applied;
    private boolean reconciling;
    private boolean reconcileRequested;
    private String lastEffectError = "";

    public PlaybackExclusivityCore(Effect effect) {
        if (effect == null) throw new IllegalArgumentException("effect == null");
        this.effect = effect;
    }

    public synchronized void enter(String session) {
        requireSession(session);
        sessions.add(session);
        reconcile();
    }

    public synchronized void switchSession(String previous, String current) {
        if (current != null) requireSession(current);
        if (previous != null) sessions.remove(previous);
        if (current != null) sessions.add(current);
        reconcile();
    }

    public synchronized void leave(String session) {
        if (session != null) sessions.remove(session);
        reconcile();
    }

    /** Rendering or audio readiness must not resume unrelated background work. */
    public synchronized void onPlaybackReady(String session) {
        // Deliberately no leave(): exclusive mode ends at playback teardown.
    }

    public synchronized boolean isExclusive() {
        return !sessions.isEmpty();
    }

    public synchronized int activeCount() {
        return sessions.size();
    }

    public synchronized String lastEffectError() {
        return lastEffectError;
    }

    private void reconcile() {
        reconcileRequested = true;
        if (reconciling) return;
        reconciling = true;
        try {
            while (reconcileRequested) {
                reconcileRequested = false;
                boolean desired = !sessions.isEmpty();
                if (applied != null && applied == desired) continue;
                try {
                    effect.apply(desired);
                    applied = desired;
                    lastEffectError = "";
                } catch (RuntimeException error) {
                    // The session set remains authoritative; retry on the next boundary.
                    applied = null;
                    lastEffectError = error.getClass().getSimpleName();
                }
            }
        } finally {
            reconciling = false;
        }
    }

    private static void requireSession(String session) {
        if (session == null || session.length() == 0) {
            throw new IllegalArgumentException("playback session empty");
        }
    }
}
