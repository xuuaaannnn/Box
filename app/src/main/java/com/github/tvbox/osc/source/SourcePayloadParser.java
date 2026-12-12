package com.github.tvbox.osc.source;

import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;

import com.github.tvbox.osc.bean.AbsJson;
import com.github.tvbox.osc.bean.AbsSortJson;
import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.network.HttpClientFactory;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.LOG;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Request;
import okhttp3.Response;

/**
 * Cohesive payload parser & URL normalizer shared by all {@link VodSourceDriver} implementations.
 */
public final class SourcePayloadParser {
    private static final String TAG = "SourcePayloadParser";

    private final Gson gson;
    private final HttpClientFactory http;

    public SourcePayloadParser(Gson gson, HttpClientFactory http) {
        this.gson = gson;
        this.http = http;
    }

    public AbsSortXml parseSortJson(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            AbsSortJson sortJson = gson.fromJson(obj, new TypeToken<AbsSortJson>() {}.getType());
            AbsSortXml data = sortJson.toAbsSortXml();
            try {
                if (obj.has("filters")) {
                    LinkedHashMap<String, ArrayList<MovieSort.SortFilter>> sortFilters = new LinkedHashMap<>();
                    JsonObject filters = obj.getAsJsonObject("filters");
                    for (String key : filters.keySet()) {
                        ArrayList<MovieSort.SortFilter> sortFilter = new ArrayList<>();
                        JsonElement one = filters.get(key);
                        if (one.isJsonObject()) {
                            sortFilter.add(parseSortFilter(one.getAsJsonObject()));
                        } else {
                            for (JsonElement ele : one.getAsJsonArray()) {
                                sortFilter.add(parseSortFilter(ele.getAsJsonObject()));
                            }
                        }
                        sortFilters.put(key, sortFilter);
                    }
                    for (MovieSort.SortData sort : data.classes.sortList) {
                        if (sortFilters.containsKey(sort.id) && sortFilters.get(sort.id) != null) {
                            sort.filters = sortFilters.get(sort.id);
                        }
                    }
                }
            } catch (RuntimeException error) {
                Log.e(TAG, "optional sort filters ignored: " + error.getClass().getSimpleName());
            }
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    public AbsSortXml parseSortXml(String xml) {
        if (xml == null || xml.isEmpty()) return null;
        try {
            XStream xstream = new XStream(new DomDriver());
            xstream.autodetectAnnotations(true);
            xstream.processAnnotations(AbsSortXml.class);
            xstream.ignoreUnknownElements();
            xstream.allowTypes(new Class[]{AbsSortXml.class});
            AbsSortXml data = (AbsSortXml) xstream.fromXML(xml);
            for (MovieSort.SortData sort : data.classes.sortList) {
                if (sort.filters == null) {
                    sort.filters = new ArrayList<>();
                }
            }
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    public AbsXml parseVodJson(String json, String sourceKey) {
        if (json == null || json.isEmpty()) return null;
        try {
            AbsJson absJson = gson.fromJson(json, new TypeToken<AbsJson>() {}.getType());
            if (absJson == null) return null;
            AbsXml data = absJson.toAbsXml();
            normalizeUrlBeans(data, sourceKey);
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    public AbsXml parseVodXml(String xml, String sourceKey) {
        if (xml == null || xml.isEmpty()) return null;
        try {
            XStream xstream = new XStream(new DomDriver());
            xstream.autodetectAnnotations(true);
            xstream.processAnnotations(AbsXml.class);
            xstream.ignoreUnknownElements();
            xstream.allowTypes(new Class[]{AbsXml.class});
            String sanitized = xml;
            if (sanitized.contains("<year></year>")) {
                sanitized = sanitized.replace("<year></year>", "<year>0</year>");
            }
            if (sanitized.contains("<state></state>")) {
                sanitized = sanitized.replace("<state></state>", "<state>0</state>");
            }
            AbsXml data = (AbsXml) xstream.fromXML(sanitized);
            normalizeUrlBeans(data, sourceKey);
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    public void normalizeUrlBeans(AbsXml data, String sourceKey) {
        if (data == null || data.movie == null || data.movie.videoList == null) return;
        for (Movie.Video video : data.movie.videoList) {
            if (video.urlBean != null && video.urlBean.infoList != null) {
                for (Movie.Video.UrlBean.UrlInfo urlInfo : video.urlBean.infoList) {
                    String[] entries = urlInfo.urls.contains("#")
                            ? urlInfo.urls.split("#")
                            : new String[]{urlInfo.urls};
                    List<Movie.Video.UrlBean.UrlInfo.InfoBean> infoBeanList = new ArrayList<>();
                    for (String s : entries) {
                        String[] parts = s.split("\\$");
                        if (parts.length > 0) {
                            if (parts.length >= 2) {
                                infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean(parts[0], parts[1]));
                            } else {
                                infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean(
                                        (infoBeanList.size() + 1) + "", parts[0]));
                            }
                        }
                    }
                    urlInfo.beanList = infoBeanList;
                }
            }
            if (video.sourceKey == null) {
                video.sourceKey = sourceKey;
            }
        }
    }

    public static String decodePushPayload(String rawPushUrl) {
        String payload = rawPushUrl.startsWith("push://") ? rawPushUrl.substring(7) : rawPushUrl;
        if (payload.startsWith("b64:")) {
            try {
                return new String(
                        Base64.decode(payload.substring(4), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP),
                        "UTF-8");
            } catch (UnsupportedEncodingException e) {
                return payload;
            }
        }
        return URLDecoder.decode(payload);
    }

    public String resolveKnownShareUrl(String url, String requestTag) {
        if (TextUtils.isEmpty(url) || DefaultConfig.isVideoFormat(url) || !url.contains("/share/")) {
            return url;
        }
        try {
            Request req = new Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0")
                    .tag(requestTag)
                    .build();
            String html;
            try (Response response = http.defaultClient().newCall(req).execute()) {
                if (response.body() == null) return url;
                html = response.body().string();
            }
            String direct = findFirstGroup(html,
                    "playlist\\s*=\\s*'\\[\\{\\\"url\\\":\\\"([^\\\"]+)\\\"\\}\\]'",
                    "main\\s*=\\s*\\\"([^\\\"]+\\.m3u8[^\\\"]*)\\\"",
                    "mp4\\s*=\\s*\\\"([^\\\"]+\\.mp4[^\\\"]*)\\\"");
            if (TextUtils.isEmpty(direct)) return url;
            direct = direct.replace("\\/", "/").trim();
            String resolved = toAbsoluteUrl(url, direct);
            LOG.i("echo--resolveKnownShareUrl: resolved=" + !TextUtils.isEmpty(resolved));
            return TextUtils.isEmpty(resolved) ? url : resolved;
        } catch (Throwable th) {
            LOG.i("echo--resolveKnownShareUrl--error: " + th.getClass().getSimpleName());
            return url;
        }
    }

    private MovieSort.SortFilter parseSortFilter(JsonObject obj) {
        String key = obj.get("key").getAsString();
        String name = obj.get("name").getAsString();
        JsonArray kv = obj.getAsJsonArray("value");
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        for (JsonElement ele : kv) {
            JsonObject eleObj = ele.getAsJsonObject();
            String valuesKey = eleObj.has("n") ? eleObj.get("n").getAsString() : "";
            String valuesValue = eleObj.has("v") ? eleObj.get("v").getAsString() : "";
            values.put(valuesKey, valuesValue);
        }
        MovieSort.SortFilter filter = new MovieSort.SortFilter();
        filter.key = key;
        filter.name = name;
        filter.values = values;
        return filter;
    }

    private static String findFirstGroup(String text, String... patterns) {
        if (TextUtils.isEmpty(text)) return "";
        for (String pattern : patterns) {
            Matcher matcher = Pattern.compile(pattern).matcher(text);
            if (matcher.find()) return matcher.group(1);
        }
        return "";
    }

    private static String toAbsoluteUrl(String base, String url) {
        try {
            if (TextUtils.isEmpty(url)) return "";
            if (url.startsWith("//")) return "https:" + url;
            return URI.create(base).resolve(url).toString();
        } catch (Throwable th) {
            return url;
        }
    }
}
