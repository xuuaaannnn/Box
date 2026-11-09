package com.github.tvbox.osc.core.catalog;

import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Douban supplies catalog metadata only; playable sources are resolved by aggregate search. */
public final class DoubanCatalog {
    public static final String ENDPOINT = "https://movie.douban.com/j/new_search_subjects";
    public static final int PAGE_SIZE = 20;

    private static final LinkedHashMap<String, String> CATEGORY_TAGS = new LinkedHashMap<>();

    static {
        CATEGORY_TAGS.put("douban:movie", "电影");
        CATEGORY_TAGS.put("douban:tv", "电视剧");
        CATEGORY_TAGS.put("douban:variety", "综艺");
        CATEGORY_TAGS.put("douban:anime", "动漫");
        CATEGORY_TAGS.put("douban:documentary", "纪录片");
    }

    private DoubanCatalog() {
    }

    public static List<MovieSort.SortData> createCategories(String homeLabel) {
        List<MovieSort.SortData> result = new ArrayList<>();
        result.add(new MovieSort.SortData("my0", homeLabel));
        for (Map.Entry<String, String> entry : CATEGORY_TAGS.entrySet()) {
            MovieSort.SortData category = new MovieSort.SortData(entry.getKey(), entry.getValue());
            category.filters = createFilters(entry.getKey());
            result.add(category);
        }
        return result;
    }

    public static Map<String, String> queryFor(MovieSort.SortData category, int page) {
        if (category == null || !CATEGORY_TAGS.containsKey(category.id)) {
            throw new IllegalArgumentException("Unknown Douban category");
        }
        if (page < 1) throw new IllegalArgumentException("page must be >= 1");
        LinkedHashMap<String, String> query = new LinkedHashMap<>();
        query.put("sort", "U");
        query.put("range", "0,10");
        query.put("tags", CATEGORY_TAGS.get(category.id));
        query.put("start", String.valueOf((page - 1) * PAGE_SIZE));
        query.put("limit", String.valueOf(PAGE_SIZE));
        int currentYear = Calendar.getInstance().get(Calendar.YEAR);
        query.put("year_range", "1900," + (currentYear + 1));
        if (category.filterSelect != null) {
            String featuredTag = category.filterSelect.get("douban_tag");
            if (featuredTag != null && !featuredTag.trim().isEmpty()
                    && !CATEGORY_TAGS.get(category.id).equals(featuredTag.trim())) {
                query.put("tags", CATEGORY_TAGS.get(category.id) + "," + featuredTag.trim());
            }
            copyFilter(category.filterSelect, query, "sort");
            copyFilter(category.filterSelect, query, "genres");
            copyFilter(category.filterSelect, query, "countries");
            copyFilter(category.filterSelect, query, "year_range");
        }
        return query;
    }

    public static AbsXml parsePage(String json, String categoryName, int page) {
        JsonObject root;
        try {
            root = new Gson().fromJson(json, JsonObject.class);
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("Invalid Douban JSON", error);
        }
        if (root == null || !root.has("data") || !root.get("data").isJsonArray()) {
            throw new IllegalArgumentException("Douban response does not contain a data array");
        }
        JsonArray data = root.getAsJsonArray("data");
        Movie movie = new Movie();
        movie.page = page;
        movie.pagecount = data.size() < PAGE_SIZE ? page : page + 1;
        movie.pagesize = data.size();
        movie.videoList = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonElement element : data) {
            if (!element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String title = string(item, "title");
            if (title.isEmpty()) continue;
            String subjectId = string(item, "id");
            String key = subjectId.isEmpty() ? title : subjectId;
            if (!seen.add(key)) continue;

            Movie.Video video = new Movie.Video();
            video.id = "msearch:douban:" + key;
            video.sourceKey = "";
            video.name = title;
            video.type = categoryName;
            video.pic = string(item, "cover");
            if (video.pic.isEmpty()) video.pic = string(item, "cover_url");
            String rating = string(item, "rate");
            video.note = rating.isEmpty() ? "" : rating + " 分";
            video.year = integer(item, "year");
            movie.videoList.add(video);
        }
        AbsXml result = new AbsXml();
        result.movie = movie;
        return result;
    }

    private static ArrayList<MovieSort.SortFilter> createFilters(String categoryId) {
        ArrayList<MovieSort.SortFilter> filters = new ArrayList<>();
        filters.add(filter("douban_tag", "精选", curatedTags(categoryId)));
        MovieSort.SortFilter sort = new MovieSort.SortFilter();
        sort.key = "sort";
        sort.name = "排序";
        sort.values = new LinkedHashMap<>();
        sort.values.put("热门", "U");
        sort.values.put("最新", "R");
        sort.values.put("评分最高", "S");
        filters.add(sort);
        filters.add(filter("genres", "类型", genresFor(categoryId)));
        filters.add(filter("countries", "地区", "中国大陆", "中国香港", "中国台湾", "美国", "日本",
                "韩国", "英国", "法国", "德国", "意大利", "西班牙", "印度", "泰国", "俄罗斯", "伊朗",
                "加拿大", "澳大利亚", "新西兰", "爱尔兰", "瑞典", "丹麦", "挪威", "芬兰", "荷兰",
                "比利时", "瑞士", "奥地利", "波兰", "土耳其", "墨西哥", "巴西", "阿根廷", "南非"));
        MovieSort.SortFilter years = new MovieSort.SortFilter();
        years.key = "year_range";
        years.name = "年份";
        years.values = new LinkedHashMap<>();
        int currentYear = Calendar.getInstance().get(Calendar.YEAR);
        for (int year = currentYear; year >= currentYear - 19; year--) {
            years.values.put(String.valueOf(year), year + "," + year);
        }
        years.values.put("2010年代", "2010,2019");
        years.values.put("2000年代", "2000,2009");
        years.values.put("1990年代", "1990,1999");
        years.values.put("1980年代", "1980,1989");
        years.values.put("更早", "1900,1979");
        filters.add(years);
        return filters;
    }

    private static String[] curatedTags(String categoryId) {
        switch (categoryId) {
            case "douban:movie":
                return new String[]{"豆瓣高分", "冷门佳片", "经典"};
            case "douban:tv":
                return new String[]{"国产剧", "美剧", "英剧", "韩剧", "日剧", "港剧"};
            case "douban:variety":
                return new String[]{"真人秀", "脱口秀", "音乐", "美食"};
            case "douban:anime":
                return new String[]{"日本动画", "国产动画", "豆瓣高分", "经典"};
            case "douban:documentary":
                return new String[]{"豆瓣高分", "经典", "自然", "历史", "科学", "美食"};
            default:
                return new String[0];
        }
    }

    private static String[] genresFor(String categoryId) {
        switch (categoryId) {
            case "douban:tv":
                return new String[]{"剧情", "喜剧", "爱情", "科幻", "动画", "悬疑", "奇幻", "冒险",
                        "历史", "武侠", "古装", "家庭", "儿童", "音乐", "歌舞", "传记", "运动", "纪录片",
                        "真人秀", "脱口秀"};
            case "douban:variety":
                return new String[]{"喜剧", "音乐", "歌舞", "家庭", "儿童", "运动", "纪录片",
                        "真人秀", "脱口秀", "冒险"};
            case "douban:anime":
                return new String[]{"剧情", "喜剧", "动作", "爱情", "科幻", "动画", "悬疑", "奇幻",
                        "冒险", "历史", "武侠", "家庭", "儿童", "音乐", "运动"};
            case "douban:documentary":
                return new String[]{"历史", "传记", "音乐", "歌舞", "家庭", "儿童", "运动", "冒险",
                        "灾难", "战争", "纪录片", "短片"};
            default:
                return new String[]{"剧情", "喜剧", "动作", "爱情", "科幻", "动画", "悬疑", "犯罪",
                        "奇幻", "冒险", "战争", "历史", "武侠", "古装", "家庭", "儿童", "音乐", "歌舞",
                        "传记", "运动", "灾难", "西部", "纪录片", "短片"};
        }
    }

    private static MovieSort.SortFilter filter(String key, String name, String... values) {
        MovieSort.SortFilter filter = new MovieSort.SortFilter();
        filter.key = key;
        filter.name = name;
        filter.values = new LinkedHashMap<>();
        for (String value : values) filter.values.put(value, value);
        return filter;
    }

    private static void copyFilter(Map<String, String> selected, Map<String, String> query, String key) {
        String value = selected.get(key);
        if (value != null && !value.trim().isEmpty()) query.put(key, value.trim());
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || value.isJsonNull()) return "";
        try {
            return value.getAsString().trim();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static int integer(JsonObject object, String key) {
        String value = string(object, key);
        if (value.isEmpty()) return 0;
        try {
            return (int) Double.parseDouble(value);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
