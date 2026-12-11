package com.github.tvbox.osc.core.playback;

import com.github.tvbox.osc.bean.VodInfo;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Filters out embedded web-player HTML routes (e.g., hhyun, bfzyyun, lzyun, wjyun)
 * whenever direct playable media routes (m3u8, mp4, mkv, etc.) are present,
 * avoiding heavy WebView sniffing and keeping route selection fast and native.
 */
public final class RouteFilter {
    private RouteFilter() {}

    /**
     * Filters web-player routes out of {@code flags} and {@code seriesMap} in place when at least
     * one direct-stream route exists. Direct routes are always ordered ahead of non-direct routes.
     */
    public static void filterDirectRoutes(List<VodInfo.VodSeriesFlag> flags,
                                          Map<String, List<VodInfo.VodSeries>> seriesMap) {
        if (flags == null || flags.isEmpty() || seriesMap == null || seriesMap.isEmpty()) {
            return;
        }
        List<VodInfo.VodSeriesFlag> directFlags = new ArrayList<>();
        List<VodInfo.VodSeriesFlag> webFlags = new ArrayList<>();
        for (VodInfo.VodSeriesFlag flag : flags) {
            if (flag == null || flag.name == null) continue;
            List<VodInfo.VodSeries> episodes = seriesMap.get(flag.name);
            if (episodes == null || episodes.isEmpty()) continue;
            if (isDirectStreamRoute(flag.name, episodes)) {
                directFlags.add(flag);
            } else {
                webFlags.add(flag);
            }
        }
        if (directFlags.isEmpty()) {
            // No direct stream route exists on this site; retain existing routes as fallback.
            return;
        }
        // Drop all web-player routes cleanly when direct routes are available.
        flags.clear();
        flags.addAll(directFlags);

        LinkedHashMap<String, List<VodInfo.VodSeries>> filtered = new LinkedHashMap<>();
        for (VodInfo.VodSeriesFlag direct : directFlags) {
            List<VodInfo.VodSeries> list = seriesMap.get(direct.name);
            if (list != null) {
                filtered.put(direct.name, list);
            }
        }
        seriesMap.clear();
        seriesMap.putAll(filtered);
    }

    public static boolean isDirectStreamRoute(String flagName, List<VodInfo.VodSeries> episodes) {
        if (episodes != null && !episodes.isEmpty()) {
            int checked = 0;
            int directHits = 0;
            int webHits = 0;
            for (VodInfo.VodSeries ep : episodes) {
                if (ep == null || ep.url == null) continue;
                String url = ep.url.trim();
                if (url.isEmpty()) continue;
                checked++;
                if (isDirectMediaUrl(url)) {
                    directHits++;
                } else if (isWebPlayerUrl(url)) {
                    webHits++;
                }
                if (checked >= 3) break;
            }
            if (directHits > 0) return true;
            if (webHits > 0) return false;
        }
        return !isWebPlayerFlagName(flagName);
    }

    public static boolean isDirectMediaUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains(".m3u8")
                || lower.contains("m3u8?")
                || lower.contains("/m3u8/")
                || lower.contains(".mp4")
                || lower.contains(".mkv")
                || lower.contains(".flv")
                || lower.contains(".ts")
                || lower.contains(".mpd")
                || lower.contains(".mov")
                || lower.contains(".avi")
                || lower.startsWith("rtmp://")
                || lower.startsWith("rtsp://")
                || lower.startsWith("magnet:")
                || lower.startsWith("ed2k:")
                || lower.startsWith("thunder://");
    }

    public static boolean isWebPlayerUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        if (isDirectMediaUrl(lower)) return false;
        return lower.endsWith(".html")
                || lower.endsWith(".htm")
                || lower.contains(".html?")
                || lower.contains(".htm?")
                || lower.contains("/share/")
                || lower.contains("player")
                || lower.contains("v.qq.com")
                || lower.contains("iqiyi.com")
                || lower.contains("youku.com")
                || lower.contains("mgtv.com")
                || lower.contains("bilibili.com");
    }

    public static boolean isWebPlayerFlagName(String flagName) {
        if (flagName == null) return false;
        String lower = flagName.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) return false;
        if (lower.contains("m3u8") || lower.contains("mp4")) return false;
        return lower.endsWith("yun")
                || lower.endsWith("web")
                || lower.endsWith("html")
                || lower.endsWith("ck")
                || lower.contains("网页")
                || lower.contains("云播");
    }
}
