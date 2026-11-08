package com.github.tvbox.osc.core.player;

import java.util.LinkedHashSet;
import java.util.Set;

/** Preparing IDs are the sole authority for image/network throttling. */
public final class PreparingGuardCore {
    public interface Effect {
        /** true pauses preparing resources; false restores them immediately. */
        void apply(boolean pause);
    }

    private final Set<String> activeIds = new LinkedHashSet<>();
    private final Effect effect;
    private Boolean applied;
    private boolean reconciling;
    private boolean reconcileRequested;
    private String lastEffectError = "";

    public PreparingGuardCore(Effect effect) {
        if (effect == null) throw new IllegalArgumentException("effect == null");
        this.effect = effect;
    }

    public synchronized void enter(String id) {
        requireId(id);
        activeIds.add(id);
        syncEffect();
    }

    public synchronized void switchSession(String oldId, String newId) {
        // Validate before mutating so an invalid replacement cannot strand the old applied effect.
        if (newId != null) requireId(newId);
        if (oldId != null) activeIds.remove(oldId);
        if (newId != null) activeIds.add(newId);
        syncEffect();
    }

    public synchronized void onRenderedFirstFrame(String id) {
        leave(id);
    }

    public synchronized void leave(String id) {
        if (id != null) activeIds.remove(id);
        syncEffect();
    }

    public synchronized boolean isPreparing(String id) {
        return activeIds.contains(id);
    }

    public synchronized int activeCount() {
        return activeIds.size();
    }

    public synchronized String lastEffectError() {
        return lastEffectError;
    }

    private void syncEffect() {
        reconcileRequested = true;
        if (reconciling) return;
        reconciling = true;
        try {
            while (reconcileRequested) {
                reconcileRequested = false;
                boolean desired = !activeIds.isEmpty();
                if (applied != null && applied == desired) continue;
                try {
                    effect.apply(desired);
                    // A callback may re-enter enter/leave. Record this completed effect, then
                    // loop against the authoritative ID set instead of overwriting nested state.
                    applied = desired;
                    lastEffectError = "";
                } catch (RuntimeException error) {
                    // IDs remain authoritative; the next enter/leave/first-frame retries the effect.
                    applied = null;
                    lastEffectError = error.getClass().getSimpleName();
                }
            }
        } finally {
            reconciling = false;
        }
    }

    private static void requireId(String id) {
        if (id == null || id.length() == 0) throw new IllegalArgumentException("preparing id empty");
    }
}
