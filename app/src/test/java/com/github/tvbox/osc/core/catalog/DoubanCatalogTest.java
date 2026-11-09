package com.github.tvbox.osc.core.catalog;

import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DoubanCatalogTest {
    @Test public void categoriesRetainRealDoubanFilters() {
        List<MovieSort.SortData> categories = DoubanCatalog.createCategories("首页");
        assertEquals(6, categories.size());
        assertEquals("my0", categories.get(0).id);
        assertEquals("电影", categories.get(1).name);
        assertEquals("电视剧", categories.get(2).name);
        assertEquals("综艺", categories.get(3).name);
        assertEquals("动漫", categories.get(4).name);
        assertEquals("纪录片", categories.get(5).name);
        for (int i = 1; i < categories.size(); i++) {
            MovieSort.SortData category = categories.get(i);
            assertEquals(5, category.filters.size());
            assertTrue(filter(category, "genres").values.containsKey("儿童"));
            assertTrue(filter(category, "countries").values.containsKey("中国大陆"));
            assertFalse(filter(category, "year_range").values.isEmpty());
            assertEquals("U", filter(category, "sort").values.get("热门"));
            assertEquals("R", filter(category, "sort").values.get("最新"));
            assertEquals("S", filter(category, "sort").values.get("评分最高"));
            for (MovieSort.SortFilter filter : category.filters) {
                assertFalse(filter.values.containsKey("恐怖"));
                assertFalse(filter.values.containsKey("惊悚"));
                assertFalse(filter.values.containsKey("情色"));
            }
        }
        assertTrue(filter(categories.get(1), "douban_tag").values.containsKey("豆瓣高分"));
        assertTrue(filter(categories.get(1), "douban_tag").values.containsKey("冷门佳片"));
        assertFalse(filter(categories.get(1), "douban_tag").values.containsKey("最新"));
    }

    private static MovieSort.SortFilter filter(MovieSort.SortData category, String key) {
        for (MovieSort.SortFilter filter : category.filters) {
            if (key.equals(filter.key)) return filter;
        }
        throw new AssertionError("Missing filter " + key);
    }

    @Test public void queryUsesCategoryFiltersAndTwentyItemPages() {
        MovieSort.SortData movie = DoubanCatalog.createCategories("首页").get(1);
        movie.filterSelect.put("douban_tag", "豆瓣高分");
        movie.filterSelect.put("sort", "S");
        movie.filterSelect.put("genres", "科幻");
        movie.filterSelect.put("countries", "美国");
        movie.filterSelect.put("year_range", "2020,2029");
        Map<String, String> query = DoubanCatalog.queryFor(movie, 3);
        assertEquals("电影,豆瓣高分", query.get("tags"));
        assertEquals("S", query.get("sort"));
        assertEquals("0,10", query.get("range"));
        assertEquals("科幻", query.get("genres"));
        assertEquals("美国", query.get("countries"));
        assertEquals("2020,2029", query.get("year_range"));
        assertEquals("40", query.get("start"));
        assertEquals("20", query.get("limit"));
    }

    @Test public void parserCreatesAggregateSearchEntriesAndMetadata() {
        AbsXml result = DoubanCatalog.parsePage("{\"data\":[{"
                + "\"id\":35373052,\"title\":\"测试电影\",\"rate\":\"8.7\","
                + "\"cover\":\"https://img9.doubanio.com/poster.webp\",\"year\":2024}]}", "电影", 1);
        Movie.Video video = result.movie.videoList.get(0);
        assertEquals("msearch:douban:35373052", video.id);
        assertEquals("", video.sourceKey);
        assertEquals("测试电影", video.name);
        assertEquals("8.7 分", video.note);
        assertEquals(2024, video.year);
        assertTrue(video.pic.contains("doubanio.com"));
        assertEquals(1, result.movie.pagecount);
    }

    @Test public void fullRawPageOffersNextPageEvenWhenDuplicateItemsAreRemoved() {
        JsonArray data = new JsonArray();
        for (int i = 0; i < DoubanCatalog.PAGE_SIZE; i++) {
            JsonObject item = new JsonObject();
            item.addProperty("id", "same-subject");
            item.addProperty("title", "同一条目");
            data.add(item);
        }
        JsonObject root = new JsonObject();
        root.add("data", data);
        AbsXml result = DoubanCatalog.parsePage(root.toString(), "电影", 1);
        assertEquals(1, result.movie.videoList.size());
        assertEquals(2, result.movie.pagecount);
    }

    @Test(expected = IllegalArgumentException.class)
    public void malformedResponseIsNotRenderedAsAnEmptyValidPage() {
        DoubanCatalog.parsePage("<html>rate limited</html>", "电影", 1);
    }
}
