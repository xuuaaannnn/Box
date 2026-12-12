package com.github.tvbox.osc.player.controller;

/**
 * Host capability implemented by Activities supporting inline-preview-to-fullscreen toggling,
 * decoupling {@link VodController} from concrete {@code ui.activity.*} classes.
 */
public interface FullscreenToggleHost {
    void toggleFullPreview();
}
