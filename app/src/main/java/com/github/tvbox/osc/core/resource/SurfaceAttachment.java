package com.github.tvbox.osc.core.resource;

/** Identity-based display ownership, independent of Android Surface types. */
public final class SurfaceAttachment {
    private Object player;
    private Object displayPlayer;
    private Object displayHolder;

    /** Returns the old display player that must be detached, or null. */
    public Object attach(Object newPlayer) {
        if (newPlayer == null) throw new IllegalArgumentException("player == null");
        if (player == newPlayer) return null;
        Object old = displayPlayer;
        player = newPlayer;
        displayPlayer = null;
        displayHolder = null;
        return old;
    }

    public boolean attachDisplay(Object expectedPlayer, Object holder) {
        if (holder == null || player != expectedPlayer) return false;
        displayPlayer = expectedPlayer;
        displayHolder = holder;
        return true;
    }

    /** Only the registered holder can detach its captured player. */
    public Object destroyed(Object holder) {
        if (displayPlayer == null || displayHolder != holder) return null;
        Object old = displayPlayer;
        displayPlayer = null;
        displayHolder = null;
        if (player == old) player = null;
        return old;
    }

    public Object release() {
        Object old = displayPlayer;
        player = null;
        displayPlayer = null;
        displayHolder = null;
        return old;
    }

    public Object player() { return player; }
    public Object displayPlayer() { return displayPlayer; }
}
