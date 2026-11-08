package com.github.tvbox.osc.util.parser;

import android.util.Base64;

import com.github.catvod.crawler.SpiderDebug;
import com.github.tvbox.osc.core.parser.ParserConfigSnapshot;
import com.github.tvbox.osc.core.parser.ParserSession;
import com.github.tvbox.osc.core.parser.ParserTerminal;
import com.github.tvbox.osc.core.parser.ParserTransport;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.OkGoHelper;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Concurrent JSON parsing backed by an isolated, request-owned ParserSession. */
public final class JsonParallel {
    private static final long OVERALL_DEADLINE_MS = 15000L;
    private static final OkHttpClient CLIENT = OkGoHelper.newSharedBuilder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build();
    private static final ConcurrentHashMap<String, ParserSession<JSONObject>> SESSIONS = new ConcurrentHashMap<>();
    private static final ParserTransport TRANSPORT = new ParserTransport() {
        @Override public TransportCall newCall(Endpoint endpoint, String sourceUrl) {
            okhttp3.Request request = new okhttp3.Request.Builder()
                    .url(endpoint.url() + sourceUrl)
                    .headers(Headers.of(endpoint.headers()))
                    .tag("ParseTag:" + endpoint.name())
                    .build();
            Call call = CLIENT.newCall(request);
            return new TransportCall() {
                @Override public TransportResponse execute() throws IOException {
                    Response response = call.execute();
                    return new TransportResponse() {
                        @Override public int statusCode() { return response.code(); }
                        @Override public String readBodyUtf8() throws IOException {
                            if (response.body() == null) throw new IOException("empty response body");
                            return response.body().string();
                        }
                        @Override public void close() { response.close(); }
                    };
                }
                @Override public void cancel() { call.cancel(); }
            };
        }
    };

    private JsonParallel() {
    }

    public static JSONObject parse(ParserConfigSnapshot.Selection selection, String url,
                                   String requestId, ParserConfigSnapshot snapshot) {
        if (selection == null || snapshot == null || requestId == null || url == null) return new JSONObject();
        List<ParserTransport.Endpoint> endpoints = new ArrayList<>();
        for (Map.Entry<String, String> entry : selection.jsonJx().entrySet()) {
            HashMap<String, String> headers = getReqHeader(entry.getValue());
            String realUrl = headers.remove("url");
            if (realUrl == null || realUrl.length() == 0) continue;
            endpoints.add(new ParserTransport.Endpoint(entry.getKey(), realUrl, headers));
        }
        ParserTransport.Request request = new ParserTransport.Request(requestId, url, OVERALL_DEADLINE_MS,
                snapshot, endpoints);
        ParserSession<JSONObject> session = new ParserSession<>(request, TRANSPORT,
                (sourceUrl, body, endpointName) -> {
                    JSONObject result = Utils.jsonParse(sourceUrl, body);
                    if (result == null) return null;
                    result.put("jxFrom", endpointName);
                    return result;
                }, endpointCount -> AppExecutors.newParsePool("json-parallel"), System::nanoTime, null);
        ParserSession<JSONObject> previous = SESSIONS.put(requestId, session);
        if (previous != null && previous != session) previous.close();
        try {
            ParserTerminal<JSONObject> terminal = session.execute();
            if (terminal.status() == ParserTerminal.Status.SUCCEEDED && terminal.value() != null) {
                return terminal.value();
            }
            if (!session.cleanupErrors().isEmpty()) {
                SpiderDebug.log(new IOException("parser cleanup: " + session.cleanupErrors()));
            }
            return new JSONObject();
        } finally {
            session.close();
            synchronized (SESSIONS) {
                if (SESSIONS.get(requestId) == session) SESSIONS.remove(requestId);
            }
        }
    }

    /** Cancel only the Calls/futures/executor owned by this parser request. */
    public static void cancelTasks(String requestId) {
        if (requestId == null) return;
        ParserSession<JSONObject> session = SESSIONS.remove(requestId);
        if (session != null) session.close();
    }

    /** Application teardown may close every registered request, but never a shared dispatcher. */
    public static void cancelTasks() {
        List<Map.Entry<String, ParserSession<JSONObject>>> snapshot = new ArrayList<>(SESSIONS.entrySet());
        SESSIONS.clear();
        for (Map.Entry<String, ParserSession<JSONObject>> entry : snapshot) entry.getValue().close();
    }

    public static HashMap<String, String> getReqHeader(String url) {
        HashMap<String, String> reqHeaders = new HashMap<>();
        reqHeaders.put("url", url);
        if (url != null && url.contains("cat_ext")) {
            try {
                int start = url.indexOf("cat_ext=");
                int end = url.indexOf("&", start);
                if (end <= start) throw new IllegalArgumentException("cat_ext terminator missing");
                String ext = url.substring(start + 8, end);
                ext = new String(Base64.decode(ext, Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
                String newUrl = url.substring(0, start) + url.substring(end + 1);
                JSONObject jsonObject = new JSONObject(ext);
                if (jsonObject.has("header")) {
                    JSONObject headerJson = jsonObject.optJSONObject("header");
                    if (headerJson != null) {
                        Iterator<String> keys = headerJson.keys();
                        while (keys.hasNext()) {
                            String key = keys.next();
                            reqHeaders.put(key, headerJson.optString(key, ""));
                        }
                    }
                }
                reqHeaders.put("url", newUrl);
            } catch (Throwable error) {
                // Invalid optional cat_ext falls back to the original endpoint and remains diagnosable.
                SpiderDebug.log(error);
            }
        }
        return reqHeaders;
    }
}
