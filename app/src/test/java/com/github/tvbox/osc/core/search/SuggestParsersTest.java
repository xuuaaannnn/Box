package com.github.tvbox.osc.core.search;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SuggestParsersTest {
    @Test
    public void parsesTencentSmartBoxAcrossAllThreeFieldFallbacks() {
        String payload = "{\"data\":{\"search_data\":{\"vecGroupData\":[{\"group_data\":["
                + "{\"dtReportInfo\":{\"reportData\":{\"keyword_txt\":\"绝命毒师\"}}},"
                + "{\"action\":{\"actionArgs\":{\"search_keyword\":{\"strVal\":\"风骚律师\"}}}},"
                + "{\"cell_info\":{\"title\":\"绝命毒师 电影\"}}"
                + "]}]}}}";
        List<String> result = SuggestParsers.parseTencentSmartBox(payload, 10);
        assertEquals(Arrays.asList("绝命毒师", "风骚律师", "绝命毒师 电影"), result);
    }

    @Test
    public void parsesIqiyiSuggestFallback() {
        String payload = "{\"data\":[{\"name\":\"三体\"},{\"normalize_query\":\"三体 动画\"},{\"name\":\"三体\"}]}";
        List<String> result = SuggestParsers.parseIqiyiSuggest(payload, 10);
        assertEquals(Arrays.asList("三体", "三体 动画"), result);
    }

    @Test
    public void parsesTencentHotSearchWithCleanBadges() {
        String payload = "{\"data\":{\"mapResult\":{\"0\":{\"listInfo\":["
                + "{\"title\":\"《庆余年》 第二季\"},"
                + "{\"title\":\"<繁花>-高清\"}"
                + "]}}}}";
        List<String> legacy = SuggestParsers.parseTencentHotSearch(payload, true, 10);
        assertEquals(2, legacy.size());
        assertTrue(legacy.get(0).endsWith("\uFEFF庆余年"));
        assertTrue(legacy.get(1).endsWith("\uFEFF繁花高清"));
    }

    @Test
    public void handlesMalformedPayloadsGracefully() {
        assertTrue(SuggestParsers.parseTencentSmartBox("{bad", 10).isEmpty());
        assertTrue(SuggestParsers.parseIqiyiSuggest("", 10).isEmpty());
        assertTrue(SuggestParsers.parseTencentHotSearch(null, false, 10).isEmpty());
    }
}
