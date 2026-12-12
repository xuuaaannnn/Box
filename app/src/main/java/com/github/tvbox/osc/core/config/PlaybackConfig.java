package com.github.tvbox.osc.core.config;

/**
 * Immutable playback engine, renderer, preview, and ad-filter configuration.
 * Single source of truth replacing scattered PLAY_TYPE / PLAY_RENDER / VIDEO_PURIFY keys.
 */
public final class PlaybackConfig {
    public static final int PLAYER_SYSTEM = 0;
    public static final int PLAYER_EXO = 2;

    public static final int RENDER_TEXTURE = 0;
    public static final int RENDER_SURFACE = 1;

    public static final int BG_OFF = 0;
    public static final int BG_AUDIO = 1;
    public static final int BG_PIP = 2;

    public static final int EXO_EXT_ON = 0;
    public static final int EXO_EXT_PREFER = 1;
    public static final int EXO_EXT_OFF = 2;

    public static final int DEFAULT_SEEK_STEP_SEC = 5;

    public final int playerType;
    public final int renderType;
    public final int scaleType;
    public final int exoRendererMode;
    public final boolean showPreview;
    public final int backgroundPlayMode;
    public final boolean adPurifyEnabled;
    public final int seekStepSeconds;
    public final boolean hudTopBarVisible;
    public final boolean preferSourcePlayerType;

    public PlaybackConfig(int playerType,
                          int renderType,
                          int scaleType,
                          int exoRendererMode,
                          boolean showPreview,
                          int backgroundPlayMode,
                          boolean adPurifyEnabled,
                          int seekStepSeconds,
                          boolean hudTopBarVisible,
                          boolean preferSourcePlayerType) {
        this.playerType = normalizePlayerType(playerType);
        this.renderType = renderType == RENDER_SURFACE ? RENDER_SURFACE : RENDER_TEXTURE;
        this.scaleType = Math.max(0, Math.min(5, scaleType));
        this.exoRendererMode = (exoRendererMode < 0 || exoRendererMode > 2) ? EXO_EXT_PREFER : exoRendererMode;
        this.showPreview = showPreview;
        this.backgroundPlayMode = (backgroundPlayMode < 0 || backgroundPlayMode > 2) ? BG_OFF : backgroundPlayMode;
        this.adPurifyEnabled = adPurifyEnabled;
        this.seekStepSeconds = seekStepSeconds > 0 ? seekStepSeconds : DEFAULT_SEEK_STEP_SEC;
        this.hudTopBarVisible = hudTopBarVisible;
        this.preferSourcePlayerType = preferSourcePlayerType;
    }

    public static int normalizePlayerType(int raw) {
        if (raw >= 10) return raw; // External players (MX=10, Reex=11, Kodi=12)
        return raw == PLAYER_SYSTEM ? PLAYER_SYSTEM : PLAYER_EXO;
    }

    public static PlaybackConfig defaults() {
        return new PlaybackConfig(
                PLAYER_EXO,
                RENDER_TEXTURE,
                0,
                EXO_EXT_PREFER,
                true,
                BG_OFF,
                true,
                DEFAULT_SEEK_STEP_SEC,
                false,
                true
        );
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public static final class Builder {
        private int playerType;
        private int renderType;
        private int scaleType;
        private int exoRendererMode;
        private boolean showPreview;
        private int backgroundPlayMode;
        private boolean adPurifyEnabled;
        private int seekStepSeconds;
        private boolean hudTopBarVisible;
        private boolean preferSourcePlayerType;

        private Builder(PlaybackConfig base) {
            this.playerType = base.playerType;
            this.renderType = base.renderType;
            this.scaleType = base.scaleType;
            this.exoRendererMode = base.exoRendererMode;
            this.showPreview = base.showPreview;
            this.backgroundPlayMode = base.backgroundPlayMode;
            this.adPurifyEnabled = base.adPurifyEnabled;
            this.seekStepSeconds = base.seekStepSeconds;
            this.hudTopBarVisible = base.hudTopBarVisible;
            this.preferSourcePlayerType = base.preferSourcePlayerType;
        }

        public Builder playerType(int playerType) { this.playerType = playerType; return this; }
        public Builder renderType(int renderType) { this.renderType = renderType; return this; }
        public Builder scaleType(int scaleType) { this.scaleType = scaleType; return this; }
        public Builder exoRendererMode(int exoRendererMode) { this.exoRendererMode = exoRendererMode; return this; }
        public Builder showPreview(boolean showPreview) { this.showPreview = showPreview; return this; }
        public Builder backgroundPlayMode(int backgroundPlayMode) { this.backgroundPlayMode = backgroundPlayMode; return this; }
        public Builder adPurifyEnabled(boolean adPurifyEnabled) { this.adPurifyEnabled = adPurifyEnabled; return this; }
        public Builder seekStepSeconds(int seekStepSeconds) { this.seekStepSeconds = seekStepSeconds; return this; }
        public Builder hudTopBarVisible(boolean hudTopBarVisible) { this.hudTopBarVisible = hudTopBarVisible; return this; }
        public Builder preferSourcePlayerType(boolean preferSourcePlayerType) { this.preferSourcePlayerType = preferSourcePlayerType; return this; }

        public PlaybackConfig build() {
            return new PlaybackConfig(
                    playerType, renderType, scaleType, exoRendererMode,
                    showPreview, backgroundPlayMode, adPurifyEnabled,
                    seekStepSeconds, hudTopBarVisible, preferSourcePlayerType
            );
        }
    }
}
