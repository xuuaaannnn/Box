package com.github.tvbox.osc.core.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-Java payload parsers for online search suggestion and hot-search feeds.
 * Decoupled from Android UI and HTTP transport so providers remain composable and JVM-testable.
 */
public final class SuggestParsers {
    private static final List<String> RANK_BADGES_LEGACY = Arrays.asList(
            " ❶ ", " ❷ ", " ❸ ", " ❹ ", " ❺ ", " ❻ ", " ❼ ", " ❽ ", " ❾ ", " ❿ ");
    private static final List<String> RANK_BADGES_MODERN = Arrays.asList(
            "\uD83E\uDD47", "\uD83E\uDD48", "\uD83E\uDD49", " ❹ ", " ❺ ", " ❻ ", " ❼ ", " ❽ ", " ❾ ", " ❿ ");

    private SuggestParsers() {}

    public static List<String> parseTencentSmartBox(String rawJson, int limit) {
        ArrayList<String> online = new ArrayList<>();
        if (rawJson == null || rawJson.isEmpty()) return online;
        try {
            JsonElement json = JsonParser.parseString(rawJson);
            JsonArray groupDataArr = json.getAsJsonObject()
                    .get("data").getAsJsonObject()
                    .get("search_data").getAsJsonObject()
                    .get("vecGroupData").getAsJsonArray()
                    .get(0).getAsJsonObject()
                    .get("group_data").getAsJsonArray();
            for (JsonElement element : groupDataArr) {
                if (!element.isJsonObject()) continue;
                String suggestion = extractSmartBoxKeyword(element.getAsJsonObject());
                if (!suggestion.isEmpty()) {
                    online.add(suggestion);
                }
            }
        } catch (Throwable ignored) {
            // Malformed payload triggers fallback suggest provider.
        }
        return SearchSuggestCache.normalizeSuggestions(online, limit);
    }

    public static List<String> parseIqiyiSuggest(String rawJson, int limit) {
        ArrayList<String> online = new ArrayList<>();
        if (rawJson == null || rawJson.isEmpty()) return online;
        try {
            JsonObject root = JsonParser.parseString(rawJson).getAsJsonObject();
            if (!root.has("data") || !root.get("data").isJsonArray()) return online;
            JsonArray dataArr = root.getAsJsonArray("data");
            for (JsonElement el : dataArr) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                String name = "";
                if (obj.has("name") && !obj.get("name").isJsonNull()) {
                    name = obj.get("name").getAsString().trim();
                } else if (obj.has("normalize_query") && !obj.get("normalize_query").isJsonNull()) {
                    name = obj.get("normalize_query").getAsString().trim();
                }
                if (!name.isEmpty()) {
                    online.add(name);
                }
            }
        } catch (Throwable ignored) {
            // Malformed fallback payload leaves existing history hints intact.
        }
        return SearchSuggestCache.normalizeSuggestions(online, limit);
    }

    public static List<String> parseTencentHotSearch(String rawJson, boolean useLegacyRankBadges, int maxItems) {
        ArrayList<String> hots = new ArrayList<>();
        if (rawJson == null || rawJson.isEmpty()) return hots;
        try {
            JsonObject mapResult = JsonParser.parseString(rawJson)
                    .getAsJsonObject()
                    .get("data").getAsJsonObject()
                    .get("mapResult").getAsJsonObject();
            JsonArray itemList = mapResult.get("0").getAsJsonObject()
                    .get("listInfo").getAsJsonArray();
            List<String> badges = useLegacyRankBadges ? RANK_BADGES_LEGACY : RANK_BADGES_MODERN;
            int count = Math.min(Math.min(maxItems, badges.size()), itemList.size());
            for (int i = 0; i < count; i++) {
                JsonObject obj = itemList.get(i).getAsJsonObject();
                String title = obj.get("title").getAsString().trim()
                        .replaceAll("<|>|《|》|-", "")
                        .split(" ")[0];
                if (!title.isEmpty()) {
                    hots.add(badges.get(i) + "\uFEFF" + title);
                }
            }
        } catch (Throwable ignored) {
            // Best-effort hot search list.
        }
        return hots;
    }

    private static String extractSmartBoxKeyword(JsonObject groupData) {
        if (groupData == null) return "";
        try {
            JsonObject dt = groupData.getAsJsonObject("dtReportInfo");
            if (dt != null && dt.has("reportData")) {
                JsonObject report = dt.getAsJsonObject("reportData");
                if (report != null && report.has("keyword_txt") && !report.get("keyword_txt").isJsonNull()) {
                    String txt = report.get("keyword_txt").getAsString().trim();
                    if (!txt.isEmpty()) return txt;
                }
            }
        } catch (Throwable ignored) {
            // Fall through to actionArgs / cell_info fallback.
        }
        try {
            JsonObject action = groupData.getAsJsonObject("action");
            if (action != null && action.has("actionArgs")) {
                JsonObject args = action.getAsJsonObject("actionArgs");
                if (args != null && args.has("search_keyword")) {
                    JsonObject kw = args.getAsJsonObject("search_keyword");
                    if (kw != null && kw.has("strVal") && !kw.get("strVal").isJsonNull()) {
                        String txt = kw.get("strVal").getAsString().trim();
                        if (!txt.isEmpty()) return txt;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fall through to cell_info title fallback.
        }
        try {
            JsonObject cell = groupData.getAsJsonObject("cell_info");
            if (cell != null && cell.has("title") && !cell.get("title").isJsonNull()) {
                return cell.get("title").getAsString().trim();
            }
        } catch (Throwable ignored) {
            // Ignore malformed item.
        }
        return "";
    }
}
