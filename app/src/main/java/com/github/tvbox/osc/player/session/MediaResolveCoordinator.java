package com.github.tvbox.osc.player.session;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.PlaybackTrace;
import com.github.tvbox.osc.util.parser.SuperParse;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.HttpHeaders;
import com.lzy.okgo.model.Response;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import me.jessyan.autosize.internal.CustomAdapt;

/**
 * Lean HTTP JSON media URL resolver shared by PlayActivity and PlayFragment.
 * Direct-stream / HTTP JSON parsing only (zero WebView/XWalk sniffing overhead).
 */
public final class MediaResolveCoordinator {
    public interface Host {
        Context context();
        Activity activity();
        CustomAdapt customAdapt();
        Handler handler();
        VodController controller();
        SourceBean sourceBean();
        String activeSessionId();
        boolean isSessionActive(String expectedSessionId);
        boolean isHostAlive();
        void onCancelUpstreamFetch();
        void onResolvedPlayUrl(String expectedSessionId, String url, HashMap<String, String> headers);
        void onResolvedSegmentedUrls(String expectedSessionId, List<String> urls, HashMap<String, String> headers);
        void onParseError(String message, boolean finish);
        void onTip(String msg, boolean loading, boolean err);
        void onToast(String msg);
    }

    public static final class ParsedHeaders {
        public final HashMap<String, String> headers;
        public final String userAgent;

        ParsedHeaders(HashMap<String, String> headers, String userAgent) {
            this.headers = headers;
            this.userAgent = userAgent;
        }
    }

    private final String ownerTag;
    private final Host host;

    private String parseFlag;
    private String webUrl;
    private volatile String parserRequestId;
    private ExecutorService parseThreadPool;

    public MediaResolveCoordinator(String ownerTag, Host host) {
        this.ownerTag = ownerTag;
        this.host = host;
    }

    public static ParsedHeaders parsePlayHeaders(JSONObject info, String url) {
        HashMap<String, String> headers = null;
        String userAgent = null;
        if (info != null && info.has("header")) {
            try {
                JSONObject hds = new JSONObject(info.getString("header"));
                Iterator<String> keys = hds.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    if (headers == null) {
                        headers = new HashMap<>();
                    }
                    String val = hds.getString(key);
                    headers.put(key, val);
                    if (key.equalsIgnoreCase("user-agent")) {
                        userAgent = val.trim();
                    }
                }
            } catch (Throwable ignored) {
                // Malformed header JSON degrades cleanly to default headers.
            }
        }
        return new ParsedHeaders(headers, userAgent);
    }

    public void setWebHeaders(String userAgent, Map<String, String> headers) {
        // Direct HTTP playback passes headers explicitly per request.
    }

    public void resetSniffedCandidates() {
    }

    public boolean hasSniffedCandidate() {
        return false;
    }

    public void drainNextSniffedCandidate() {
    }

    public void initParse(String flag, boolean useParse, String playUrl, final String url) {
        parseFlag = flag;
        webUrl = url;
        ParseBean parseBean = null;
        VodController controller = host.controller();
        if (controller != null) {
            controller.showParse(useParse);
        }
        if (useParse) {
            parseBean = ApiConfig.get().getDefaultParse();
        } else if (playUrl.startsWith("json:")) {
            parseBean = new ParseBean();
            parseBean.setType(1);
            parseBean.setUrl(playUrl.substring(5));
        } else if (playUrl.startsWith("parse:")) {
            String parseRedirect = playUrl.substring(6);
            for (ParseBean pb : ApiConfig.get().getParseBeanList()) {
                if (pb.getName().equals(parseRedirect)) {
                    parseBean = pb;
                    break;
                }
            }
        }
        if (parseBean == null || parseBean.getType() == 0) {
            host.onParseError("该线路需网页播放，请切换其他直连线路", false);
            return;
        }
        doParse(parseBean);
    }

    public void stopParse() {
        host.onCancelUpstreamFetch();
        Handler handler = host.handler();
        if (handler != null) {
            handler.removeMessages(100);
        }
        String activeSession = host.activeSessionId();
        if (activeSession != null) {
            OkGo.getInstance().cancelTag("json_jx:" + activeSession);
        }
        SuperParse.stopJsonJx(parserRequestId);
        parserRequestId = null;
        if (parseThreadPool != null) {
            try {
                parseThreadPool.shutdownNow();
                parseThreadPool = null;
            } catch (Throwable ignored) {
            }
        }
    }

    public void shutdown() {
        stopParse();
    }

    public void doParse(ParseBean pb) {
        if (pb == null || pb.getType() == 0) {
            host.onParseError("该线路需网页播放，请切换其他直连线路", false);
            return;
        }
        stopParse();
        final String parseSessionId = host.activeSessionId();
        final String parseSourceUrl = webUrl;

        if (pb.getType() == 4) {
            parseMix(pb, true);
        } else if (pb.getType() == 1) {
            host.onTip("正在解析播放地址", true, false);
            HttpHeaders reqHeaders = new HttpHeaders();
            try {
                if (pb.getExt() != null) {
                    JSONObject jsonObject = new JSONObject(pb.getExt());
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
                }
            } catch (Throwable ignored) {
            }
            OkGo.<String>get(pb.getUrl() + encodeUrl(parseSourceUrl))
                    .tag("json_jx:" + parseSessionId)
                    .headers(reqHeaders)
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            }
                            throw new IllegalStateException("网络请求错误");
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            if (!host.isSessionActive(parseSessionId)) return;
                            try {
                                JSONObject rs = jsonParse(response.body());
                                if (rs == null) {
                                    host.onParseError("解析错误", false);
                                    return;
                                }
                                HashMap<String, String> headers = extractHeaderMap(parseSessionId, rs);
                                host.onResolvedPlayUrl(parseSessionId, rs.getString("url"), headers);
                            } catch (Throwable e) {
                                host.onParseError("解析错误", false);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            if (host.isSessionActive(parseSessionId)) {
                                host.onParseError("解析错误", false);
                            }
                        }
                    });
        } else if (pb.getType() == 2) {
            host.onTip("正在解析播放地址", true, false);
            parseThreadPool = AppExecutors.newParsePool(ownerTag + "-json-ext");
            LinkedHashMap<String, String> jxs = new LinkedHashMap<>();
            for (ParseBean p : ApiConfig.get().getParseBeanList()) {
                if (p.getType() == 1) {
                    jxs.put(p.getName(), p.mixUrl());
                }
            }
            parseThreadPool.execute(() -> {
                if (!host.isSessionActive(parseSessionId)) return;
                JSONObject rs = ApiConfig.get().jsonExt(pb.getUrl(), jxs, parseSourceUrl);
                if (!host.isSessionActive(parseSessionId)) return;
                if (rs == null || !rs.has("url") || rs.optString("url").isEmpty() || rs.optInt("parse", 0) == 1) {
                    host.onTip("解析错误", false, true);
                    return;
                }
                HashMap<String, String> headers = extractHeaderMap(parseSessionId, rs);
                host.onResolvedPlayUrl(parseSessionId, rs.optString("url", ""), headers);
            });
        } else if (pb.getType() == 3) {
            parseMix(pb, false);
        }
    }

    private void parseMix(ParseBean pb, boolean isSuper) {
        final String parseSessionId = host.activeSessionId();
        final String sourceUrl = webUrl;
        final String sourceFlag = parseFlag;
        host.onTip("正在解析播放地址", true, false);
        final ExecutorService executor = AppExecutors.newParsePool(ownerTag + "-mix");
        parseThreadPool = executor;

        LinkedHashMap<String, HashMap<String, String>> jxs = new LinkedHashMap<>();
        String extendName = "";
        for (ParseBean p : ApiConfig.get().getParseBeanList()) {
            HashMap<String, String> data = new HashMap<>();
            data.put("url", p.getUrl());
            if (p.getUrl().equals(pb.getUrl())) extendName = p.getName();
            data.put("type", p.getType() + "");
            data.put("ext", p.getExt());
            jxs.put(p.getName(), data);
        }
        final String finalExtendName = extendName;
        executor.execute(() -> {
            if (!host.isSessionActive(parseSessionId)) return;
            JSONObject rs;
            if (isSuper) {
                JSONObject seed = SuperParse.parse(jxs, sourceFlag + "123", sourceUrl);
                String superRequestId = seed == null ? "" : seed.optString(SuperParse.REQUEST_ID_KEY, "");
                parserRequestId = superRequestId;
                rs = superRequestId.isEmpty()
                        ? seed
                        : SuperParse.doJsonJx(superRequestId, sourceUrl);
            } else {
                rs = ApiConfig.get().jsonExtMix(sourceFlag + "111", pb.getUrl(), finalExtendName, jxs, sourceUrl);
            }
            if (!host.isSessionActive(parseSessionId)) return;
            if (rs == null || !rs.has("url") || rs.optString("url").isEmpty() || rs.optInt("parse", 0) == 1) {
                host.onTip("解析错误", false, true);
                return;
            }
            HashMap<String, String> headers = extractHeaderMap(parseSessionId, rs);
            host.onResolvedPlayUrl(parseSessionId, rs.optString("url", ""), headers);
        });
    }

    private static HashMap<String, String> extractHeaderMap(String sessionId, JSONObject rs) {
        HashMap<String, String> headers = null;
        if (rs.has("header")) {
            try {
                JSONObject hds = rs.getJSONObject("header");
                Iterator<String> keys = hds.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    if (headers == null) headers = new HashMap<>();
                    headers.put(key, hds.getString(key));
                }
            } catch (Throwable error) {
                PlaybackTrace.error(sessionId, "PARSER_HEADERS", error);
            }
        }
        return headers;
    }

    private static JSONObject jsonParse(String json) throws JSONException {
        JSONObject jsonPlayData = new JSONObject(json);
        String url = jsonPlayData.has("data")
                ? jsonPlayData.getJSONObject("data").getString("url")
                : jsonPlayData.getString("url");
        if (url.startsWith("//")) url = "http:" + url;
        if (!url.startsWith("http")) return null;
        JSONObject headers = new JSONObject();
        String ua = jsonPlayData.optString("user-agent", "");
        if (ua.trim().length() > 0) headers.put("User-Agent", " " + ua);
        String referer = jsonPlayData.optString("referer", "");
        if (referer.trim().length() > 0) headers.put("Referer", " " + referer);
        JSONObject taskResult = new JSONObject();
        taskResult.put("header", headers);
        taskResult.put("url", url);
        return taskResult;
    }

    private static String encodeUrl(String url) {
        try {
            return URLEncoder.encode(url, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
