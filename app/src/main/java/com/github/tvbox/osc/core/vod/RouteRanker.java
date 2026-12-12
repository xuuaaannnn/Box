package com.github.tvbox.osc.core.vod;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java deterministic route ranking & clean quality-badge policy.
 *
 * Keeps the user's current/preferred route pinned at slot 0 ("线路 1") while ranking
 * discovered candidate routes ("线路 2..N") by:
 *   1. Historical per-work/per-source health score (TTFF speed, video height, zero-stall reliability)
 *   2. Explicit quality tier metadata (4K/蓝光 > 1080P/超清 > 720P/高清 > normal > TC/抢先版)
 *   3. Episode completeness metadata (完结 / episode count)
 *
 * Exposes zero site/provider jargon to the UI — only subtle quality badges ("4K", "蓝光", "超清", "高清", "抢先").
 */
public final class RouteRanker {
    private static final Pattern EPISODE_COUNT_PATTERN = Pattern.compile("(?:更新至|共|全|第)\\s*(\\d{1,4})\\s*[集话期]");

    public static final class RouteCandidate {
        public final String sourceKey;
        public final String vodId;
        public final String playFlag;
        public final String routeNote;
        public final boolean pinned;
        public final double healthScore; // 0.0 .. 1.0
        public final int discoveryOrder;

        public final String qualityBadge;
        public final double compositeScore;

        public RouteCandidate(String sourceKey, String vodId, String playFlag, String routeNote,
                              boolean pinned, double healthScore, int discoveryOrder) {
            this.sourceKey = sourceKey == null ? "" : sourceKey;
            this.vodId = vodId == null ? "" : vodId;
            this.playFlag = playFlag == null ? "" : playFlag;
            this.routeNote = routeNote == null ? "" : routeNote;
            this.pinned = pinned;
            this.healthScore = clamp01(healthScore);
            this.discoveryOrder = discoveryOrder;
            QualityMeta meta = classifyQuality(this.routeNote, this.playFlag);
            this.qualityBadge = meta.badge;
            this.compositeScore = computeScore(this.healthScore, meta.bonus, this.routeNote);
        }
    }

    private static final class QualityMeta {
        final String badge;
        final double bonus;

        QualityMeta(String badge, double bonus) {
            this.badge = badge;
            this.bonus = bonus;
        }
    }

    private RouteRanker() {}

    public static String extractQualityBadge(String routeNote, String playFlag) {
        return classifyQuality(routeNote, playFlag).badge;
    }

    public static double scoreRoute(double healthScore, String routeNote, String playFlag) {
        QualityMeta meta = classifyQuality(routeNote, playFlag);
        return computeScore(clamp01(healthScore), meta.bonus, routeNote);
    }

    /**
     * Sorts routes deterministically: pinned active/preferred route(s) stay first in original order,
     * followed by candidate routes ordered descending by composite score (stable on discovery order).
     */
    public static List<RouteCandidate> rank(List<RouteCandidate> input) {
        if (input == null || input.isEmpty()) return Collections.emptyList();
        List<RouteCandidate> pinned = new ArrayList<>();
        List<RouteCandidate> candidates = new ArrayList<>();
        for (RouteCandidate c : input) {
            if (c == null) continue;
            if (c.pinned) pinned.add(c);
            else candidates.add(c);
        }
        Collections.sort(candidates, (a, b) -> {
            int cmp = Double.compare(b.compositeScore, a.compositeScore);
            if (cmp != 0) return cmp;
            return Integer.compare(a.discoveryOrder, b.discoveryOrder);
        });
        List<RouteCandidate> out = new ArrayList<>(pinned.size() + candidates.size());
        out.addAll(pinned);
        out.addAll(candidates);
        return out;
    }

    private static double computeScore(double healthScore, double qualityBonus, String routeNote) {
        double score = healthScore * 55.0d + qualityBonus;
        if (routeNote != null && !routeNote.isEmpty()) {
            if (routeNote.contains("完结") || routeNote.contains("全集") || routeNote.contains("已完结")) {
                score += 8.0d;
            } else {
                Matcher m = EPISODE_COUNT_PATTERN.matcher(routeNote);
                if (m.find()) {
                    try {
                        int count = Integer.parseInt(m.group(1));
                        score += Math.min(7.0d, Math.log1p(Math.max(0, count)) * 1.6d);
                    } catch (NumberFormatException ignored) {
                        // Ignore malformed number.
                    }
                }
            }
        }
        return score;
    }

    private static QualityMeta classifyQuality(String routeNote, String playFlag) {
        String combined = ((routeNote == null ? "" : routeNote) + " " + (playFlag == null ? "" : playFlag))
                .toUpperCase(Locale.ROOT);
        if (combined.contains("TC") || combined.contains("TS") || combined.contains("CAM")
                || combined.contains("抢先") || combined.contains("枪版") || combined.contains("尝鲜")) {
            return new QualityMeta("抢先", -30.0d);
        }
        if (combined.contains("4K") || combined.contains("2160P") || combined.contains("UHD")) {
            return new QualityMeta("4K", 35.0d);
        }
        if (combined.contains("蓝光") || combined.contains("BLURAY") || combined.contains("BD")
                || combined.contains("原画") || combined.contains("REMUX")) {
            return new QualityMeta("蓝光", 30.0d);
        }
        if (combined.contains("1080P") || combined.contains("1080") || combined.contains("超清")
                || combined.contains("FHD") || combined.contains("HDR") || combined.contains("高码")) {
            return new QualityMeta("超清", 22.0d);
        }
        if (combined.contains("720P") || combined.contains("高清") || combined.contains("HD")) {
            return new QualityMeta("高清", 10.0d);
        }
        return new QualityMeta("", 0.0d);
    }

    private static double clamp01(double v) {
        if (Double.isNaN(v) || v < 0.0d) return 0.0d;
        return Math.min(1.0d, v);
    }
}
