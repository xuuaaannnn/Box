package com.github.tvbox.osc.core.player;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Per-play immutable HTTP configuration; contains no Media3/Android types. */
public final class ExoNetworkSnapshot {
    private final String userAgent;
    private final Map<String, String> defaultRequestProperties;
    private final String proxyHost;
    private final int proxyPort;

    public ExoNetworkSnapshot(String applicationUserAgent, Map<String, String> headers) {
        this(applicationUserAgent, headers, null, -1);
    }

    private ExoNetworkSnapshot(String applicationUserAgent, Map<String, String> headers,
                               String proxyHost, int proxyPort) {
        String ua = applicationUserAgent == null ? "" : applicationUserAgent.trim();
        LinkedHashMap<String, String> properties = new LinkedHashMap<>();
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String name = entry.getKey();
                String value = entry.getValue();
                if (name == null || value == null || name.trim().length() == 0) continue;
                String normalizedName = name.trim();
                String normalizedValue = value.trim();
                if ("user-agent".equals(normalizedName.toLowerCase(Locale.US))) {
                    if (normalizedValue.length() > 0) ua = normalizedValue;
                } else {
                    properties.put(normalizedName, normalizedValue);
                }
            }
        }
        this.userAgent = ua;
        this.defaultRequestProperties = Collections.unmodifiableMap(properties);
        this.proxyHost = proxyHost;
        this.proxyPort = proxyPort;
    }

    public ExoNetworkSnapshot withSocksProxy(String host, int port) {
        if (host == null || host.trim().length() == 0 || port <= 0 || port > 65535) {
            throw new IllegalArgumentException("invalid SOCKS proxy");
        }
        return new ExoNetworkSnapshot(userAgent, defaultRequestProperties, host.trim(), port);
    }

    public String userAgent() { return userAgent; }
    public Map<String, String> defaultRequestProperties() { return defaultRequestProperties; }
    public boolean hasProxy() { return proxyHost != null; }
    public String proxyHost() { return proxyHost; }
    public int proxyPort() { return proxyPort; }
}
