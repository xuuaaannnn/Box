package com.github.tvbox.osc.core.config;

/**
 * Immutable network configuration value object.
 * Single source of truth for DoH DNS, proxy, logging, and HTTP timeout budgets.
 */
public final class NetworkConfig {
    public static final int DEFAULT_DOH_INDEX = 0;
    public static final long DEFAULT_CONNECT_TIMEOUT_MS = 10_000L;
    public static final long DEFAULT_READ_TIMEOUT_MS = 15_000L;
    public static final long DEFAULT_SEARCH_TIMEOUT_MS = 5_000L;

    public final int dohIndex;
    public final String proxyServer;
    public final boolean debugLogging;
    public final long connectTimeoutMs;
    public final long readTimeoutMs;
    public final long searchTimeoutMs;

    public NetworkConfig(int dohIndex,
                         String proxyServer,
                         boolean debugLogging,
                         long connectTimeoutMs,
                         long readTimeoutMs,
                         long searchTimeoutMs) {
        this.dohIndex = Math.max(0, dohIndex);
        this.proxyServer = proxyServer == null ? "" : proxyServer.trim();
        this.debugLogging = debugLogging;
        this.connectTimeoutMs = connectTimeoutMs > 0 ? connectTimeoutMs : DEFAULT_CONNECT_TIMEOUT_MS;
        this.readTimeoutMs = readTimeoutMs > 0 ? readTimeoutMs : DEFAULT_READ_TIMEOUT_MS;
        this.searchTimeoutMs = searchTimeoutMs > 0 ? searchTimeoutMs : DEFAULT_SEARCH_TIMEOUT_MS;
    }

    public static NetworkConfig defaults() {
        return new NetworkConfig(
                DEFAULT_DOH_INDEX,
                "",
                false,
                DEFAULT_CONNECT_TIMEOUT_MS,
                DEFAULT_READ_TIMEOUT_MS,
                DEFAULT_SEARCH_TIMEOUT_MS
        );
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public static final class Builder {
        private int dohIndex;
        private String proxyServer;
        private boolean debugLogging;
        private long connectTimeoutMs;
        private long readTimeoutMs;
        private long searchTimeoutMs;

        private Builder(NetworkConfig base) {
            this.dohIndex = base.dohIndex;
            this.proxyServer = base.proxyServer;
            this.debugLogging = base.debugLogging;
            this.connectTimeoutMs = base.connectTimeoutMs;
            this.readTimeoutMs = base.readTimeoutMs;
            this.searchTimeoutMs = base.searchTimeoutMs;
        }

        public Builder dohIndex(int dohIndex) {
            this.dohIndex = dohIndex;
            return this;
        }

        public Builder proxyServer(String proxyServer) {
            this.proxyServer = proxyServer;
            return this;
        }

        public Builder debugLogging(boolean debugLogging) {
            this.debugLogging = debugLogging;
            return this;
        }

        public Builder connectTimeoutMs(long connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
            return this;
        }

        public Builder readTimeoutMs(long readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
            return this;
        }

        public Builder searchTimeoutMs(long searchTimeoutMs) {
            this.searchTimeoutMs = searchTimeoutMs;
            return this;
        }

        public NetworkConfig build() {
            return new NetworkConfig(
                    dohIndex, proxyServer, debugLogging,
                    connectTimeoutMs, readTimeoutMs, searchTimeoutMs
            );
        }
    }
}
