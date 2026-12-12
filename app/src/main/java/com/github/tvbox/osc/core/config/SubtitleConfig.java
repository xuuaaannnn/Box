package com.github.tvbox.osc.core.config;

/**
 * Immutable subtitle display and timing configuration.
 */
public final class SubtitleConfig {
    /** 0 indicates auto-sizing based on screen diagonal. */
    public final int textSize;
    public final int textStyle;
    public final int delayMs;

    public SubtitleConfig(int textSize, int textStyle, int delayMs) {
        this.textSize = Math.max(0, textSize);
        this.textStyle = Math.max(0, textStyle);
        this.delayMs = delayMs;
    }

    public static SubtitleConfig defaults() {
        return new SubtitleConfig(0, 0, 0);
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public static final class Builder {
        private int textSize;
        private int textStyle;
        private int delayMs;

        private Builder(SubtitleConfig base) {
            this.textSize = base.textSize;
            this.textStyle = base.textStyle;
            this.delayMs = base.delayMs;
        }

        public Builder textSize(int textSize) { this.textSize = textSize; return this; }
        public Builder textStyle(int textStyle) { this.textStyle = textStyle; return this; }
        public Builder delayMs(int delayMs) { this.delayMs = delayMs; return this; }

        public SubtitleConfig build() {
            return new SubtitleConfig(textSize, textStyle, delayMs);
        }
    }
}
