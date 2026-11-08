package com.github.tvbox.osc.core.playback;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Immutable upstream headers. Sensitive values are never included in toString/URLs. */
public final class HeaderSnapshot {
    public static final HeaderSnapshot EMPTY = new HeaderSnapshot(null);
    private final Map<String, String> headers;
    private final String userAgent;

    public HeaderSnapshot(Map<String, String> input) {
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        String ua = "";
        if (input != null) {
            for (Map.Entry<String, String> entry : input.entrySet()) {
                String name = entry.getKey();
                String value = entry.getValue();
                if (name == null || name.trim().length() == 0 || value == null) continue;
                String normalizedName = name.trim();
                String normalizedValue = value.trim();
                copy.put(normalizedName, normalizedValue);
                if ("user-agent".equals(normalizedName.toLowerCase(Locale.US))) ua = normalizedValue;
            }
        }
        this.headers = Collections.unmodifiableMap(copy);
        this.userAgent = ua;
    }

    public Map<String, String> values() { return headers; }
    public String userAgent() { return userAgent; }
    public int size() { return headers.size(); }

    @Override public String toString() {
        return "HeaderSnapshot{count=" + headers.size() + ", names=" + headers.keySet() + ", values=<redacted>}";
    }
}
