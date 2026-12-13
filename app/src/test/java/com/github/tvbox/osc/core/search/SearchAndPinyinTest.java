package com.github.tvbox.osc.core.search;

import com.github.tvbox.osc.core.playback.M3u8AdRuleSet;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SearchAndPinyinTest {

    private static final class DummyVod {
        final String sourceKey;
        final String id;
        final String name;
        final String type;
        final String note;
        final int year;
        final String actor;
        final String director;

        DummyVod(String sourceKey, String id, String name, String type, String note, int year) {
            this(sourceKey, id, name, type, note, year, null, null);
        }

        DummyVod(String sourceKey, String id, String name, String type, String note, int year,
                 String actor, String director) {
            this.sourceKey = sourceKey;
            this.id = id;
            this.name = name;
            this.type = type;
            this.note = note;
            this.year = year;
            this.actor = actor;
            this.director = director;
        }
    }

    private static final SearchAggregator.Adapter<DummyVod> ADAPTER = new SearchAggregator.Adapter<DummyVod>() {
        @Override public String sourceKey(DummyVod item) { return item.sourceKey; }
        @Override public String vodId(DummyVod item) { return item.id; }
        @Override public String title(DummyVod item) { return item.name; }
        @Override public String typeName(DummyVod item) { return item.type; }
        @Override public String note(DummyVod item) { return item.note; }
        @Override public int year(DummyVod item) { return item.year; }
        @Override public String actor(DummyVod item) { return item.actor; }
        @Override public String director(DummyVod item) { return item.director; }
    };

    @Test
    public void titleNormalizerAndLocalTokenizerHandleChineseSuffixesAndAdultFilter() {
        assertEquals("三体", TitleNormalizer.normalize("三体\u200B (国语版) [HD]"));
        assertEquals("绝命毒师第1季", TitleNormalizer.normalize("绝命毒师第一季"));
        assertEquals("绝命毒师第1季", TitleNormalizer.normalize("绝命毒师 第1季"));
        assertEquals("绝命毒师第5季", TitleNormalizer.normalize("绝命毒师第五季"));
        assertTrue(TitleNormalizer.isAdultContent("伦理片", "任意标题"));
        assertFalse(TitleNormalizer.isAdultContent("科幻片", "流浪地球2"));
        assertTrue(TitleNormalizer.isTrailer("三体 终极预告片", ""));

        List<String> tokens = TitleNormalizer.tokenizeLocal("凡人修仙传 第二季 (国语版)");
        assertTrue(tokens.contains("凡人修仙传"));
        assertTrue(tokens.contains("凡人修仙传 第二季 (国语版)"));
    }

    @Test
    public void keywordMatchingBlocksBrokenCmsNoiseWhileAllowingSeasonAndPersonMatches() {
        assertTrue(TitleNormalizer.matchesSearchQuery("绝命毒师", "绝命毒师第五季", null, null, true));
        assertTrue(TitleNormalizer.matchesSearchQuery("绝命毒师第5季", "绝命毒师第五季", null, null, true));
        assertTrue(TitleNormalizer.matchesSearchQuery("绝命 毒师", "绝命毒师第一季", null, null, true));
        assertTrue(TitleNormalizer.matchesSearchQuery("绝命毒师", "续命之徒：绝命毒师电影", null, null, true));

        // Broken CMS homepage fallback / loose plot matches must be rejected
        assertFalse(TitleNormalizer.matchesSearchQuery("绝命毒师", "我们现在出发", null, null, true));
        assertFalse(TitleNormalizer.matchesSearchQuery("绝命毒师", "非你莫属2026", null, null, true));
        assertFalse(TitleNormalizer.matchesSearchQuery("绝命毒师", "玩命毒师", null, null, true));
        assertFalse(TitleNormalizer.matchesSearchQuery("绝命毒师", "风骚律师第一季", "鲍勃·奥登科克", null, true));
        assertFalse(TitleNormalizer.matchesSearchQuery("绝命毒师", "同乐者第一季", null, null, true));

        // Actor search works when allowPersonMatch=true, blocked for same-work quick-search
        assertTrue(TitleNormalizer.matchesSearchQuery("周星驰", "功夫", "周星驰,元华", "周星驰", true));
        assertFalse(TitleNormalizer.matchesSearchQuery("周星驰", "功夫", "周星驰,元华", "周星驰", false));
    }

    @Test
    public void searchAggregatorDeduplicatesRanksAndFiltersAdultAndBurnedInAds() {
        SearchAggregator<DummyVod> agg = new SearchAggregator<>(
                "三体",
                ADAPTER,
                key -> "good".equals(key) ? 0.90d : 0.30d,
                M3u8AdRuleSet.createDefault(),
                true
        );

        // Burned-in ad record (hongniu 71759) is filtered out
        assertFalse(agg.add(new DummyVod("hongniu", "71759", "三体", "国产剧", "全30集", 2023)));
        // Adult shelf is filtered out
        assertFalse(agg.add(new DummyVod("good", "10", "三体", "福利", "", 2023)));
        // Unrelated homepage item from broken source is filtered out
        assertFalse(agg.add(new DummyVod("good", "99", "我们现在出发", "综艺", "更新", 2026)));
        // Same title across two sources groups into 1 card (even when one lacks year)
        assertTrue(agg.add(new DummyVod("slow", "1", "三体 (国语版)", "国产剧", "全30集", 0)));
        assertFalse(agg.add(new DummyVod("good", "2", "三体", "国产剧", "全30集", 2023)));
        // Trailer is ranked below exact feature match
        assertTrue(agg.add(new DummyVod("good", "3", "三体 预告片", "国产剧", "预告", 2023)));

        List<SearchAggregator.Group<DummyVod>> groups = agg.rankedGroups();
        assertEquals(2, groups.size());
        assertEquals("good", groups.get(0).primary.sourceKey);
        assertEquals("2", groups.get(0).primary.id);
        assertEquals(2, groups.get(0).sourceCount());
    }

    @Test
    public void searchAggregatorMergesSeasonVariantsAndSplitsDistinctYearsOnly() {
        SearchAggregator<DummyVod> agg = new SearchAggregator<>(
                "绝命毒师", ADAPTER, key -> 0.5d, M3u8AdRuleSet.createDefault(), true);
        assertTrue(agg.add(new DummyVod("s1", "1", "绝命毒师 第一季", "美剧", "全7集", 2008)));
        assertFalse(agg.add(new DummyVod("s2", "2", "绝命毒师第1季", "美剧", "全7集", 0)));
        assertFalse(agg.add(new DummyVod("s3", "3", "绝命毒师第一季 (高清)", "美剧", "全7集", 2008)));
        // Distinct valid year (>1900) stays distinct (e.g. remake)
        assertTrue(agg.add(new DummyVod("s4", "4", "绝命毒师第一季", "美剧", "重制", 2024)));
        assertEquals(2, agg.groupCount());
    }

    @Test
    public void searchResultCacheHandlesTtlLruUnsupportedAndRateLimitDetection() {
        final long[] now = {1000L};
        SearchResultCache<String> cache = new SearchResultCache<>(2, 5000L, 4, 60_000L, () -> now[0]);
        assertFalse(cache.get("s1", "绝命毒师").hit);
        cache.put("s1", "绝命毒师", "payload-1");
        SearchResultCache.Lookup<String> hit = cache.get("s1", "  绝命毒师 ");
        assertTrue(hit.hit);
        assertEquals("payload-1", hit.value);

        // LRU eviction at cap=2
        cache.put("s2", "绝命毒师", "payload-2");
        cache.put("s3", "绝命毒师", "payload-3");
        assertFalse(cache.get("s1", "绝命毒师").hit);
        assertTrue(cache.get("s3", "绝命毒师").hit);

        // TTL expiry
        now[0] += 5001L;
        assertFalse(cache.get("s3", "绝命毒师").hit);

        // Unsupported source memory & payload classifiers
        assertTrue(SearchResultCache.isUnsupportedResponsePayload("暂不支持搜索"));
        assertTrue(SearchResultCache.isRateLimitedPayload("{\"code\":0,\"msg\":\"不要频繁操作\"}"));
        assertFalse(SearchResultCache.isUnsupportedResponsePayload("{\"code\":1,\"list\":[]}"));
        cache.markUnsupported("cms_kuaiche");
        assertTrue(cache.isUnsupported("cms_kuaiche"));
        now[0] += 60_001L;
        assertFalse(cache.isUnsupported("cms_kuaiche"));
    }

    @Test
    public void searchSuggestCacheHandlesLruTtlNormalizationAndHistoryMerge() {
        final long[] now = {1000L};
        SearchSuggestCache cache = new SearchSuggestCache(2, 60_000L, () -> now[0]);
        assertTrue(cache.get("JMDS") == null);

        cache.put("JMDS", Arrays.asList("<hl>绝命毒师</hl>", "绝命毒师第一季", "绝命毒师", " "));
        List<String> cached = cache.get("  jmds ");
        assertEquals(Arrays.asList("绝命毒师", "绝命毒师第一季"), cached);

        // LRU eviction at capacity 2
        cache.put("FSLS", Collections.singletonList("风骚律师"));
        cache.put("LLDQ", Collections.singletonList("流浪地球"));
        assertTrue(cache.get("JMDS") == null);
        assertEquals(Collections.singletonList("流浪地球"), cache.get("LLDQ"));

        // TTL expiry
        now[0] += 60_001L;
        assertTrue(cache.get("LLDQ") == null);

        // Local search history hint matching and deduplicated merge
        List<String> hints = SearchSuggestCache.matchHistory(
                "绝命", Arrays.asList("绝命毒师", "流浪地球", "续命之徒：绝命毒师电影"), 5);
        assertEquals(Arrays.asList("绝命毒师", "续命之徒：绝命毒师电影"), hints);

        List<String> merged = SearchSuggestCache.mergeSuggestions(
                Arrays.asList("<hl>绝命毒师</hl>", "绝命毒师第五季"), hints, 10);
        assertEquals(Arrays.asList("绝命毒师", "绝命毒师第五季", "续命之徒：绝命毒师电影"), merged);
    }

    @Test
    public void searchAggregatorReturnsAllRankedAlternativesForSelectedGroup() {
        SearchAggregator<DummyVod> agg = new SearchAggregator<>(
                "绝命毒师",
                ADAPTER,
                sourceKey -> "fast4k".equals(sourceKey) ? 0.95d : ("mid".equals(sourceKey) ? 0.70d : 0.40d),
                null,
                true);
        DummyVod slow = new DummyVod("slow", "10", "绝命毒师 第一季", "美剧", "更新至07集", 2008);
        DummyVod mid = new DummyVod("mid", "20", "绝命毒师第1季", "美剧", "1080P", 0);
        DummyVod fast = new DummyVod("fast4k", "30", "绝命毒师 第一季", "美剧", "4K蓝光", 2008);
        DummyVod s2 = new DummyVod("fast4k", "40", "绝命毒师 第二季", "美剧", "4K", 2009);

        assertTrue(agg.add(slow));
        assertFalse(agg.add(mid));
        assertFalse(agg.add(fast));
        assertTrue(agg.add(s2));

        List<DummyVod> alts = agg.alternativesFor(fast);
        assertEquals(3, alts.size());
        assertEquals("fast4k", alts.get(0).sourceKey);
        assertEquals("mid", alts.get(1).sourceKey);
        assertEquals("slow", alts.get(2).sourceKey);

        // Season 2 stays strictly isolated from Season 1 alternatives.
        List<DummyVod> s2Alts = agg.alternativesFor(s2);
        assertEquals(1, s2Alts.size());
        assertEquals("40", s2Alts.get(0).id);
    }
}
