package com.github.tvbox.osc.core.playback;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Resolves one opaque segment using immutable upstream state and downstream Range/UA only. */
public final class SegmentRequest {
    private final String target;
    private final Map<String, String> headers;

    private SegmentRequest(String target, Map<String, String> headers) {
        this.target = target;
        this.headers = Collections.unmodifiableMap(headers);
    }

    public static SegmentRequest create(PlaylistEntry entry, String segmentId,
                                        String downstreamRange, String downstreamUserAgent) {
        if (entry == null) throw new IllegalArgumentException("entry == null");
        String target = entry.target(segmentId);
        if (target == null || target.length() == 0) throw new IllegalArgumentException("unknown segment");
        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        for (Map.Entry<String, String> header : entry.upstreamHeaders().values().entrySet()) {
            String lower = header.getKey().toLowerCase(Locale.US);
            if ("range".equals(lower) || "user-agent".equals(lower)) continue;
            headers.put(header.getKey(), header.getValue());
        }
        if (downstreamRange != null && downstreamRange.trim().length() > 0) {
            headers.put("Range", downstreamRange.trim());
        }
        String ua = downstreamUserAgent == null ? "" : downstreamUserAgent.trim();
        if (ua.length() == 0) ua = entry.upstreamHeaders().userAgent();
        if (ua.length() > 0) headers.put("User-Agent", ua);
        return new SegmentRequest(target, headers);
    }

    public String target() { return target; }
    public Map<String, String> headers() { return headers; }
}
