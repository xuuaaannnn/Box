package com.github.tvbox.osc.core.history;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class WorkKeyAndRouteProgressTest {
    @Test
    public void workKeyNormalizesTitleAcrossSourcesAndStripsTrailingYear() {
        String k1 = WorkKey.of("绝命毒师 第一季 2008", "siteA", "1001");
        String k2 = WorkKey.of("绝命毒师 第一季 4K", "siteB", "9999");
        assertEquals(k1, k2);
        assertTrue(k1.startsWith("w:"));
    }

    @Test
    public void workKeyFallsBackToSourceAndIdWhenTitleIsEmpty() {
        String k1 = WorkKey.of("   ", "siteA", "42");
        String k2 = WorkKey.of(null, "siteB", "42");
        assertEquals("s:siteA:42", k1);
        assertNotEquals(k1, k2);
    }

    @Test
    public void baseSearchQueryStripsSeasonMarkerWhileKeepingDistinctWorkKeys() {
        assertEquals("绝命毒师", WorkKey.baseSearchQuery("绝命毒师 第一季"));
        assertEquals("绝命毒师", WorkKey.baseSearchQuery("绝命毒师第1季 HD"));
        assertEquals("权力的游戏", WorkKey.baseSearchQuery("权力的游戏 Season 8"));
        assertEquals("星际穿越", WorkKey.baseSearchQuery("星际穿越 4K"));
        assertEquals("第一季", WorkKey.baseSearchQuery("第一季"));
        assertNotEquals(
                WorkKey.of("绝命毒师 第一季", "s1", "1"),
                WorkKey.of("绝命毒师 第二季", "s2", "2"));
        assertEquals(
                WorkKey.of("绝命毒师 第一季", "s1", "1"),
                WorkKey.of("绝命毒师第1季", "s2", "2"));
    }

    @Test
    public void episodeKeyRoundTripsThroughEncodeDecode() {
        EpisodeKey original = new EpisodeKey("title:breakingbad", "siteA", "123", "HD线路", 4);
        EpisodeKey decoded = EpisodeKey.decode(original.encode());
        assertEquals(original, decoded);
        assertNull(EpisodeKey.decode(""));
        assertNull(EpisodeKey.decode("malformed"));
    }

    @Test
    public void routeProgressResolverPrefersExactRouteProgress() {
        RouteProgressResolver.ResumeDecision decision = RouteProgressResolver.resolve(
                620_000L, 400_000L, 2_700_000L, 2_700_000L, 90_000L);
        assertEquals(RouteProgressResolver.Mode.EXACT_ROUTE, decision.mode);
        assertEquals(620_000L, decision.positionMs);
    }

    @Test
    public void routeProgressResolverAlignsCrossRouteWithSafetyRewind() {
        // Same ~45min episode with slightly different intro/outro lengths (+25s on target)
        RouteProgressResolver.ResumeDecision decision = RouteProgressResolver.resolve(
                0L, 1_350_000L, 2_700_000L, 2_725_000L, 0L);
        assertEquals(RouteProgressResolver.Mode.CROSS_ROUTE_ALIGNED, decision.mode);
        long expected = Math.round((1_350_000.0d / 2_700_000.0d) * 2_725_000L) - 5_000L;
        assertEquals(expected, decision.positionMs);
    }

    @Test
    public void routeProgressResolverRejectsMismatchedCutDuration() {
        // 45min regular cut vs 80min special/wrong episode -> refuse blind jump
        RouteProgressResolver.ResumeDecision decision = RouteProgressResolver.resolve(
                0L, 1_200_000L, 2_700_000L, 4_800_000L, 60_000L);
        assertEquals(RouteProgressResolver.Mode.DURATION_MISMATCH, decision.mode);
        assertEquals(60_000L, decision.positionMs);
    }

    @Test
    public void routeProgressResolverHandsOffProvisionallyWhenTargetDurationUnknown() {
        RouteProgressResolver.ResumeDecision decision = RouteProgressResolver.resolve(
                0L, 300_000L, 2_700_000L, 0L, 0L);
        assertEquals(RouteProgressResolver.Mode.CROSS_ROUTE_PROVISIONAL, decision.mode);
        assertEquals(295_000L, decision.positionMs);
    }

    @Test
    public void routeProgressResolverIgnoresTrivialSiblingPositions() {
        RouteProgressResolver.ResumeDecision decision = RouteProgressResolver.resolve(
                0L, 4_000L, 2_700_000L, 2_700_000L, 30_000L);
        assertEquals(RouteProgressResolver.Mode.NONE, decision.mode);
        assertEquals(30_000L, decision.positionMs);
    }
}
