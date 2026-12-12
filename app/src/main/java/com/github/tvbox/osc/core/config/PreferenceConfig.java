package com.github.tvbox.osc.core.config;

/**
 * Immutable user preference configuration (history cap, locale, low-end override, remote push target).
 */
public final class PreferenceConfig {
    public static final int[] HISTORY_LIMIT_TIERS = {20, 40, 60, 80, 100};
    public static final int DEFAULT_HISTORY_LIMIT_INDEX = 4; // 100 items
    public static final String LOCALE_ZH = "zh";
    public static final String LOCALE_EN = "";
    public static final int SEARCH_VIEW_LIST = 0;
    public static final int SEARCH_VIEW_GRID = 1;

    public final int historyLimitIndex;
    public final String localeCode;
    public final boolean lowEndMode;
    public final String pushTargetHost;
    public final String pushTargetPort;
    public final int searchViewMode;

    public PreferenceConfig(int historyLimitIndex,
                            String localeCode,
                            boolean lowEndMode,
                            String pushTargetHost,
                            String pushTargetPort,
                            int searchViewMode) {
        this.historyLimitIndex = (historyLimitIndex < 0 || historyLimitIndex >= HISTORY_LIMIT_TIERS.length)
                ? DEFAULT_HISTORY_LIMIT_INDEX
                : historyLimitIndex;
        this.localeCode = LOCALE_ZH.equals(localeCode) ? LOCALE_ZH : LOCALE_EN;
        this.lowEndMode = lowEndMode;
        this.pushTargetHost = pushTargetHost == null ? "" : pushTargetHost.trim();
        this.pushTargetPort = pushTargetPort == null ? "" : pushTargetPort.trim();
        this.searchViewMode = searchViewMode == SEARCH_VIEW_LIST ? SEARCH_VIEW_LIST : SEARCH_VIEW_GRID;
    }

    public static PreferenceConfig defaults() {
        return new PreferenceConfig(
                DEFAULT_HISTORY_LIMIT_INDEX,
                LOCALE_ZH,
                false,
                "",
                "",
                SEARCH_VIEW_GRID
        );
    }

    public int historyLimitCount() {
        return HISTORY_LIMIT_TIERS[historyLimitIndex];
    }

    public boolean isChinese() {
        return LOCALE_ZH.equals(localeCode);
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public static final class Builder {
        private int historyLimitIndex;
        private String localeCode;
        private boolean lowEndMode;
        private String pushTargetHost;
        private String pushTargetPort;
        private int searchViewMode;

        private Builder(PreferenceConfig base) {
            this.historyLimitIndex = base.historyLimitIndex;
            this.localeCode = base.localeCode;
            this.lowEndMode = base.lowEndMode;
            this.pushTargetHost = base.pushTargetHost;
            this.pushTargetPort = base.pushTargetPort;
            this.searchViewMode = base.searchViewMode;
        }

        public Builder historyLimitIndex(int index) { this.historyLimitIndex = index; return this; }
        public Builder localeCode(String localeCode) { this.localeCode = localeCode; return this; }
        public Builder lowEndMode(boolean lowEndMode) { this.lowEndMode = lowEndMode; return this; }
        public Builder pushTargetHost(String host) { this.pushTargetHost = host; return this; }
        public Builder pushTargetPort(String port) { this.pushTargetPort = port; return this; }
        public Builder searchViewMode(int mode) { this.searchViewMode = mode; return this; }

        public PreferenceConfig build() {
            return new PreferenceConfig(
                    historyLimitIndex, localeCode, lowEndMode,
                    pushTargetHost, pushTargetPort, searchViewMode
            );
        }
    }
}
