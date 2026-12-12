package com.github.tvbox.osc.base;

/**
 * Marker interface for single-task Activities that should finish any prior PiP instance
 * before relaunching, avoiding upward imports from {@code base/} into {@code ui/}.
 */
public interface PipSingleTaskActivity {
}
