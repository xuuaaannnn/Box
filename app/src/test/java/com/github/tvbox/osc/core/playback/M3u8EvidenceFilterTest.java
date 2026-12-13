package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class M3u8EvidenceFilterTest {

    @Test
    public void fingerprintRemovesSameHostRandomNameDiscontinuityAds() {
        StringBuilder sb = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
        for (int i = 0; i < 20; i++) {
            sb.append("#EXTINF:6.000,\nhttps://cdn.example.com/hls/seg_a").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-DISCONTINUITY\n");
        // Real dyttzy ad tuple: [5.567, 2.933, 5.7, 3.333, 1.533] on SAME host & dir!
        sb.append("#EXTINF:5.567,\nhttps://cdn.example.com/hls/rand_99a1.ts\n");
        sb.append("#EXTINF:2.933,\nhttps://cdn.example.com/hls/rand_77b2.ts\n");
        sb.append("#EXTINF:5.700,\nhttps://cdn.example.com/hls/rand_44c3.ts\n");
        sb.append("#EXTINF:3.333,\nhttps://cdn.example.com/hls/rand_22d4.ts\n");
        sb.append("#EXTINF:1.533,\nhttps://cdn.example.com/hls/rand_11e5.ts\n");
        sb.append("#EXT-X-DISCONTINUITY\n");
        for (int i = 20; i < 40; i++) {
            sb.append("#EXTINF:6.000,\nhttps://cdn.example.com/hls/seg_a").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-ENDLIST\n");

        M3u8EvidenceFilter.FilterOutcome outcome = M3u8EvidenceFilter.filterExplicit(
                sb.toString(), "https://cdn.example.com/hls/index.m3u8", "dyttzy", M3u8AdRuleSet.createDefault());

        assertNotNull(outcome.content);
        assertEquals("fingerprint", outcome.mode);
        assertEquals(5, outcome.removedSegments);
        assertFalse(outcome.content.contains("rand_99a1.ts"));
        assertTrue(outcome.content.contains("seg_a0.ts"));
        assertTrue(outcome.content.contains("seg_a39.ts"));
    }

    @Test
    public void markerRemovesPpvodInjectedBlockAndProtectsAesClearAd() {
        StringBuilder sb = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
        sb.append("#EXT-X-KEY:METHOD=AES-128,URI=\"https://cdn.x.com/k.key\"\n");
        for (int i = 0; i < 20; i++) {
            sb.append("#EXTINF:6.0,\nhttps://cdn.x.com/v/p").append(i).append(".ts\n");
        }
        sb.append("# ppvod-ad-injected\n#EXT-X-DISCONTINUITY\n#EXT-X-KEY:METHOD=NONE\n");
        sb.append("#EXTINF:5.0,\nhttps://cdn.x.com/v/ad1.ts\n");
        sb.append("#EXTINF:5.0,\nhttps://cdn.x.com/v/ad2.ts\n");
        sb.append("#EXT-X-DISCONTINUITY\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://cdn.x.com/k.key\"\n");
        for (int i = 20; i < 35; i++) {
            sb.append("#EXTINF:6.0,\nhttps://cdn.x.com/v/p").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-ENDLIST\n");

        M3u8EvidenceFilter.FilterOutcome outcome = M3u8EvidenceFilter.filterExplicit(
                sb.toString(), "https://cdn.x.com/v/index.m3u8", "lzi", M3u8AdRuleSet.createDefault());

        assertNotNull("Clear METHOD=NONE ad inside AES-128 stream must be stripped safely", outcome.content);
        assertEquals("marker", outcome.mode);
        assertEquals(2, outcome.removedSegments);
        assertFalse(outcome.content.contains("ad1.ts"));
        assertTrue(outcome.content.contains("METHOD=AES-128"));
    }

    @Test
    public void encryptedImplicitIvDroppedSegmentAbortsSafely() {
        StringBuilder sb = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
        sb.append("#EXT-X-KEY:METHOD=AES-128,URI=\"https://cdn.x.com/k.key\"\n");
        for (int i = 0; i < 20; i++) {
            sb.append("#EXTINF:6.0,\nhttps://cdn.x.com/v/p").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-CUE-OUT:10\n");
        sb.append("#EXTINF:5.0,\nhttps://cdn.x.com/v/enc_ad.ts\n");
        sb.append("#EXT-X-CUE-IN\n");
        for (int i = 20; i < 30; i++) {
            sb.append("#EXTINF:6.0,\nhttps://cdn.x.com/v/p").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-ENDLIST\n");

        M3u8EvidenceFilter.FilterOutcome outcome = M3u8EvidenceFilter.filterExplicit(
                sb.toString(), "https://cdn.x.com/v/index.m3u8", "any", M3u8AdRuleSet.createDefault());

        assertNull(outcome.content);
        assertEquals("aborted", outcome.mode);
        assertEquals("encrypted-implicit-iv", outcome.reason);
    }

    @Test
    public void cuePathAndForeignAllWorkAndRespectDropRatioCeiling() {
        // Test bfzy path rule
        StringBuilder bf = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
        for (int i = 0; i < 20; i++) {
            bf.append("#EXTINF:6.0,\nhttps://play.bfzy.com/main/s").append(i).append(".ts\n");
        }
        bf.append("#EXT-X-DISCONTINUITY\n#EXTINF:5.0,\nhttps://play.bfzy.com/video/adjump/x1.ts\n#EXT-X-DISCONTINUITY\n");
        for (int i = 20; i < 30; i++) {
            bf.append("#EXTINF:6.0,\nhttps://play.bfzy.com/main/s").append(i).append(".ts\n");
        }
        bf.append("#EXT-X-ENDLIST\n");

        M3u8EvidenceFilter.FilterOutcome pathRes = M3u8EvidenceFilter.filterExplicit(
                bf.toString(), "https://play.bfzy.com/main/index.m3u8", "bfzy", M3u8AdRuleSet.createDefault());
        assertNotNull(pathRes.content);
        assertEquals("path", pathRes.mode);
        assertEquals(1, pathRes.removedSegments);

        // Test foreign block > 15% aborts safely
        StringBuilder tooBig = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
        for (int i = 0; i < 8; i++) {
            tooBig.append("#EXTINF:10.0,\nhttps://main.cdn.com/show/m").append(i).append(".ts\n");
        }
        tooBig.append("#EXT-X-DISCONTINUITY\n");
        tooBig.append("#EXTINF:10.0,\nhttps://other.cdn.com/ad/a1.ts\n");
        tooBig.append("#EXTINF:10.0,\nhttps://other.cdn.com/ad/a2.ts\n");
        tooBig.append("#EXT-X-ENDLIST\n");
        M3u8EvidenceFilter.FilterOutcome aborted = M3u8EvidenceFilter.filterForeign(
                tooBig.toString(), "https://main.cdn.com/show/index.m3u8", null, M3u8AdRuleSet.createDefault());
        assertNull(aborted.content);
        assertEquals("aborted", aborted.mode);
        assertEquals("drop-ratio-exceeded", aborted.reason);
    }

    @Test
    public void excludedRecordIdMatchesBurnedInAdBlacklist() {
        M3u8AdRuleSet rules = M3u8AdRuleSet.createDefault();
        assertTrue(rules.isExcludedRecord("hongniu", null, "71759"));
        assertFalse(rules.isExcludedRecord("hongniu", null, "99999"));
        assertFalse(rules.isExcludedRecord("subo", null, "71759"));
        assertTrue(M3u8AdRuleSet.isValidAdPath("/video/adjump/"));
        assertFalse(M3u8AdRuleSet.isValidAdPath("/"));
        assertFalse(M3u8AdRuleSet.isValidAdPath("/ad/"));
        assertEquals(18.0d, M3u8EvidenceFilter.totalDurationSeconds(
                "#EXTM3U\n#EXTINF:6.0,\na.ts\n#EXTINF:6.0,\nb.ts\n#EXTINF:6.0,\nc.ts\n#EXT-X-ENDLIST"), 0.001d);
        assertEquals(0.0d, M3u8EvidenceFilter.totalDurationSeconds("#EXTM3U\n#EXTINF:6.0,\nlive.ts"), 0.001d);
    }

    @Test
    public void bomLeadingWhitespaceAndPostRollFingerprintAreStripped() {
        StringBuilder sb = new StringBuilder("\uFEFF\n  #EXTM3U\n#EXT-X-TARGETDURATION:6\n");
        for (int i = 0; i < 30; i++) {
            sb.append("#EXTINF:6.000,\nhttps://vod.guoluche.com/20261119/main/s").append(i).append(".ts\n");
        }
        // Mid-roll + trailing post-roll 360zyzz ad block [5.0, 5.0, 5.0, 2.567]
        sb.append("#EXT-X-DISCONTINUITY\n");
        sb.append("#EXTINF:5.000,\nhttps://vod.guoluche.com/20261119/main/ad1.ts\n");
        sb.append("#EXTINF:5.000,\nhttps://vod.guoluche.com/20261119/main/ad2.ts\n");
        sb.append("#EXTINF:5.000,\nhttps://vod.guoluche.com/20261119/main/ad3.ts\n");
        sb.append("#EXTINF:2.567,\nhttps://vod.guoluche.com/20261119/main/ad4.ts\n");
        sb.append("#EXT-X-ENDLIST\n");

        M3u8EvidenceFilter.FilterOutcome outcome = M3u8EvidenceFilter.filterExplicit(
                sb.toString(), "https://vod.guoluche.com/20261119/main/index.m3u8", "cms_360",
                M3u8AdRuleSet.createDefault());

        assertNotNull(outcome.content);
        assertEquals("fingerprint", outcome.mode);
        assertEquals(4, outcome.removedSegments);
        assertFalse(outcome.content.contains("ad1.ts"));
        assertTrue(outcome.content.contains("s29.ts"));
    }

    @Test
    public void liveAuditedIqiyizyFingerprintRemovesInjectedAdBlock() {
        StringBuilder sb = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:6\n");
        for (int i = 0; i < 25; i++) {
            sb.append("#EXTINF:6.000,\nhttps://play.ly166.com:65/stream/show/seg").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-DISCONTINUITY\n");
        sb.append("#EXTINF:4.000,\nhttps://play.ly166.com:65/stream/show/ad1.ts\n");
        sb.append("#EXTINF:4.000,\nhttps://play.ly166.com:65/stream/show/ad2.ts\n");
        sb.append("#EXTINF:4.000,\nhttps://play.ly166.com:65/stream/show/ad3.ts\n");
        sb.append("#EXTINF:4.000,\nhttps://play.ly166.com:65/stream/show/ad4.ts\n");
        sb.append("#EXTINF:1.567,\nhttps://play.ly166.com:65/stream/show/ad5.ts\n");
        sb.append("#EXT-X-DISCONTINUITY\n");
        for (int i = 25; i < 40; i++) {
            sb.append("#EXTINF:6.000,\nhttps://play.ly166.com:65/stream/show/seg").append(i).append(".ts\n");
        }
        sb.append("#EXT-X-ENDLIST\n");

        M3u8EvidenceFilter.FilterOutcome outcome = M3u8EvidenceFilter.filterExplicit(
                sb.toString(), "https://play.ly166.com:65/stream/show/index.m3u8",
                "www_iqiyizyapi_com_provide_vod", M3u8AdRuleSet.createDefault());

        assertNotNull(outcome.content);
        assertEquals("fingerprint", outcome.mode);
        assertEquals(5, outcome.removedSegments);
        assertFalse(outcome.content.contains("ad5.ts"));
    }
}
