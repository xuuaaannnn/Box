package com.github.tvbox.osc.util;

import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.core.playback.NextEpisodePreloadCache;
import com.github.tvbox.osc.core.playback.SwitchBudget;
import com.github.tvbox.osc.core.proxy.WarmSegmentCache;
import com.github.tvbox.osc.server.RemoteServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Shared playback UX & continuity helper used by both PlayActivity and PlayFragment:
 *  - In-player episode picker and play-line (playFlag) switcher dialogs
 *  - SwitchBudget-guarded automatic playFlag failover
 *  - Bounded M3U8 response reading (prevents OOM on huge playlists)
 *  - Asynchronous first-segment warming into RemoteServer's WarmSegmentCache
 */
public final class PlaybackAssistant {
    public interface EpisodeSelectCallback {
        void onEpisodeSelected(int absoluteIndex);
    }

    public interface LineSelectCallback {
        void onLineSelected(String newPlayFlag, int matchedAbsoluteIndex);
    }

    public static final class LineSwitchCandidate {
        public final String playFlag;
        public final int episodeIndex;

        public LineSwitchCandidate(String playFlag, int episodeIndex) {
            this.playFlag = playFlag;
            this.episodeIndex = episodeIndex;
        }
    }

    private static final ExecutorService WARM_EXECUTOR = AppExecutors.newSingle("m3u8-warm");

    private PlaybackAssistant() {}

    public static void applyEpisodeIndex(VodInfo vodInfo, int absoluteIndex) {
        if (vodInfo == null || absoluteIndex < 0) return;
        if (vodInfo.playGroupCount > 0) {
            vodInfo.playGroup = absoluteIndex / vodInfo.playGroupCount;
            vodInfo.playIndex = absoluteIndex % vodInfo.playGroupCount;
        } else {
            vodInfo.playGroup = 0;
            vodInfo.playIndex = absoluteIndex;
        }
    }

    public static int findMatchingEpisodeIndex(List<VodInfo.VodSeries> targetSeries,
                                               String currentEpisodeName,
                                               int currentIndex) {
        if (targetSeries == null || targetSeries.isEmpty()) return -1;
        if (currentEpisodeName != null && currentEpisodeName.length() > 0) {
            for (int i = 0; i < targetSeries.size(); i++) {
                VodInfo.VodSeries s = targetSeries.get(i);
                if (s != null && currentEpisodeName.equals(s.name)) {
                    return i;
                }
            }
        }
        if (currentIndex >= 0 && currentIndex < targetSeries.size()) {
            return currentIndex;
        }
        return targetSeries.size() - 1;
    }

    public static LineSwitchCandidate findNextHealthyPlayLine(VodInfo vodInfo,
                                                              SwitchBudget budget,
                                                              long nowMs) {
        if (vodInfo == null || vodInfo.seriesFlags == null || vodInfo.seriesMap == null) return null;
        if (vodInfo.seriesFlags.size() <= 1) return null;
        if (budget != null && !budget.canAutoSwitch(nowMs)) return null;

        String currentFlag = vodInfo.playFlag;
        int currentIndex = vodInfo.getplayIndex();
        String currentName = null;
        List<VodInfo.VodSeries> currentList = currentFlag == null ? null : vodInfo.seriesMap.get(currentFlag);
        if (currentList != null && currentIndex >= 0 && currentIndex < currentList.size()) {
            currentName = currentList.get(currentIndex).name;
        }

        int currentPos = -1;
        for (int i = 0; i < vodInfo.seriesFlags.size(); i++) {
            VodInfo.VodSeriesFlag f = vodInfo.seriesFlags.get(i);
            if (f != null && f.name != null && f.name.equals(currentFlag)) {
                currentPos = i;
                break;
            }
        }
        int total = vodInfo.seriesFlags.size();
        for (int offset = 1; offset < total; offset++) {
            int idx = (currentPos < 0 ? offset - 1 : (currentPos + offset) % total);
            VodInfo.VodSeriesFlag flag = vodInfo.seriesFlags.get(idx);
            if (flag == null || flag.name == null || flag.name.equals(currentFlag)) continue;
            if (budget != null && budget.isCoolingDown(flag.name, nowMs, false)) continue;
            List<VodInfo.VodSeries> series = vodInfo.seriesMap.get(flag.name);
            int matched = findMatchingEpisodeIndex(series, currentName, currentIndex);
            if (matched >= 0) {
                return new LineSwitchCandidate(flag.name, matched);
            }
        }
        return null;
    }

    /**
     * Reads up to {@code maxBytes} from an OkHttp response body as UTF-8, preventing unbounded
     * memory allocation on malformed or oversized playlists.
     * When {@code requirePlaylistHeader} is true (for extensionless dynamic URLs), immediately
     * rejects obvious binary media responses without reading the body.
     */
    public static String readBoundedString(Response response, int maxBytes) throws IOException {
        return readBoundedPlaylistString(response, maxBytes, false);
    }

    public static String readBoundedPlaylistString(Response response, int maxBytes,
                                                   boolean requirePlaylistHeader) throws IOException {
        if (response == null || response.body() == null) {
            throw new IOException("empty m3u8 response");
        }
        ResponseBody body = response.body();
        String ct = body.contentType() == null ? response.header("Content-Type") : body.contentType().toString();
        if (requirePlaylistHeader && !isCandidatePlaylistContentType(ct)) {
            body.close();
            return "";
        }
        long declared = body.contentLength();
        if (declared > maxBytes) {
            body.close();
            if (requirePlaylistHeader) return "";
            throw new IOException("m3u8 exceeds max bytes: " + declared);
        }
        InputStream in = body.byteStream();
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(
                    declared > 0 ? (int) Math.min(declared, maxBytes) : 8192);
            byte[] buf = new byte[8192];
            int total = 0;
            int read;
            boolean checkedHeader = !requirePlaylistHeader;
            while ((read = in.read(buf)) != -1) {
                if (!checkedHeader) {
                    checkedHeader = true;
                    String head = new String(buf, 0, Math.min(read, 64), StandardCharsets.UTF_8);
                    if (!M3U8.isM3u8Content(head)) {
                        return "";
                    }
                }
                total += read;
                if (total > maxBytes) {
                    throw new IOException("m3u8 stream exceeds max bytes");
                }
                out.write(buf, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { in.close(); } catch (IOException ignored) { /* best effort close */ }
        }
    }

    private static boolean isCandidatePlaylistContentType(String ct) {
        if (ct == null || ct.trim().isEmpty()) return true;
        String lower = ct.toLowerCase(java.util.Locale.US);
        return lower.contains("mpegurl") || lower.contains("text/plain")
                || lower.contains("application/octet-stream") || lower.contains("text/html");
    }

    /**
     * Asynchronously warms the first media segment of a purified HLS playlist into
     * RemoteServer's in-memory WarmSegmentCache so the player gets a 0ms hit on segment #0.
     */
    public static void warmFirstSegmentAsync(final String resolvedPlaylist, final Map<String, String> headers) {
        final String firstSeg = M3U8.firstMediaSegmentUrl(resolvedPlaylist);
        if (firstSeg == null) return;
        final WarmSegmentCache cache = RemoteServer.warmSegmentCache();
        if (cache == null || cache.get(firstSeg) != null) return;
        WARM_EXECUTOR.execute(() -> fetchIntoWarmCache(firstSeg, headers, cache));
    }

    /**
     * Silently pre-warms the next episode's direct M3U8 + first segment (90s before episode end).
     */
    public static void preloadNextEpisodeAsync(final VodInfo vodInfo,
                                               final String sourceKey,
                                               final Map<String, String> headers,
                                               final NextEpisodePreloadCache preloadCache,
                                               final long expectedRevision) {
        if (vodInfo == null || vodInfo.seriesMap == null || preloadCache == null) return;
        List<VodInfo.VodSeries> list = vodInfo.seriesMap.get(vodInfo.playFlag);
        int nextIndex = vodInfo.getplayIndex() + 1;
        if (list == null || nextIndex < 0 || nextIndex >= list.size()) return;
        final VodInfo.VodSeries next = list.get(nextIndex);
        if (next == null || next.url == null || !next.url.startsWith("http")) return;
        if (!M3U8.isM3u8Like(next.url)) return;

        final String cacheKey = NextEpisodePreloadCache.key(sourceKey, vodInfo.id, vodInfo.playFlag, nextIndex);
        if (preloadCache.hasFresh(cacheKey, System.currentTimeMillis())) return;

        WARM_EXECUTOR.execute(() -> {
            if (preloadCache.currentRevision() != expectedRevision) return;
            try {
                Request.Builder req = new Request.Builder().url(next.url);
                if (headers != null) {
                    for (Map.Entry<String, String> entry : headers.entrySet()) {
                        if (entry.getKey() != null && entry.getValue() != null) {
                            req.header(entry.getKey(), entry.getValue());
                        }
                    }
                }
                Response resp = OkGoHelper.getM3u8ProxyClient().newCall(req.build()).execute();
                try {
                    if (!resp.isSuccessful()) return;
                    String content = readBoundedString(resp, M3U8.MAX_PURIFY_CHARS);
                    if (!M3U8.isM3u8Content(content)) return;
                    String finalNextUrl = resp.request().url().toString();
                    int lastSlash = finalNextUrl.lastIndexOf('/');
                    String base = lastSlash > 0 ? finalNextUrl.substring(0, lastSlash + 1) : finalNextUrl;
                    M3U8.PurifyOutcome outcome = M3U8.purifyDetailed(base, content, sourceKey);
                    String resolved = outcome.content != null ? outcome.content : M3U8.resolveAll(base, content);
                    String firstSeg = M3U8.firstMediaSegmentUrl(resolved);
                    if (firstSeg != null) {
                        fetchIntoWarmCache(firstSeg, headers, RemoteServer.warmSegmentCache());
                    }
                    preloadCache.putIfRevisionMatches(expectedRevision, cacheKey, next.url, headers,
                            System.currentTimeMillis());
                } finally {
                    resp.close();
                }
            } catch (Throwable ignored) {
                // Speculative next-episode preload is strictly best-effort.
            }
        });
    }

    private static void fetchIntoWarmCache(String url, Map<String, String> headers, WarmSegmentCache cache) {
        if (url == null || cache == null || cache.get(url) != null) return;
        try {
            Request.Builder req = new Request.Builder().url(url);
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null
                            && !"range".equalsIgnoreCase(entry.getKey())) {
                        req.header(entry.getKey(), entry.getValue());
                    }
                }
            }
            Response resp = OkGoHelper.getM3u8ProxyClient().newCall(req.build()).execute();
            try {
                if (!resp.isSuccessful() || resp.body() == null) return;
                long len = resp.body().contentLength();
                if (len > WarmSegmentCache.MAX_ITEM_BYTES) return;
                InputStream in = resp.body().byteStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream(len > 0 ? (int) len : 65536);
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > WarmSegmentCache.MAX_ITEM_BYTES) return;
                    out.write(buf, 0, n);
                }
                String contentType = resp.body().contentType() != null
                        ? resp.body().contentType().toString() : "video/mp2t";
                cache.put(url, out.toByteArray(), contentType);
            } finally {
                resp.close();
            }
        } catch (Throwable ignored) {
            // Segment warming is best-effort.
        }
    }
}
