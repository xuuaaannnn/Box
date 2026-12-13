package com.github.tvbox.osc.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/** Real-source JVM regression suite for playlist purification and proxy URL construction. */
public class M3U8Test {

    @After
    public void tearDown() {
        VideoParseRuler.clearRule();
    }

    @Test
    public void adFreeSinglePrefixReturnsNull() {
        String content = playlist(segs("http://cdn.a.com/v/seg", 1, 10, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertNull(outcome.content);
        assertEquals("none", outcome.mode);
        assertEquals(0, outcome.adCount);
        assertNull(M3U8.purify("http://cdn.a.com/v/", content));
    }

    @Test
    public void minorityPrefixRemovedAndValid() {
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 3, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://ad.b.com/banner/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v/seg", 4, 10, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals("prefix", outcome.mode);
        assertEquals(2, outcome.adCount);
        assertFalse(outcome.content.contains("ad.b.com"));
        assertEquals(10, countSegments(outcome.content));
        assertEquals(1, countOccurrences(outcome.content, "#EXT-X-DISCONTINUITY"));
        assertStructurallyValid(outcome.content);
        assertNull(M3U8.purifyDetailed("http://cdn.a.com/v/", outcome.content).content);
    }

    @Test
    public void minorityDomainRemovedAndValid() {
        String content = playlist(
                segs("http://cdn.a.com/v1/s", 1, 5, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://ad.b.com/x/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v2/s", 1, 5, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v1/", content);
        assertEquals("domain", outcome.mode);
        assertEquals(2, outcome.adCount);
        assertFalse(outcome.content.contains("ad.b.com"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void relativeAdFreeReturnsNullAndResolveAllAbsolutizes() {
        String content = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"key.key\"\n"
                + "#EXTINF:5.5,\nmedia/s00001.ts\n#EXTINF:5.5,\nmedia/s00002.ts\n#EXT-X-ENDLIST\n";
        assertNull(M3U8.purifyDetailed("http://x.com/live/", content).content);
        String resolved = M3U8.resolveAll("http://x.com/live/", content);
        assertTrue(resolved.contains("http://x.com/live/media/s00001.ts"));
        assertTrue(resolved.contains("URI=\"http://x.com/live/key.key\""));
    }

    @Test
    public void relativeContentWithAbsoluteAdsCanBeFiltered() {
        String content = playlist(
                segs("media/s", 1, 10, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("media/s", 11, 12, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertTrue(outcome.content != null);
        assertEquals(2, outcome.adCount);
        assertFalse(outcome.content.contains("ad.b.com"));
        assertTrue(outcome.content.contains("http://cdn.a.com/v/media/s00001.ts"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void allDomainsExceedThresholdReturnsNull() {
        String content = playlist(
                segs("http://cdn.a.com/p1/s", 1, 40, "5.5")
                        + segs("http://cdn.a.com/p2/s", 1, 40, "5.5")
                        + segs("http://cdn.b.com/q/s", 1, 16, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/p1/", content);
        assertNull(outcome.content);
        assertEquals("none", outcome.mode);
    }

    @Test
    public void regexDiscontinuityBlockRule() {
        ArrayList<String> rules = new ArrayList<>();
        rules.add("#EXT-X-DISCONTINUITY\\n#EXTINF:3\\.03,[\\s\\S]*?(?=#EXT-X-DISCONTINUITY|$)");
        VideoParseRuler.addHostRegex("cdn.a.com", rules);
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 4, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v/seg", 99, 99, "3.03")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v/seg", 5, 8, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals("regex", outcome.mode);
        assertEquals(1, outcome.adCount);
        assertFalse(outcome.content.contains("seg00099"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void regexDurationFingerprintRule() {
        ArrayList<String> rules = new ArrayList<>();
        rules.add("3.03");
        VideoParseRuler.addHostRegex("cdn.a.com", rules);
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 4, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v/seg", 98, 99, "3.03")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v/seg", 5, 8, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals("regex", outcome.mode);
        assertEquals(2, outcome.adCount);
        assertFalse(outcome.content.contains("seg00098"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void regexConfiguredButNoMatchReturnsNull() {
        ArrayList<String> rules = new ArrayList<>();
        rules.add("9.99");
        VideoParseRuler.addHostRegex("cdn.a.com", rules);
        String content = playlist(segs("http://cdn.a.com/v/seg", 1, 6, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertNull(outcome.content);
        assertEquals("none", outcome.mode);
    }

    @Test
    public void durationRuleUsesExactValueNotStringPrefix() {
        ArrayList<String> rules = new ArrayList<>();
        rules.add("2.0");
        VideoParseRuler.addHostRegex("cdn.a.com", rules);
        String content = playlist(
                "#EXT-X-DISCONTINUITY\n" + segs("http://cdn.a.com/v/seg", 1, 5, "4.0"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertNull("2.0 must not match total 20.0 by prefix", outcome.content);
    }

    @Test
    public void malformedExtinfInsideMatchedBlockCountsEveryRemovedSegment() {
        ArrayList<String> rules = new ArrayList<>();
        rules.add("#EXT-X-DISCONTINUITY\\n#EXTINF:3\\.03,[\\s\\S]*?(?=#EXT-X-DISCONTINUITY|$)");
        VideoParseRuler.addHostRegex("cdn.a.com", rules);
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 8, "5.5")
                        + "#EXT-X-DISCONTINUITY\n#EXTINF:3.03,\nhttp://cdn.a.com/v/ad00001.ts\n"
                        + "#EXTINF:NaN,\nhttp://cdn.a.com/v/ad00002.ts\n"
                        + "#EXTINF:,\nhttp://cdn.a.com/v/ad00003.ts\n"
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v/seg", 9, 10, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals("regex", outcome.mode);
        assertEquals(3, outcome.adCount);
        assertEquals(countSegments(content) - 3, countSegments(outcome.content));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void masterPlaylistPassesThroughWithoutButcheringVariants() {
        StringBuilder content = new StringBuilder("#EXTM3U\n");
        for (int i = 1; i <= 9; i++) {
            content.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(i * 100000).append('\n');
            content.append(String.format("http://cdn.a.com/v/rendition%05d.m3u8\n", i));
        }
        content.append("#EXT-X-STREAM-INF:BANDWIDTH=50000\nhttp://ad.b.com/x/ad00001.m3u8\n");
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content.toString());
        assertNull(outcome.content);
        assertEquals("none", outcome.mode);
    }

    @Test
    public void adBlockKeyRemovedAndContentKeyRetained() {
        String content = playlist(
                "#EXT-X-KEY:METHOD=AES-128,URI=\"http://cdn.a.com/v/key.key\"\n"
                        + segs("http://cdn.a.com/v/seg", 1, 5, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + "#EXT-X-KEY:METHOD=AES-128,URI=\"http://ad.b.com/x/adkey.key\"\n"
                        + segs("http://ad.b.com/banner/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v/seg", 6, 10, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertFalse(outcome.content.contains("adkey.key"));
        assertTrue(outcome.content.contains("v/key.key"));
        assertEquals(1, countOccurrences(outcome.content, "#EXT-X-KEY"));
        assertStructurallyValid(outcome.content);
    }

    /** Veto V1: pre-roll KEY→DISCONTINUITY→ads must not strip the main content key. */
    @Test
    public void preRollDiscontinuityDoesNotOrphanMainKey() {
        String content = playlist(
                "#EXT-X-KEY:METHOD=AES-128,URI=\"http://cdn.a.com/v/main.key\"\n"
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v/seg", 1, 10, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertTrue(outcome.content != null);
        assertTrue("main content KEY must survive", outcome.content.contains("URI=\"http://cdn.a.com/v/main.key\""));
        assertFalse(outcome.content.contains("ad.b.com"));
        assertEquals(0, countOccurrences(outcome.content, "#EXT-X-DISCONTINUITY"));
        assertStructurallyValid(outcome.content);
    }

    /** Ad key must not leak into following content when the ad block has no trailing DISCONTINUITY. */
    @Test
    public void adKeyWithoutTrailingDiscontinuityIsRemoved() {
        String content = playlist(
                "#EXT-X-KEY:METHOD=AES-128,URI=\"http://cdn.a.com/v/main.key\"\n"
                        + segs("http://cdn.a.com/v/seg", 1, 10, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + "#EXT-X-KEY:METHOD=AES-128,URI=\"http://ad.b.com/b/ad.key\"\n"
                        + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                        + segs("http://cdn.a.com/v/seg", 11, 12, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals(2, outcome.adCount);
        assertFalse(outcome.content.contains("ad.key"));
        assertTrue(outcome.content.contains("main.key"));
        assertEquals(1, countOccurrences(outcome.content, "#EXT-X-KEY"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void everyContentKeyAroundAdBlockSurvives() {
        String content = playlist(
                "#EXT-X-KEY:METHOD=AES-128,URI=\"http://cdn.a.com/v/a.key\"\n"
                        + segs("http://cdn.a.com/v/seg", 1, 5, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + "#EXT-X-KEY:METHOD=AES-128,URI=\"http://ad.b.com/b/ad.key\"\n"
                        + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n"
                        + "#EXT-X-KEY:METHOD=AES-128,URI=\"http://cdn.a.com/v/b.key\"\n"
                        + segs("http://cdn.a.com/v/seg", 6, 10, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertTrue(outcome.content.contains("a.key"));
        assertTrue(outcome.content.contains("b.key"));
        assertFalse(outcome.content.contains("ad.key"));
        assertEquals(2, countOccurrences(outcome.content, "#EXT-X-KEY"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void adFreeMultiPrefixAndDualCdnPassThrough() {
        String twoPrefix = playlist(
                segs("http://cdn.a.com/v/seg", 1, 20, "5.5")
                        + segs("http://cdn.a.com/intro/intro", 1, 2, "5.5"));
        assertNull(M3U8.purifyDetailed("http://cdn.a.com/v/", twoPrefix).content);

        String dual80 = playlist(
                segs("http://cdn.a.com/v/seg", 1, 40, "5.5")
                        + segs("http://cdn.b.com/v/seg", 1, 10, "5.5"));
        String dual82 = playlist(
                segs("http://cdn.a.com/v/seg", 1, 41, "5.5")
                        + segs("http://cdn.b.com/v/seg", 1, 9, "5.5"));
        assertNull("0.80 dual-CDN is not ad evidence", M3U8.purifyDetailed("http://cdn.a.com/v/", dual80).content);
        assertNull("0.82 dual-CDN is not ad evidence", M3U8.purifyDetailed("http://cdn.a.com/v/", dual82).content);
    }

    @Test
    public void discontinuityGateRemovesOnlyMarkedMinorityBlock() {
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 20, "5.5")
                        + segs("http://cdn.a.com/intro/intro", 1, 2, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n");
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals(2, outcome.adCount);
        assertTrue(outcome.content.contains("/intro/"));
        assertFalse(outcome.content.contains("ad.b.com"));
        assertEquals(22, countSegments(outcome.content));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void prefixBranchHasSameMinimumCountGuardAsDomainBranch() {
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 80, "5.5")
                        + segs("http://cdn.a.com/intro/intro", 1, 16, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://ad.b.com/b/ad", 1, 4, "3.0")
                        + "#EXT-X-DISCONTINUITY\n");
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals("prefix", outcome.mode);
        assertEquals(4, outcome.adCount);
        assertEquals(16, countOccurrences(outcome.content, "/intro/"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void mixedCrLfLfRemovesAdsAndProducesLegalPlaylist() {
        String content = "#EXTM3U\r\n#EXT-X-TARGETDURATION:6\r\n"
                + segs("http://cdn.a.com/v/seg", 1, 10, "5.5").replace("\n", "\r\n")
                + "#EXT-X-DISCONTINUITY\n#EXTINF:3.0,\r\nhttp://ad.b.com/b/ad00001.ts\n"
                + "#EXTINF:3.0,\r\nhttp://ad.b.com/b/ad00002.ts\r\n#EXT-X-DISCONTINUITY\n"
                + segs("http://cdn.a.com/v/seg", 11, 12, "5.5")
                + "#EXT-X-ENDLIST\r\n";
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals(2, outcome.adCount);
        assertFalse(outcome.content.contains("ad.b.com"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void uniformCrLfIsPreservedOnFilteredOutput() {
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 10, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n").replace("\n", "\r\n");
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals(2, outcome.adCount);
        assertFalse(outcome.content.replace("\r\n", "").contains("\n"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void malformedMultiDotExtinfWithNumericRuleDoesNotThrow() {
        ArrayList<String> rules = new ArrayList<>();
        rules.add("3.03");
        VideoParseRuler.addHostRegex("cdn.a.com", rules);
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 4, "5.5")
                        + "#EXT-X-DISCONTINUITY\n#EXTINF:3.0.5,\nhttp://cdn.a.com/v/seg00099.ts\n"
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v/seg", 5, 8, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertNull(outcome.content);
        assertEquals("none", outcome.mode);
    }

    @Test
    public void malformedConfiguredRegexBecomesExplicitInvalidPassthrough() {
        ArrayList<String> rules = new ArrayList<>();
        rules.add("#EXT-X-DISCONTINUITY[");
        VideoParseRuler.addHostRegex("cdn.a.com", rules);
        String content = playlist(segs("http://cdn.a.com/v/seg", 1, 10, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertNull(outcome.content);
        assertEquals("invalid", outcome.mode);
        assertEquals("PatternSyntaxException", outcome.error);
    }

    @Test
    public void emptyAndUnterminatedKeyUriDoNotThrow() {
        String suffix = segs("http://cdn.a.com/v/seg", 1, 10, "5.5")
                + "#EXT-X-DISCONTINUITY\n" + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                + "#EXT-X-DISCONTINUITY\n" + segs("http://cdn.a.com/v/seg", 11, 12, "5.5");
        M3U8.PurifyOutcome empty = M3U8.purifyDetailed("http://cdn.a.com/v/",
                playlist("#EXT-X-KEY:METHOD=AES-128,URI=\"\"\n" + suffix));
        assertEquals(2, empty.adCount);
        assertStructurallyValid(empty.content);
        M3U8.PurifyOutcome broken = M3U8.purifyDetailed("http://cdn.a.com/v/",
                playlist("#EXT-X-KEY:METHOD=AES-128,URI=\"broken-key\n" + suffix));
        assertEquals(2, broken.adCount);
        assertStructurallyValid(broken.content);
    }

    @Test
    public void nullAndPathlessBaseDoNotThrow() {
        String content = playlist(
                "#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/k1.key\"\n"
                        + segs("http://cdn.a.com/v/seg", 1, 10, "5.5")
                        + "#EXT-X-DISCONTINUITY\n" + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n" + segs("http://cdn.a.com/v/seg", 11, 12, "5.5"));
        M3U8.PurifyOutcome nullBase = M3U8.purifyDetailed(null, content);
        M3U8.PurifyOutcome pathless = M3U8.purifyDetailed("http://cdn.a.com", content);
        assertEquals(2, nullBase.adCount);
        assertEquals(2, pathless.adCount);
        assertStructurallyValid(nullBase.content);
        assertStructurallyValid(pathless.content);
    }

    @Test
    public void dotlessLegitimateSegmentIsNotMisclassified() {
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 8, "5.5")
                        + "#EXTINF:5.5,\nplainchunk\n"
                        + "#EXT-X-DISCONTINUITY\n" + segs("http://ad.b.com/b/ad", 1, 1, "3.0")
                        + "#EXT-X-DISCONTINUITY\n");
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals(1, outcome.adCount);
        assertTrue(outcome.content.contains("http://cdn.a.com/v/plainchunk"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void byteRangeMetadataIsRemovedWithItsAdSegment() {
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 10, "5.5")
                        + "#EXT-X-DISCONTINUITY\n#EXTINF:3.0,\n#EXT-X-BYTERANGE:1000@0\nhttp://ad.b.com/b/ad00001.ts\n"
                        + "#EXT-X-DISCONTINUITY\n");
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertEquals(1, outcome.adCount);
        assertFalse(outcome.content.contains("BYTERANGE"));
        assertStructurallyValid(outcome.content);
    }

    @Test
    public void oversizedPlaylistIsSkippedInsidePublicPurifyBoundary() {
        StringBuilder content = new StringBuilder("#EXTM3U\n");
        while (content.length() <= M3U8.MAX_PURIFY_CHARS) content.append("# padding padding padding padding\n");
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content.toString());
        assertNull(outcome.content);
        assertEquals("skip-size", outcome.mode);
        assertEquals(0, outcome.adCount);
    }

    @Test
    public void structurallyInvalidRegexResultFallsBackToOriginal() {
        ArrayList<String> rules = new ArrayList<>();
        rules.add("#EXTINF");
        VideoParseRuler.addHostRegex("cdn.a.com", rules);
        String content = playlist(segs("http://cdn.a.com/v/seg", 1, 10, "5.5"));
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertNull(outcome.content);
        assertEquals("invalid", outcome.mode);
    }

    @Test
    public void garbageInputReturnsNull() {
        assertNull(M3U8.purifyDetailed("http://cdn.a.com/v/", null).content);
        assertNull(M3U8.purifyDetailed("http://cdn.a.com/v/", "").content);
        assertNull(M3U8.purifyDetailed("http://cdn.a.com/v/", "not a playlist").content);
        assertNull(M3U8.purifyDetailed("http://cdn.a.com/v/", "#EXTM3U").content);
    }

    @Test
    public void concurrentPurificationKeepsOutcomeCountsInvocationLocal() throws Exception {
        final String twoAds = playlist(
                segs("http://cdn.a.com/v/seg", 1, 40, "5.5")
                        + "#EXT-X-DISCONTINUITY\n" + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n");
        final String fiveAds = playlist(
                segs("http://cdn.a.com/v/seg", 1, 40, "5.5")
                        + "#EXT-X-DISCONTINUITY\n" + segs("http://ad.b.com/b/ad", 1, 5, "3.0")
                        + "#EXT-X-DISCONTINUITY\n");
        final int threads = 8;
        final int iterations = 500;
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(threads);
        final AtomicInteger failures = new AtomicInteger();
        final AtomicReference<Throwable> uncaught = new AtomicReference<>();
        for (int t = 0; t < threads; t++) {
            final String sample = (t & 1) == 0 ? twoAds : fiveAds;
            final int expected = (t & 1) == 0 ? 2 : 5;
            Thread worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    ready.countDown();
                    try {
                        start.await();
                        for (int i = 0; i < iterations; i++) {
                            M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", sample);
                            if (outcome.content == null || outcome.adCount != expected) failures.incrementAndGet();
                        }
                    } catch (Throwable error) {
                        uncaught.compareAndSet(null, error);
                    } finally {
                        done.countDown();
                    }
                }
            }, "m3u8-purify-test-" + t);
            worker.start();
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        start.countDown();
        assertTrue("workers must terminate", done.await(60, TimeUnit.SECONDS));
        assertNull(uncaught.get());
        assertEquals(0, failures.get());
    }

    /** Real source capture: logs/postfix_live_ad_media_sample.m3u8 (HTTP 200, 17888 bytes). */
    @Test
    public void liveCapturedDiscontinuityAdBlockRemovedByConfigurableRules() throws Exception {
        String source = readTestResource("/dytt-live-ad.m3u8");
        String base = "https://vip.dytt-music.com/20250306/19635_ca223484/3000k/hls/";
        // Built-in source-aware fingerprint evidence automatically strips the captured 5-segment ad block.
        M3U8.PurifyOutcome autoFingerprint = M3U8.purifyDetailed(base, source);
        assertEquals("fingerprint", autoFingerprint.mode);
        assertEquals(5, autoFingerprint.adCount);
        assertEquals(countSegments(source) - 5, countSegments(autoFingerprint.content));
        assertFalse(autoFingerprint.content.contains("55c7f8186980d294c6c37fb1fbb610b2.ts"));
        assertFalse(autoFingerprint.content.contains("5cfcba623e6f05b3adff23c0527d433f.ts"));
        assertFalse(autoFingerprint.content.contains("4ea8c602e65caa0534e8c18a33ce2c24.ts"));
        assertFalse(autoFingerprint.content.contains("5df0e9e25739baa7442161b7c74e2af3.ts"));
        assertFalse(autoFingerprint.content.contains("02a83020c35f7478302150a522b92f35.ts"));
        assertStructurallyValid(autoFingerprint.content);
        assertNull(M3U8.purifyDetailed(base, autoFingerprint.content).content);

        // Configurable VideoParseRuler rules also strip the same block when built-in fingerprints are disabled.
        com.github.tvbox.osc.core.playback.M3u8AdRuleSet.setActive(
                new com.github.tvbox.osc.core.playback.M3u8AdRuleSet(
                        0.15d, 90.0d, 60.0d, 0.04d, java.util.Collections.<com.github.tvbox.osc.core.playback.M3u8AdRuleSet.SourceRule>emptyList()));
        try {
            M3U8.PurifyOutcome withoutRules = M3U8.purifyDetailed(base, source);
            assertNull(withoutRules.content);
            assertEquals("none", withoutRules.mode);
            ArrayList<String> rules = new ArrayList<>();
            rules.add("5.566667");   // first segment of the captured ad block
            rules.add("-1.533333");  // last segment; generic duration-fingerprint rule semantics
            VideoParseRuler.addHostRegex("vip.dytt-music.com", rules);
            M3U8.PurifyOutcome outcome = M3U8.purifyDetailed(base, source);
            assertEquals("regex", outcome.mode);
            assertEquals(5, outcome.adCount);
            assertEquals(countSegments(source) - 5, countSegments(outcome.content));
            assertStructurallyValid(outcome.content);
            assertNull(M3U8.purifyDetailed(base, outcome.content).content);
        } finally {
            com.github.tvbox.osc.core.playback.M3u8AdRuleSet.resetToDefault();
        }
    }

    @Test
    public void seededPropertySweepPreservesStructureAndKeySemantics() {
        final long seed = 0xC0FFEEL;
        Random random = new Random(seed);
        for (int iteration = 0; iteration < 300; iteration++) {
            int mainCount = 5 + random.nextInt(26);
            int adCount = 1 + random.nextInt(Math.max(1, mainCount / 4));
            int insertAt = random.nextInt(mainCount + 1);
            boolean foreignHost = random.nextBoolean();
            boolean mainKey = random.nextBoolean();
            boolean adKey = random.nextInt(5) == 0;
            String adPrefix = foreignHost ? "http://ad.b.com/b/ad" : "http://cdn.a.com/w/ad";
            StringBuilder body = new StringBuilder();
            if (mainKey) body.append("#EXT-X-KEY:METHOD=AES-128,URI=\"http://cdn.a.com/v/main.key\"\n");
            for (int i = 1; i <= mainCount; i++) {
                if (i - 1 == insertAt) appendAdBlock(body, adPrefix, adCount, adKey, mainKey, insertAt < mainCount);
                body.append("#EXTINF:5.5,\n").append(String.format("http://cdn.a.com/v/seg%04d.ts\n", i));
            }
            if (insertAt == mainCount) appendAdBlock(body, adPrefix, adCount, adKey, mainKey, false);
            String content = playlist(body.toString());
            if (random.nextBoolean()) content = content.replace("\n", "\r\n");
            M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
            double majority = mainCount * 1.0d / (mainCount + adCount);
            if (majority < 0.8d) {
                assertNull("seed=" + seed + " iteration " + iteration + " must pass through below majority", outcome.content);
                continue;
            }
            assertTrue("seed=" + seed + " iteration " + iteration + " mode=" + outcome.mode + " error=" + outcome.error
                            + " main=" + mainCount + " ads=" + adCount + " at=" + insertAt
                            + " foreign=" + foreignHost + " mainKey=" + mainKey + " adKey=" + adKey
                            + "\nSOURCE:\n" + content,
                    outcome.content != null);
            assertEquals("seed=" + seed + " iteration " + iteration, adCount, outcome.adCount);
            assertEquals("seed=" + seed + " iteration " + iteration, mainCount, countSegments(outcome.content));
            assertFalse("seed=" + seed + " iteration " + iteration + " ad survived", outcome.content.contains("ad.b.com")
                    || outcome.content.contains("/w/ad"));
            assertFalse("seed=" + seed + " iteration " + iteration + " ad KEY survived", outcome.content.contains("ad.key"));
            if (mainKey) assertTrue("seed=" + seed + " iteration " + iteration + " main KEY lost",
                    outcome.content.contains("main.key"));
            try {
                assertStructurallyValid(outcome.content);
            } catch (AssertionError failure) {
                AssertionError traced = new AssertionError("seed=" + seed + " iteration=" + iteration
                        + "\nSOURCE:\n" + content + "\n" + failure.getMessage());
                traced.setStackTrace(failure.getStackTrace());
                throw traced;
            }
        }
    }

    @Test
    public void concurrentRegexHotReloadDoesNotThrowOrCorruptPlaylists() throws Exception {
        final int workers = 6;
        final CountDownLatch ready = new CountDownLatch(workers + 1);
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(workers + 1);
        final AtomicInteger failures = new AtomicInteger();
        final AtomicReference<Throwable> uncaught = new AtomicReference<>();
        final String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 8, "5.5")
                        + "#EXT-X-DISCONTINUITY\n" + segs("http://cdn.a.com/v/seg", 98, 99, "3.03")
                        + "#EXT-X-DISCONTINUITY\n" + segs("http://cdn.a.com/v/seg", 9, 12, "5.5"));
        Runnable purifier = new Runnable() {
            @Override
            public void run() {
                ready.countDown();
                try {
                    start.await();
                    for (int i = 0; i < 1000; i++) {
                        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
                        if (outcome.content != null) {
                            if (outcome.adCount != 2) failures.incrementAndGet();
                            assertStructurallyValid(outcome.content);
                        }
                    }
                } catch (Throwable error) {
                    uncaught.compareAndSet(null, error);
                } finally {
                    done.countDown();
                }
            }
        };
        for (int i = 0; i < workers; i++) {
            Thread thread = new Thread(purifier, "m3u8-regex-reader-" + i);
            thread.setDaemon(true);
            thread.start();
        }
        Thread reloader = new Thread(new Runnable() {
            @Override
            public void run() {
                ready.countDown();
                try {
                    start.await();
                    for (int i = 0; i < 300; i++) {
                        ArrayList<String> rules = new ArrayList<>();
                        rules.add("3.03");
                        VideoParseRuler.addHostRegex("cdn.a.com", rules);
                        if ((i & 15) == 0) VideoParseRuler.clearRule();
                    }
                } catch (Throwable error) {
                    uncaught.compareAndSet(null, error);
                } finally {
                    done.countDown();
                }
            }
        }, "m3u8-config-reloader");
        reloader.setDaemon(true);
        reloader.start();
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        start.countDown();
        assertTrue("hot-reload workers must terminate", done.await(60, TimeUnit.SECONDS));
        assertNull(uncaught.get());
        assertEquals(0, failures.get());
    }

    @Test
    public void regexCacheIncludesFlags() {
        String regex = "boundarycollision";
        RegexUtils.getPattern(regex);
        Pattern insensitive = RegexUtils.getPattern(regex, Pattern.CASE_INSENSITIVE);
        assertTrue((insensitive.flags() & Pattern.CASE_INSENSITIVE) != 0);
        assertTrue(insensitive.matcher("BOUNDARYCOLLISION").find());
    }

    @Test
    public void proxyUrlRoundTripUsesExactlyOneServerDecode() throws Exception {
        String proxyBase = "http://127.0.0.1:9978/m3u8-proxy?url=";
        String[] urls = {
                "http://cdn.a.com/v/seg00001.ts",
                "http://cdn.a.com/v/seg00001.ts?sign=a%2Fb%2Fc&exp=1700000000",
                "http://cdn.a.com/v/seg00001.ts?token=ab+cd",
                "http://cdn.a.com/v/seg00001.ts?token=100%25&x=1",
                "http://cdn.a.com/v/seg00001.ts?auth=key%3D%3D%26x%3D1"
        };
        for (String original : urls) {
            String proxied = M3U8.proxySegments(proxyBase, playlist("#EXTINF:5.5,\n" + original + "\n"));
            String line = null;
            for (String candidate : proxied.split("\\n")) {
                if (candidate.startsWith(proxyBase)) line = candidate;
            }
            assertTrue(line != null);
            String encoded = line.substring(proxyBase.length());
            String afterNanoHttpdDecode = URLDecoder.decode(encoded, "UTF-8");
            assertEquals(original, afterNanoHttpdDecode);
        }
    }

    @Test
    public void opaqueSegmentMapperKeepsSecretsInServerSideTargetMap() {
        String original = "#EXTM3U\r\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://upstream/key?secret=key\"\r\n"
                + "#EXT-X-MAP:URI=\"https://upstream/init.mp4?secret=map\"\r\n#EXTINF:5.5,\r\n"
                + "https://upstream/seg.ts?token=ab%2Bcd&cookie=secret\r\n#EXT-X-ENDLIST\r\n";
        java.util.LinkedHashMap<String, String> targets = new java.util.LinkedHashMap<>();
        AtomicInteger ids = new AtomicInteger();
        String transformed = M3U8.proxySegments(original, upstream -> {
            String id = "segment" + ids.incrementAndGet();
            targets.put(id, upstream);
            return "/m3u8-proxy/opaque-session/" + id;
        });
        assertTrue(transformed.contains("\r\n"));
        assertFalse(transformed.contains("secret"));
        assertFalse(transformed.contains("ab%2Bcd"));
        assertEquals(3, targets.size());
        assertEquals("https://upstream/seg.ts?token=ab%2Bcd&cookie=secret", targets.get("segment3"));
        assertTrue(transformed.contains("URI=\"/m3u8-proxy/opaque-session/segment1\""));
    }

    @Test
    public void resolveAndProxyAllRewritesMultiVariantMasterSubPlaylistsAndDetectsBomAndSyncTracks() {
        String master = "\uFEFF\n#EXTM3U\r\n"
                + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a1\",NAME=\"zh\",URI=\"audio/zh.m3u8\"\r\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=1500000\r\n"
                + "720p/index.m3u8\r\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=3500000\r\n"
                + "1080p/index.m3u8?token=xyz\r\n";
        assertTrue(M3U8.isM3u8Content(master));
        assertTrue(M3U8.hasSynchronizedTracks(master));
        assertTrue(M3U8.isPlaylistResponse("https://cdn.example.com/play?id=1", "application/vnd.apple.mpegurl"));
        assertTrue(M3U8.isDirectNonHlsMediaUrl("https://cdn.example.com/movie.mp4?token=1"));
        assertFalse(M3U8.isDirectNonHlsMediaUrl("https://cdn.example.com/play?token=1"));

        java.util.LinkedHashMap<String, String> targets = new java.util.LinkedHashMap<>();
        AtomicInteger seq = new AtomicInteger();
        String proxied = M3U8.resolveAndProxyAll("https://cdn.example.com/hls/", master, upstream -> {
            String id = "sub" + seq.incrementAndGet();
            targets.put(id, upstream);
            return "http://127.0.0.1:9978/m3u8-proxy/sess/" + id;
        });

        assertTrue(proxied.startsWith("#EXTM3U"));
        assertEquals(3, targets.size());
        assertEquals("https://cdn.example.com/hls/audio/zh.m3u8", targets.get("sub1"));
        assertEquals("https://cdn.example.com/hls/720p/index.m3u8", targets.get("sub2"));
        assertEquals("https://cdn.example.com/hls/1080p/index.m3u8?token=xyz", targets.get("sub3"));
        assertTrue(proxied.contains("URI=\"http://127.0.0.1:9978/m3u8-proxy/sess/sub1\""));
        assertTrue(proxied.contains("http://127.0.0.1:9978/m3u8-proxy/sess/sub2"));
        assertTrue(proxied.contains("http://127.0.0.1:9978/m3u8-proxy/sess/sub3"));
    }

    @Test
    public void bomPrefixedPlaylistIsPurifiedWithoutSkipping() {
        String content = "\uFEFF  \n#EXTM3U\n#EXT-X-TARGETDURATION:6\n"
                + segs("http://cdn.a.com/v/seg", 1, 10, "5.5")
                + "#EXT-X-DISCONTINUITY\n"
                + segs("http://ad.b.com/banner/ad", 1, 2, "3.0")
                + "#EXT-X-DISCONTINUITY\n"
                + segs("http://cdn.a.com/v/seg", 11, 16, "5.5")
                + "#EXT-X-ENDLIST\n";
        M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertNotNull(outcome.content);
        assertEquals(2, outcome.adCount);
        assertFalse(outcome.content.contains("ad.b.com"));
        assertTrue(outcome.content.startsWith("#EXTM3U"));
    }

    @Test
    public void linearPrefixDomainAndFinalizerMatchFrozenLegacyOracle() throws Exception {
        final long seed = 0x51A7L;
        Random random = new Random(seed);
        for (int iteration = 0; iteration < 200; iteration++) {
            int mainCount = 20 + random.nextInt(11);
            int firstAd = 1 + random.nextInt(2);
            int secondAd = 1 + random.nextInt(2);
            boolean domainMode = random.nextBoolean();
            StringBuilder body = new StringBuilder();
            for (int i = 0; i < mainCount; i++) {
                if (i == mainCount / 3 || i == mainCount * 2 / 3) {
                    int adIndex = i == mainCount / 3 ? 0 : 1;
                    int count = adIndex == 0 ? firstAd : secondAd;
                    body.append("#EXT-X-DISCONTINUITY\n#EXT-X-MAP:URI=\"http://ad.b.com/init").append(adIndex).append(".mp4\"\n");
                    for (int ad = 0; ad < count; ad++) {
                        if (random.nextBoolean()) body.append("#EXT-X-BYTERANGE:100@0\n#EXT-X-PROGRAM-DATE-TIME:2024-01-01T00:00:00Z\n");
                        body.append("#EXTINF:3.0,\nhttp://ad.b.com/banner/ad").append(adIndex).append(String.format("%05d.ts\n", ad));
                    }
                    body.append("#EXT-X-DISCONTINUITY\n#EXT-X-KEY:METHOD=NONE\n");
                }
                String prefix = domainMode ? "http://cdn.a.com/v" + (i % 2) + "/seg" : "http://cdn.a.com/v/seg";
                body.append("#EXTINF:5.5,\n").append(prefix).append(String.format("%05d.ts\n", i));
            }
            String resolved = playlist(body.toString());
            LegacyM3U8Oracle.Result legacy = LegacyM3U8Oracle.purify(resolved);
            LegacyM3U8Oracle.Result current = newLinearPrefixOutcome(resolved);
            assertEquals("seed=" + seed + " mode iteration=" + iteration, legacy == null ? "none" : legacy.mode,
                    current == null ? "none" : current.mode);
            assertEquals("seed=" + seed + " ads iteration=" + iteration, legacy == null ? 0 : legacy.adCount,
                    current == null ? 0 : current.adCount);
            if (legacy == null || legacy.content == null) {
                assertEquals("seed=" + seed + " null outcome iteration=" + iteration,
                        legacy == null ? null : legacy.content, current == null ? null : current.content);
            } else {
                assertTrue("seed=" + seed + " iteration=" + iteration,
                        current != null && current.content != null);
                assertArrayEquals("seed=" + seed + " bytes iteration=" + iteration,
                        legacy.content.getBytes(StandardCharsets.UTF_8), current.content.getBytes(StandardCharsets.UTF_8));
            }
        }

        String tombstoned = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"main.key\"\n#EXTINF:5,\nmain.ts\n"
                + "#EXT-X-DISCONTINUITY\n#EXT-X-KEY:METHOD=AES-128,URI=\"ad.key\"\n#EXTINF:3,\n"
                + "\u0001M3U8_REMOVED_SEGMENT\n#EXT-X-DISCONTINUITY\n#EXT-X-KEY:METHOD=NONE\n"
                + "#EXTINF:5,\nnext.ts\n#EXT-X-ENDLIST\n";
        String legacy = LegacyM3U8Oracle.finalizeContent(tombstoned, "\r\n");
        java.lang.reflect.Method finalize = M3U8.class.getDeclaredMethod("finalizePurified", String.class, String.class);
        finalize.setAccessible(true);
        String current = (String) finalize.invoke(null, tombstoned, "\r\n");
        assertEquals(legacy, current);
    }

    @Test
    public void finalizerMatchesLegacyWhenOrdinaryCommentsSeparateKeyTransitions() throws Exception {
        String[] comments = {"# ordinary encoder comment", "#EXT-X-COMMENT:opaque-metadata"};
        for (String comment : comments) {
            String tombstoned = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"ad.key\"\n"
                    + comment + "\n\u0001M3U8_REMOVED_SEGMENT\n"
                    + "#EXT-X-KEY:METHOD=NONE\n#EXTINF:5,\nnext.ts\n#EXT-X-ENDLIST\n";
            String legacy = LegacyM3U8Oracle.finalizeContent(tombstoned, "\n");
            java.lang.reflect.Method finalize = M3U8.class.getDeclaredMethod(
                    "finalizePurified", String.class, String.class);
            finalize.setAccessible(true);
            String current = (String) finalize.invoke(null, tombstoned, "\n");
            assertEquals("comment transition=" + comment + "\nSOURCE:\n" + tombstoned, legacy, current);
        }
    }

    @Test
    public void publicPurifyMatchesLegacyWithCommentAndMapInsideRemovedKeyBlock() {
        String base = "http://cdn.a.com/v/";
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 5, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + "#EXT-X-KEY:METHOD=AES-128,URI=\"http://ad.b.com/b/ad.key\"\n"
                        + "# ordinary encoder comment\n"
                        + "#EXT-X-MAP:URI=\"http://ad.b.com/b/init.mp4\"\n"
                        + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n#EXT-X-KEY:METHOD=NONE\n"
                        + segs("http://cdn.a.com/v/seg", 6, 10, "5.5"));
        String resolved = M3U8.resolveAll(base, content);
        LegacyM3U8Oracle.Result legacy = LegacyM3U8Oracle.purify(resolved);
        assertNotNull("reachable legacy fixture must produce filtered content", legacy);
        assertNotNull("reachable legacy fixture must remain structurally valid", legacy.content);
        M3U8.PurifyOutcome current = M3U8.purifyDetailed(base, content);
        assertEquals("legacy mode\nSOURCE:\n" + content, legacy.mode, current.mode);
        assertEquals("legacy ad count\nSOURCE:\n" + content, legacy.adCount, current.adCount);
        assertArrayEquals("public old/new bytes\nSOURCE:\n" + content,
                legacy.content.getBytes(StandardCharsets.UTF_8),
                current.content == null ? null : current.content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void exactTwoMiBAndPlusOneRetainSizeContract() {
        String prefix = "#EXTM3U\n#EXT-X-ENDLIST\n";
        StringBuilder exact = new StringBuilder(prefix);
        exact.append('#');
        while (exact.length() < M3U8.MAX_PURIFY_CHARS) exact.append('p');
        assertEquals(M3U8.MAX_PURIFY_CHARS, exact.length());
        String belowLimitSource = exact.substring(0, M3U8.MAX_PURIFY_CHARS - 1);
        assertEquals(M3U8.MAX_PURIFY_CHARS - 1, belowLimitSource.length());
        M3U8.PurifyOutcome below = M3U8.purifyDetailed("http://cdn.a.com/v/", belowLimitSource);
        assertNull(below.content);
        assertFalse("B-1 must not be rejected by the size gate", "skip-size".equals(below.mode));
        M3U8.PurifyOutcome belowLimit = M3U8.purifyDetailed("http://cdn.a.com/v/",
                exact.substring(0, M3U8.MAX_PURIFY_CHARS - 1));
        assertNull(belowLimit.content);
        assertFalse("skip-size".equals(belowLimit.mode));
        M3U8.PurifyOutcome atLimit = M3U8.purifyDetailed("http://cdn.a.com/v/", exact.toString());
        assertNull(atLimit.content);
        assertFalse("skip-size".equals(atLimit.mode));
        M3U8.PurifyOutcome overLimit = M3U8.purifyDetailed("http://cdn.a.com/v/", exact.toString() + "x");
        assertNull(overLimit.content);
        assertEquals("skip-size", overLimit.mode);
    }

    @Test
    public void legacyDifferentialCorpusCoversNullCrlfMetadataMalformedAndSizeBoundary() {
        VideoParseRuler.clearRule();
        String base = "http://cdn.a.com/v/";
        String rich = playlist(
                "#EXT-X-KEY:METHOD=AES-128,URI=\"http://cdn.a.com/v/main.key\"\n"
                        + "#EXT-X-MAP:URI=\"http://cdn.a.com/v/init.mp4\"\n"
                        + segs("http://cdn.a.com/v/seg", 1, 10, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + "#EXT-X-KEY:METHOD=AES-128,URI=\"http://ad.b.com/b/ad.key\"\n"
                        + "#EXT-X-MAP:URI=\"http://ad.b.com/b/init.mp4\"\n"
                        + "#EXT-X-BYTERANGE:100@0\n#EXT-X-PROGRAM-DATE-TIME:2024-01-01T00:00:00Z\n"
                        + "#EXTINF:3.0,\nhttp://ad.b.com/b/ad00001.ts\n"
                        + "#EXTINF:3.0,\nhttp://ad.b.com/b/ad00002.ts\n"
                        + "#EXT-X-DISCONTINUITY\n#EXT-X-KEY:METHOD=NONE\n"
                        + segs("http://cdn.a.com/v/seg", 11, 12, "5.5")).replace("\n", "\r\n");
        LegacyM3U8Oracle.Result richLegacy = legacyPublicPurify(base, rich);
        assertTrue("rich fixture must exercise a non-null filtered outcome", richLegacy.content != null);
        assertEquals("prefix", richLegacy.mode);
        assertLegacyMatchesCurrent(base, rich);

        StringBuilder malformed = new StringBuilder("#EXTM3U\n");
        for (int i = 1; i <= 10; i++) malformed.append(String.format("http://cdn.a.com/v/seg%05d.ts\n", i));
        malformed.append("#EXT-X-DISCONTINUITY\n")
                .append("http://ad.b.com/b/ad00001.ts\nhttp://ad.b.com/b/ad00002.ts\n")
                .append("#EXT-X-DISCONTINUITY\n#EXT-X-ENDLIST\n");
        assertEquals("invalid", legacyPublicPurify(base, malformed.toString()).mode);

        String[] corpus = {null, "", "not a playlist", playlist(segs("http://cdn.a.com/v/seg", 1, 10, "5.5")),
                malformed.toString(), rich.replace("\r\n", "\n")};
        for (String sample : corpus) assertLegacyMatchesCurrent(base, sample);

        String prefix = "#EXTM3U\n#EXT-X-ENDLIST\n";
        StringBuilder exact = new StringBuilder(prefix);
        exact.append('#');
        while (exact.length() < M3U8.MAX_PURIFY_CHARS) exact.append('p');
        assertEquals(M3U8.MAX_PURIFY_CHARS, exact.length());
        assertLegacyMatchesCurrent(base, exact.toString());
        assertLegacyMatchesCurrent(base, exact.toString() + "x");
    }

    @Test
    public void validatorMetadataReadsStayLinearUnderDiscontinuityBurst() throws Exception {
        List<String> lines = new ArrayList<>();
        lines.add("#EXTM3U");
        int discontinuities = 128;
        for (int i = 0; i <= discontinuities; i++) {
            lines.add("#EXTINF:5.0,");
            lines.add(String.format("http://cdn.a.com/v/seg%05d.ts", i));
            if (i < discontinuities) {
                lines.add("#EXT-X-DISCONTINUITY");
                for (int metadata = 0; metadata < 4; metadata++) lines.add("# metadata " + metadata);
            }
        }
        lines.add("#EXT-X-ENDLIST");
        CountingList counted = new CountingList(lines);
        java.lang.reflect.Method validate = M3U8.class.getDeclaredMethod("isValidMediaPlaylist", List.class);
        validate.setAccessible(true);
        assertTrue((Boolean) validate.invoke(null, counted));
        int n = counted.size();
        assertTrue("validator did not read the corpus: reads=" + counted.reads, counted.reads >= 3 * n);
        assertTrue("D x N rescan detected: reads=" + counted.reads + ", lines=" + n
                        + ", discontinuities=" + discontinuities,
                counted.reads <= 4 * n + 1);
    }

    @Test
    public void productionValidatorHasNoPerDiscontinuityArrayCopyOrCandidateRescan() throws Exception {
        java.io.File file = new java.io.File("src/main/java/com/github/tvbox/osc/util/M3U8.java");
        if (!file.isFile()) file = new java.io.File("app", file.getPath());
        String source = new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        assertFalse(source.contains("hasOpeningDiscontinuity"));
        assertFalse(source.contains("hasSurvivingSegmentBefore(lines.toArray"));
        assertFalse(source.contains("keyHasSurvivingSegment"));
        assertTrue(source.contains("boolean[] opening"));
        assertTrue(source.contains("int[] nextKeyOrEndlist"));
    }

    @Test
    public void validatorUsesLinearMetadataScansRatherThanDiscontinuityTimesInputAccesses() throws Exception {
        java.lang.reflect.Method validate = M3U8.class.getDeclaredMethod("isValidMediaPlaylist", List.class);
        validate.setAccessible(true);
        for (int discontinuities : new int[]{16, 64, 256}) {
            List<String> lines = new ArrayList<>();
            lines.add("#EXTM3U");
            for (int i = 0; i <= discontinuities; i++) {
                lines.add("#EXTINF:5.0,");
                lines.add("segment" + i + ".ts");
                if (i < discontinuities) lines.add("#EXT-X-DISCONTINUITY");
            }
            lines.add("#EXT-X-ENDLIST");
            CountingList<String> counted = new CountingList<>(lines);
            assertTrue("D=" + discontinuities, (Boolean) validate.invoke(null, counted));
            int n = counted.size();
            int accessBound = 6 * n + 8;
            assertTrue("validator must be O(N), D=" + discontinuities + " N=" + n
                            + " reads=" + counted.reads + " bound=" + accessBound,
                    counted.reads <= accessBound);
        }
    }

    @Test
    public void resolveAndProxySinglePassMatchesTwoPassBytesAndTargets() {
        String rich = "#EXTM3U\r\n#EXT-X-KEY:METHOD=AES-128,URI=\"keys/a.key?sig=a%2Bb\"\r\n"
                + "#EXT-X-MAP:URI=\"init.mp4?sig=x+y\"\r\n#EXT-X-BYTERANGE:100@0\r\n"
                + "#EXTINF:5.0,\r\nseg001.ts?token=one%2Btwo\r\n#EXT-X-ENDLIST\r\n";
        String[] samples = {null, "", rich, rich.replace("\r\n", "\n"),
                "#EXTM3U\n#EXTINF:bad\nrelative segment.ts\n#EXT-X-ENDLIST\n"};
        String[] bases = {"http://cdn.example/v/", ""};
        for (String base : bases) {
            for (String sample : samples) {
                List<String> oldTargets = new ArrayList<>();
                List<String> newTargets = new ArrayList<>();
                String oldValue = M3U8.proxySegments(M3U8.resolveAll(base, sample), upstream -> {
                    oldTargets.add(upstream);
                    return "http://127.0.0.1/opaque/" + oldTargets.size();
                });
                String newValue = M3U8.resolveAndProxySegments(base, sample, upstream -> {
                    newTargets.add(upstream);
                    return "http://127.0.0.1/opaque/" + newTargets.size();
                });
                assertEquals(oldValue, newValue);
                assertEquals(oldTargets, newTargets);
                if (newValue != null) {
                    assertFalse(newValue.contains("Referer="));
                    assertFalse(newValue.contains("Cookie="));
                }
            }
        }
    }

    private static void assertLegacyMatchesCurrent(String base, String content) {
        LegacyM3U8Oracle.Result legacy = legacyPublicPurify(base, content);
        M3U8.PurifyOutcome current = M3U8.purifyDetailed(base, content);
        assertEquals("mode", legacy.mode, current.mode);
        assertEquals("adCount", legacy.adCount, current.adCount);
        assertEquals("null-content contract", legacy.content == null, current.content == null);
        if (legacy.content != null) {
            assertArrayEquals("filtered UTF-8 bytes", legacy.content.getBytes(StandardCharsets.UTF_8),
                    current.content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static LegacyM3U8Oracle.Result legacyPublicPurify(String base, String content) {
        if (content == null || content.length() == 0) return new LegacyM3U8Oracle.Result(null, "none", 0);
        if (content.length() > M3U8.MAX_PURIFY_CHARS) return new LegacyM3U8Oracle.Result(null, "skip-size", 0);
        if (!content.startsWith("#EXTM3U")) return new LegacyM3U8Oracle.Result(null, "none", 0);
        boolean uniformCrlf = content.contains("\r\n")
                && !content.replace("\r\n", "").contains("\n")
                && content.replace("\r\n", "").indexOf('\r') < 0;
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        String resolved = M3U8.resolveAll(base, normalized);
        LegacyM3U8Oracle.Result result = LegacyM3U8Oracle.purify(resolved, uniformCrlf ? "\r\n" : "\n");
        return result == null ? new LegacyM3U8Oracle.Result(null, "none", 0) : result;
    }

    private static LegacyM3U8Oracle.Result newLinearPrefixOutcome(String resolved) throws Exception {
        java.lang.reflect.Method remove = M3U8.class.getDeclaredMethod("removeMinorityUrl", String.class);
        remove.setAccessible(true);
        Object filter = remove.invoke(null, resolved);
        if (filter == null) return null;
        Class<?> type = filter.getClass();
        java.lang.reflect.Field contentField = type.getDeclaredField("content");
        java.lang.reflect.Field modeField = type.getDeclaredField("mode");
        java.lang.reflect.Field countField = type.getDeclaredField("adCount");
        contentField.setAccessible(true);
        modeField.setAccessible(true);
        countField.setAccessible(true);
        String content = (String) contentField.get(filter);
        String mode = (String) modeField.get(filter);
        int count = countField.getInt(filter);
        java.lang.reflect.Method finalize = M3U8.class.getDeclaredMethod("finalizePurified", String.class, String.class);
        finalize.setAccessible(true);
        String finalized = (String) finalize.invoke(null, content, "\n");
        return new LegacyM3U8Oracle.Result(finalized, finalized == null ? "invalid" : mode, count);
    }

    @Test
    public void keyAndMapPurificationMatchesLegacyWithoutLeakingAdKeyIntoMainContent() {
        String content = playlist(
                segs("http://cdn.a.com/v/seg", 1, 10, "5.5")
                        + "#EXT-X-DISCONTINUITY\n"
                        + "#EXT-X-KEY:METHOD=AES-128,URI=\"http://ad.b.com/b/ad.key\"\n"
                        + "#EXT-X-MAP:URI=\"http://ad.b.com/b/init.mp4\"\n"
                        + segs("http://ad.b.com/b/ad", 1, 2, "3.0")
                        + "#EXT-X-DISCONTINUITY\n"
                        + segs("http://cdn.a.com/v/seg", 11, 12, "5.5"));
        LegacyM3U8Oracle.Result legacy = LegacyM3U8Oracle.purify(content);
        assertTrue("legacy oracle must exercise a real purification", legacy != null && legacy.content != null);
        assertEquals(2, legacy.adCount);
        assertFalse(legacy.content.contains("ad.key"));
        M3U8.PurifyOutcome current = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
        assertTrue(current.content != null);
        assertEquals(legacy.adCount, current.adCount);
        assertArrayEquals("KEY+MAP regression must remain byte-identical to pre-C05 behavior; currentRetainedAdKey="
                        + current.content.contains("ad.key"),
                legacy.content.getBytes(StandardCharsets.UTF_8),
                current.content.getBytes(StandardCharsets.UTF_8));
        assertFalse("an orphan ad KEY must not govern surviving main segments",
                current.content.contains("ad.key"));
    }

    @Test
    public void numericRulePoisonMatrixNeverCrashesOrInventsAMatch() {
        String content = playlist(segs("http://cdn.a.com/v/seg", 1, 8, "5.5")
                + "#EXT-X-DISCONTINUITY\n" + segs("http://cdn.a.com/v/seg", 98, 99, "3.03"));
        for (String poison : new String[]{"NaN", "Infinity", "-Infinity", "-0", "0.5",
                "9007199254740992", "9007199254740993", "not-a-number"}) {
            ArrayList<String> rules = new ArrayList<>();
            rules.add(poison);
            VideoParseRuler.addHostRegex("cdn.a.com", rules);
            M3U8.PurifyOutcome outcome = M3U8.purifyDetailed("http://cdn.a.com/v/", content);
            assertNull("poison rule must pass through: " + poison + " error=" + outcome.error, outcome.content);
            assertEquals("poison rule mode: " + poison, "none", outcome.mode);
            assertEquals("poison rule count: " + poison, 0, outcome.adCount);
        }
    }

    @Test
    public void validatorUsesLinearMetadataReadsOnInstrumentedList() throws Exception {
        List<String> values = new ArrayList<>();
        values.add("#EXTM3U");
        int segmentCount = 1000;
        for (int i = 0; i < segmentCount; i++) {
            values.add("#EXT-X-KEY:METHOD=NONE");
            values.add("#EXTINF:5.0,");
            values.add("https://cdn.example/segment" + i + ".ts");
            if (i + 1 < segmentCount) values.add("#EXT-X-DISCONTINUITY");
        }
        values.add("#EXT-X-ENDLIST");
        CountingList instrumented = new CountingList(values);
        java.lang.reflect.Method validator = M3U8.class.getDeclaredMethod("isValidMediaPlaylist", List.class);
        validator.setAccessible(true);
        assertTrue((Boolean) validator.invoke(null, instrumented));
        long linearAllowance = 5L * instrumented.size() + 8L;
        assertTrue("D×N candidate rescan detected: getCalls=" + instrumented.getCalls
                        + " lines=" + instrumented.size(),
                instrumented.getCalls <= linearAllowance);
    }

    private static final class CountingList<T> extends java.util.AbstractList<T> {
        private final List<T> delegate;
        private int reads;
        private long getCalls;

        private CountingList(List<T> delegate) { this.delegate = delegate; }

        @Override public T get(int index) {
            reads++;
            getCalls++;
            return delegate.get(index);
        }

        @Override public int size() { return delegate.size(); }
    }

    // ---------- independent oracle / fixtures ----------

    private static String readTestResource(String name) throws Exception {
        InputStream resource = M3U8Test.class.getResourceAsStream(name);
        assertTrue("missing test resource " + name, resource != null);
        try (InputStream input = resource; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String playlist(String body) {
        return "#EXTM3U\n#EXT-X-TARGETDURATION:6\n" + body + "#EXT-X-ENDLIST\n";
    }

    private static String segs(String prefix, int from, int to, String duration) {
        StringBuilder result = new StringBuilder();
        for (int i = from; i <= to; i++) {
            result.append("#EXTINF:").append(duration).append(",\n");
            result.append(String.format("%s%05d.ts\n", prefix, i));
        }
        return result.toString();
    }

    private static void appendAdBlock(StringBuilder body, String adPrefix, int adCount,
                                      boolean adKey, boolean mainKey, boolean contentFollows) {
        body.append("#EXT-X-DISCONTINUITY\n");
        if (adKey) body.append("#EXT-X-KEY:METHOD=AES-128,URI=\"http://ad.b.com/b/ad.key\"\n");
        for (int i = 1; i <= adCount; i++) {
            body.append("#EXTINF:3.0,\n").append(String.format("%s%04d.ts\n", adPrefix, i));
        }
        body.append("#EXT-X-DISCONTINUITY\n");
        if (adKey && contentFollows) {
            body.append(mainKey
                    ? "#EXT-X-KEY:METHOD=AES-128,URI=\"http://cdn.a.com/v/main.key\"\n"
                    : "#EXT-X-KEY:METHOD=NONE\n");
        }
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int index = 0;
        while ((index = haystack.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static int countSegments(String content) {
        int count = 0;
        for (String line : content.split("\\r\\n|\\r|\\n")) {
            if (line.length() > 0 && line.charAt(0) != '#') count++;
        }
        return count;
    }

    private static void assertStructurallyValid(String content) {
        assertTrue("null playlist", content != null);
        String[] lines = content.split("\\r\\n|\\r|\\n");
        assertTrue(lines.length > 0 && lines[0].startsWith("#EXTM3U"));
        int segments = 0;
        boolean pendingExtinf = false;
        boolean endlist = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            assertFalse("blank/tombstone leaked", line.length() == 0 || line.startsWith("\u0001"));
            if (line.equals("#EXT-X-ENDLIST")) {
                assertFalse(pendingExtinf);
                endlist = true;
            } else if (line.startsWith("#EXTINF")) {
                assertFalse("duplicate EXTINF", pendingExtinf);
                pendingExtinf = true;
            } else if (line.charAt(0) != '#') {
                assertTrue("segment lacks EXTINF", pendingExtinf && !endlist);
                pendingExtinf = false;
                segments++;
            }
            if (line.equals("#EXT-X-DISCONTINUITY")) {
                assertTrue("leading/trailing discontinuity", segments > 0 && i + 1 < lines.length);
                assertFalse(lines[i + 1].equals("#EXT-X-DISCONTINUITY") || lines[i + 1].equals("#EXT-X-ENDLIST"));
            }
            if (line.startsWith("#EXT-X-KEY")) {
                boolean governsSegment = false;
                for (int j = i + 1; j < lines.length; j++) {
                    String next = lines[j];
                    if (next.startsWith("#EXT-X-KEY") || next.equals("#EXT-X-ENDLIST")) break;
                    if (next.charAt(0) != '#') {
                        governsSegment = true;
                        break;
                    }
                }
                assertTrue("orphan KEY", governsSegment);
            }
        }
        assertTrue(segments > 0);
        assertFalse("dangling EXTINF", pendingExtinf);
    }
}
