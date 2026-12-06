package com.github.tvbox.osc.core.search;

import com.github.tvbox.osc.core.playback.M3u8AdRuleSet;

import org.junit.Test;

import java.io.File;
import java.io.FileInputStream;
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

        DummyVod(String sourceKey, String id, String name, String type, String note, int year) {
            this.sourceKey = sourceKey;
            this.id = id;
            this.name = name;
            this.type = type;
            this.note = note;
            this.year = year;
        }
    }

    private static final SearchAggregator.Adapter<DummyVod> ADAPTER = new SearchAggregator.Adapter<DummyVod>() {
        @Override public String sourceKey(DummyVod item) { return item.sourceKey; }
        @Override public String vodId(DummyVod item) { return item.id; }
        @Override public String title(DummyVod item) { return item.name; }
        @Override public String typeName(DummyVod item) { return item.type; }
        @Override public String note(DummyVod item) { return item.note; }
        @Override public int year(DummyVod item) { return item.year; }
    };

    @Test
    public void titleNormalizerAndLocalTokenizerHandleChineseSuffixesAndAdultFilter() {
        assertEquals("三体", TitleNormalizer.normalize("三体\u200B (国语版) [HD]"));
        assertTrue(TitleNormalizer.isAdultContent("伦理片", "任意标题"));
        assertFalse(TitleNormalizer.isAdultContent("科幻片", "流浪地球2"));
        assertTrue(TitleNormalizer.isTrailer("三体 终极预告片", ""));

        List<String> tokens = TitleNormalizer.tokenizeLocal("凡人修仙传 第二季 (国语版)");
        assertTrue(tokens.contains("凡人修仙传"));
        assertTrue(tokens.contains("凡人修仙传 第二季 (国语版)"));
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
        // Same title across two sources groups into 1 card, preferring healthier source
        assertTrue(agg.add(new DummyVod("slow", "1", "三体 (国语版)", "国产剧", "全30集", 2023)));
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
    public void offlinePinyinIndexResolvesRealBundledAssetIncludingPolyphonicTitles() throws Exception {
        File tsv = new File("src/main/assets/search-titles.tsv");
        if (!tsv.isFile()) tsv = new File("app/src/main/assets/search-titles.tsv");
        assertTrue("Bundled search-titles.tsv must exist", tsv.isFile());

        PinyinInitialsIndex index;
        try (FileInputStream in = new FileInputStream(tsv)) {
            index = PinyinInitialsIndex.load(in);
        }
        assertTrue("Expected > 30000 titles", index.size() > 30000);

        List<String> lldq = index.suggest("lldq", 10);
        assertFalse(lldq.isEmpty());
        boolean foundWanderingEarth = false;
        for (String t : lldq) {
            if (t.contains("流浪地球")) {
                foundWanderingEarth = true;
                break;
            }
        }
        assertTrue("Expected 流浪地球 in suggestions for lldq, got: " + lldq, foundWanderingEarth);

        // Polyphonic test: 女人我最大 (primary nrwzd, variants nr|r|w|z|d -> rrwzd also matches)
        List<String> poly = index.suggest("rrwzd", 10);
        assertTrue("Expected 女人我最大 in polyphonic match, got: " + poly, poly.contains("女人我最大"));
        assertFalse(PinyinInitialsIndex.isAsciiInitialsQuery("流浪地球"));
    }
}
