package com.github.tvbox.osc.core.vod;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class RouteRankerTest {
    @Test
    public void keepsPinnedActiveRouteFirstAndRanksCandidatesByHealthAndQuality() {
        RouteRanker.RouteCandidate currentRoute = new RouteRanker.RouteCandidate(
                "src-current", "1", "default", "更新至12集", true, 0.45d, 0);
        RouteRanker.RouteCandidate camRoute = new RouteRanker.RouteCandidate(
                "src-cam", "2", "TC", "TC抢先版", false, 0.90d, 1);
        RouteRanker.RouteCandidate hdSlowRoute = new RouteRanker.RouteCandidate(
                "src-hd-slow", "3", "HD", "HD高清", false, 0.40d, 2);
        RouteRanker.RouteCandidate fourKFastRoute = new RouteRanker.RouteCandidate(
                "src-4k-fast", "4", "4K", "4K蓝光完结", false, 0.88d, 3);
        RouteRanker.RouteCandidate fhdFastRoute = new RouteRanker.RouteCandidate(
                "src-1080-fast", "5", "1080P", "1080P超清", false, 0.85d, 4);

        List<RouteRanker.RouteCandidate> ranked = RouteRanker.rank(Arrays.asList(
                currentRoute, camRoute, hdSlowRoute, fourKFastRoute, fhdFastRoute));

        assertEquals("src-current", ranked.get(0).sourceKey);
        assertEquals("src-4k-fast", ranked.get(1).sourceKey);
        assertEquals("4K", ranked.get(1).qualityBadge);
        assertEquals("src-1080-fast", ranked.get(2).sourceKey);
        assertEquals("超清", ranked.get(2).qualityBadge);
        assertEquals("src-hd-slow", ranked.get(3).sourceKey);
        assertEquals("高清", ranked.get(3).qualityBadge);
        assertEquals("src-cam", ranked.get(4).sourceKey);
        assertEquals("抢先", ranked.get(4).qualityBadge);
    }

    @Test
    public void preservesDiscoveryOrderOnExactScoreTies() {
        RouteRanker.RouteCandidate a = new RouteRanker.RouteCandidate("sA", "1", "f", "", false, 0.5d, 0);
        RouteRanker.RouteCandidate b = new RouteRanker.RouteCandidate("sB", "2", "f", "", false, 0.5d, 1);
        List<RouteRanker.RouteCandidate> ranked = RouteRanker.rank(Arrays.asList(b, a));
        assertEquals("sA", ranked.get(0).sourceKey);
        assertEquals("sB", ranked.get(1).sourceKey);
    }

    @Test
    public void extractsExpectedBadgesAcrossTiers() {
        assertEquals("4K", RouteRanker.extractQualityBadge("2160P 原盘", ""));
        assertEquals("蓝光", RouteRanker.extractQualityBadge("BD蓝光中字", ""));
        assertEquals("超清", RouteRanker.extractQualityBadge("1080P", ""));
        assertEquals("高清", RouteRanker.extractQualityBadge("HD中字", ""));
        assertEquals("抢先", RouteRanker.extractQualityBadge("TS枪版", ""));
        assertEquals("", RouteRanker.extractQualityBadge("更新至第8集", "线路A"));
    }
}
