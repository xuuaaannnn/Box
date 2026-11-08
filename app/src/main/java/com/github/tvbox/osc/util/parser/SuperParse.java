package com.github.tvbox.osc.util.parser;

import android.util.Base64;

import com.github.catvod.crawler.SpiderDebug;
import com.github.tvbox.osc.core.parser.ParserConfigSnapshot;
import com.github.tvbox.osc.core.parser.ParserConfigStore;
import com.github.tvbox.osc.util.LOG;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Facade binding Android Base64/JSON to the immutable, Android-free parser core. */
public final class SuperParse {
    public static final String REQUEST_ID_KEY = "__parserRequestId";
    private static final ParserConfigStore CONFIGS = new ParserConfigStore();
    private static final ConcurrentHashMap<String, RequestContext> REQUESTS = new ConcurrentHashMap<>();
    private static final AtomicLong REVISIONS = new AtomicLong();

    private SuperParse() {
    }

    private static final class RequestContext {
        final ParserConfigSnapshot snapshot;
        final ParserConfigSnapshot.Selection selection;
        RequestContext(ParserConfigSnapshot snapshot, ParserConfigSnapshot.Selection selection) {
            this.snapshot = snapshot;
            this.selection = selection;
        }
    }

    /** Publish all parser fields as one revision. A failed rebuild leaves the old revision active. */
    public static ParserConfigSnapshot reload(LinkedHashMap<String, HashMap<String, String>> jx) {
        if (jx == null) throw new IllegalArgumentException("parser config == null");
        List<ParserConfigSnapshot.Definition> definitions = new ArrayList<>();
        for (Map.Entry<String, HashMap<String, String>> entry : jx.entrySet()) {
            HashMap<String, String> bean = entry.getValue();
            if (bean == null) continue;
            int type;
            try {
                type = Integer.parseInt(bean.get("type"));
            } catch (Exception invalidType) {
                continue;
            }
            if (type != 0 && type != 1) continue;
            String url = bean.get("url");
            if (url == null || url.length() == 0) continue;
            String ext = bean.get("ext") == null ? "" : bean.get("ext");
            List<String> flags = new ArrayList<>();
            try {
                if (ext.length() > 0) {
                    JSONArray array = new JSONObject(ext).getJSONArray("flag");
                    for (int i = 0; i < array.length(); i++) flags.add(array.getString(i));
                }
            } catch (Exception invalidFlags) {
                // A malformed flag list excludes only flag routing; fallback-all behavior is retained.
                SpiderDebug.log(invalidFlags);
            }
            definitions.add(new ParserConfigSnapshot.Definition(entry.getKey(), type, url,
                    type == 1 ? mixUrl(url, ext) : "", flags));
        }
        ParserConfigSnapshot snapshot = new ParserConfigSnapshot(REVISIONS.incrementAndGet(), definitions);
        CONFIGS.publish(snapshot);
        return snapshot;
    }

    public static JSONObject parse(LinkedHashMap<String, HashMap<String, String>> jx, String flag, String url) {
        if (flag == null || url == null) return new JSONObject();
        if (CONFIGS.currentOrNull() == null) reload(jx);
        ParserConfigSnapshot snapshot = CONFIGS.current();
        ParserConfigSnapshot.Selection selection = snapshot.selection(flag);
        String requestId = UUID.randomUUID().toString();
        REQUESTS.put(requestId, new RequestContext(snapshot, selection));
        try {
            if (!selection.webJx().isEmpty()) {
                JSONObject webResult = new JSONObject();
                webResult.put("url", "proxy://go=SuperParse&flag=" + flag
                        + "&request=" + requestId + "&url=" + Base64.encodeToString(url.getBytes("UTF-8"),
                        Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP));
                webResult.put("parse", 1);
                webResult.put("ua", Utils.UaWinChrome);
                webResult.put(REQUEST_ID_KEY, requestId);
                return webResult;
            }
            REQUESTS.remove(requestId);
            return new JSONObject();
        } catch (Exception error) {
            LOG.i("echo-result:" + error.getClass().getSimpleName());
            return new JSONObject();
        }
    }

    public static JSONObject doJsonJx(String requestId, String url) {
        RequestContext context = requestId == null ? null : REQUESTS.get(requestId);
        if (context == null || !context.snapshot.isActive()) return new JSONObject();
        JSONObject result = JsonParallel.parse(context.selection, url, requestId, context.snapshot);
        try {
            result.put(REQUEST_ID_KEY, requestId);
        } catch (Exception error) {
            SpiderDebug.log(error);
        }
        return result;
    }

    /** Legacy entry retained for binary callers; new UI paths always provide a request id. */
    @Deprecated public static JSONObject doJsonJx(LinkedHashMap<String, String> jsonJx, String url) {
        if (jsonJx == null) return new JSONObject();
        LinkedHashMap<String, HashMap<String, String>> raw = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : jsonJx.entrySet()) {
            HashMap<String, String> bean = new HashMap<>();
            bean.put("type", "1");
            bean.put("url", entry.getValue());
            bean.put("ext", "");
            raw.put(entry.getKey(), bean);
        }
        ParserConfigSnapshot snapshot = reload(raw);
        String requestId = UUID.randomUUID().toString();
        REQUESTS.put(requestId, new RequestContext(snapshot, snapshot.selection(null)));
        return doJsonJx(requestId, url);
    }

    public static void stopJsonJx(String requestId) {
        if (requestId == null) return;
        JsonParallel.cancelTasks(requestId);
        REQUESTS.remove(requestId);
    }

    /** Application teardown only: closes each exact request, never a shared dispatcher. */
    public static void stopJsonJx() {
        JsonParallel.cancelTasks();
        REQUESTS.clear();
    }

    private static String mixUrl(String url, String ext) {
        if (ext != null && ext.trim().length() > 0) {
            int idx = url.indexOf("?");
            if (idx > 0) {
                try {
                    return url.substring(0, idx + 1) + "cat_ext=" + Base64.encodeToString(ext.getBytes("UTF-8"),
                            Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP) + "&" + url.substring(idx + 1);
                } catch (Exception impossibleUtf8) {
                    throw new IllegalStateException("UTF-8 unavailable", impossibleUtf8);
                }
            }
        }
        return url;
    }

    public static Object[] loadHtml(String flag, String url, String requestId) {
        RequestContext context = requestId == null ? null : REQUESTS.get(requestId);
        if (context == null || !context.snapshot.isActive()) return null;
        return loadHtml(context.selection.webJx(), url);
    }

    @Deprecated public static Object[] loadHtml(String flag, String url) {
        ParserConfigSnapshot snapshot = CONFIGS.currentOrNull();
        return snapshot == null ? null : loadHtml(snapshot.selection(flag).webJx(), url);
    }

    private static Object[] loadHtml(List<String> jxUrls, String encodedUrl) {
        try {
            String url = new String(Base64.decode(encodedUrl, Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
            String html = "\n<!doctype html>\n<html>\n<head>\n<title>解析</title>\n"
                    + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=utf-8\" />\n"
                    + "<meta http-equiv=\"X-UA-Compatible\" content=\"IE=EmulateIE10\" />\n"
                    + "<meta name=\"renderer\" content=\"webkit|ie-comp|ie-stand\">\n"
                    + "<meta name=\"viewport\" content=\"width=device-width\">\n</head>\n<body>\n<script>\n"
                    + "var apiArray=[#jxs#];\nvar urlPs=\"#url#\";\nvar iframeHtml=\"\";\n"
                    + "for(var i=0;i<apiArray.length;i++){\nvar URL=apiArray[i]+urlPs;\n"
                    + "iframeHtml=iframeHtml+\"<iframe sandbox='allow-scripts allow-same-origin allow-forms' frameborder='0' allowfullscreen='true' webkitallowfullscreen='true' mozallowfullscreen='true' src=\"+URL+\"></iframe>\";\n}\n"
                    + "document.write(iframeHtml);\n</script>\n</body>\n</html>";
            StringBuilder jxs = new StringBuilder();
            for (int i = 0; i < jxUrls.size(); i++) {
                jxs.append("\"").append(jxUrls.get(i)).append("\"");
                if (i < jxUrls.size() - 1) jxs.append(",");
            }
            html = html.replace("#url#", url).replace("#jxs#", jxs.toString());
            return new Object[]{200, "text/html; charset=\"UTF-8\"",
                    new ByteArrayInputStream(html.getBytes("UTF-8"))};
        } catch (Throwable error) {
            SpiderDebug.log(error);
            return null;
        }
    }
}
