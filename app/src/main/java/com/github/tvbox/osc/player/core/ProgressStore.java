package com.github.tvbox.osc.player.core;

/**
 * Narrow playback progress persistence port implemented over {@code WatchHistoryRepository}.
 */
public interface ProgressStore {
    void saveProgress(String key, long progressMs);

    long getSavedProgress(String key);
}
