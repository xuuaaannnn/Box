package com.github.tvbox.osc.player.session;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.http.SslError;
import android.os.Build;
import android.os.Handler;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.util.AdBlocker;
import com.github.tvbox.osc.util.AppExecutors;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.LowEndProfile;
import com.github.tvbox.osc.util.PlaybackTrace;
import com.github.tvbox.osc.util.VideoParseRuler;
import com.github.tvbox.osc.util.XWalkUtils;
import com.github.tvbox.osc.util.parser.SuperParse;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.HttpHeaders;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;

import org.json.JSONException;
import org.json.JSONObject;
import org.xwalk.core.XWalkJavascriptResult;
import org.xwalk.core.XWalkResourceClient;
import org.xwalk.core.XWalkSettings;
import org.xwalk.core.XWalkUIClient;
import org.xwalk.core.XWalkView;
import org.xwalk.core.XWalkWebResourceRequest;
import org.xwalk.core.XWalkWebResourceResponse;

import java.io.ByteArrayInputStream;
import java.net.URLEncoder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

import me.jessyan.autosize.AutoSize;
import me.jessyan.autosize.internal.CustomAdapt;

/**
 * Unified media URL parser and WebView/XWalk sniffing coordinator shared by PlayActivity and PlayFragment.
 * Consolidates Type 0/1/2/3/4 (WebView sniff, JSON parse, JSON ext, JSON mix, SuperParse),
 * generation-bound SysWebClient/XWalkWebClient callbacks, sniff candidate queue management,
 * and automatic WebView destruction on low-RAM TV devices once sniffing completes.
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
    private String webUserAgent;
    private Map<String, String> webHeaderMap;
    private ExecutorService parseThreadPool;

    private XWalkView xwalkWebView;
    private XWalkWebClient x5WebClient;
    private WebView sysWebView;
    private SysWebClient sysWebClient;

    private final ConcurrentHashMap<String, Boolean> loadedUrls = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<String> loadFoundVideoUrls = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, HashMap<String, String>> loadFoundVideoUrlsHeader = new ConcurrentHashMap<>();
    private final AtomicInteger loadFoundCount = new AtomicInteger(0);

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
                    } else if (key.equalsIgnoreCase("cookie")) {
                        for (String split : val.split(";")) {
                            CookieManager.getInstance().setCookie(url, split.trim());
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Malformed spider header JSON degrades cleanly to default headers.
            }
        }
        return new ParsedHeaders(headers, userAgent);
    }

    public void setWebHeaders(String userAgent, Map<String, String> headers) {
        this.webUserAgent = userAgent;
        this.webHeaderMap = headers;
    }

    public void resetSniffedCandidates() {
        loadFoundCount.set(0);
        loadFoundVideoUrls.clear();
        loadFoundVideoUrlsHeader.clear();
    }

    public boolean hasSniffedCandidate() {
        return !loadFoundVideoUrls.isEmpty();
    }

    public void drainNextSniffedCandidate() {
        String videoUrl = loadFoundVideoUrls.poll();
        if (videoUrl == null) return;
        HashMap<String, String> header = loadFoundVideoUrlsHeader.get(videoUrl);
        host.onResolvedPlayUrl(host.activeSessionId(), videoUrl, header);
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
        } else {
            if (playUrl.startsWith("json:")) {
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
            if (parseBean == null) {
                parseBean = new ParseBean();
                parseBean.setType(0);
                parseBean.setUrl(playUrl);
            }
        }
        if (parseBean == null) {
            host.onParseError("解析错误", false);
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
        stopLoadWebView(host.activeSessionId(), false, false);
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
            } catch (Throwable th) {
                th.printStackTrace();
            }
        }
    }

    public void shutdown() {
        stopLoadWebView(host.activeSessionId(), true, true);
        stopParse();
        resetSniffedCandidates();
        loadedUrls.clear();
    }

    public void doParse(ParseBean pb) {
        if (pb == null) {
            host.onParseError("解析错误", false);
            return;
        }
        stopParse();
        final String parseSessionId = host.activeSessionId();
        final String parseSourceUrl = webUrl;
        resetSniffedCandidates();

        if (pb.getType() == 4) {
            parseMix(pb, true);
        } else if (pb.getType() == 0) {
            host.onTip("正在嗅探播放地址", true, false);
            Handler handler = host.handler();
            if (handler != null) {
                handler.removeMessages(100);
                handler.sendEmptyMessageDelayed(100, 20 * 1000);
            }
            if (pb.getExt() != null) {
                try {
                    HashMap<String, String> reqHeaders = new HashMap<>();
                    JSONObject jsonObject = new JSONObject(pb.getExt());
                    if (jsonObject.has("header")) {
                        JSONObject headerJson = jsonObject.optJSONObject("header");
                        if (headerJson != null) {
                            Iterator<String> keys = headerJson.keys();
                            while (keys.hasNext()) {
                                String key = keys.next();
                                if (key.equalsIgnoreCase("user-agent")) {
                                    webUserAgent = headerJson.getString(key).trim();
                                } else {
                                    reqHeaders.put(key, headerJson.optString(key, ""));
                                }
                            }
                            if (reqHeaders.size() > 0) webHeaderMap = reqHeaders;
                        }
                    }
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
            loadWebView(parseSessionId, pb.getUrl() + parseSourceUrl);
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
            } catch (Throwable e) {
                e.printStackTrace();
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
                            String json = response.body();
                            try {
                                JSONObject rs = jsonParse(parseSourceUrl, json);
                                if (rs == null) {
                                    host.onParseError("解析错误", false);
                                    return;
                                }
                                HashMap<String, String> headers = extractHeaderMap(parseSessionId, rs);
                                host.onResolvedPlayUrl(parseSessionId, rs.getString("url"), headers);
                            } catch (Throwable e) {
                                e.printStackTrace();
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
                if (rs == null || !rs.has("url") || rs.optString("url").isEmpty()) {
                    host.onTip("解析错误", false, true);
                    return;
                }
                HashMap<String, String> headers = extractHeaderMap(parseSessionId, rs);
                notifyJxFrom(parseSessionId, rs);
                boolean parseWV = rs.optInt("parse", 0) == 1;
                if (parseWV) {
                    String wvUrl = DefaultConfig.checkReplaceProxy(rs.optString("url", ""));
                    runOnHostUi(() -> loadWebView(parseSessionId, wvUrl));
                } else {
                    host.onResolvedPlayUrl(parseSessionId, rs.optString("url", ""), headers);
                }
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
            if (isSuper) {
                JSONObject rs = SuperParse.parse(jxs, sourceFlag + "123", sourceUrl);
                final String superRequestId = rs.optString(SuperParse.REQUEST_ID_KEY, null);
                if (!host.isSessionActive(parseSessionId)) {
                    SuperParse.stopJsonJx(superRequestId);
                    return;
                }
                parserRequestId = superRequestId;
                if (!rs.has("url") || rs.optString("url").isEmpty()) {
                    host.onTip("解析错误", false, true);
                } else if (rs.optInt("parse", 0) == 1) {
                    if (rs.has("ua")) webUserAgent = rs.optString("ua").trim();
                    host.onTip("超级解析中", true, false);
                    runOnHostUi(() -> {
                        if (!host.isSessionActive(parseSessionId)) return;
                        String mixParseUrl = DefaultConfig.checkReplaceProxy(rs.optString("url", ""));
                        stopLoadWebView(parseSessionId, false, false);
                        Handler handler = host.handler();
                        if (handler != null) {
                            handler.removeMessages(100);
                            handler.sendEmptyMessageDelayed(100, 20 * 1000);
                        }
                        loadWebView(parseSessionId, mixParseUrl);
                    });
                    executor.execute(() -> {
                        if (!host.isSessionActive(parseSessionId)) return;
                        JSONObject res = SuperParse.doJsonJx(superRequestId, sourceUrl);
                        rsJsonJx(parseSessionId, res, true);
                    });
                } else {
                    rsJsonJx(parseSessionId, rs, false);
                }
            } else {
                JSONObject rs = ApiConfig.get().jsonExtMix(sourceFlag + "111", pb.getUrl(), finalExtendName, jxs, sourceUrl);
                if (!host.isSessionActive(parseSessionId)) return;
                if (rs == null || !rs.has("url") || rs.optString("url").isEmpty()) {
                    host.onTip("解析错误", false, true);
                } else if (rs.optInt("parse", 0) == 1) {
                    if (rs.has("ua")) webUserAgent = rs.optString("ua").trim();
                    runOnHostUi(() -> {
                        if (!host.isSessionActive(parseSessionId)) return;
                        String mixParseUrl = DefaultConfig.checkReplaceProxy(rs.optString("url", ""));
                        stopParse();
                        host.onTip("正在嗅探播放地址", true, false);
                        Handler handler = host.handler();
                        if (handler != null) {
                            handler.removeMessages(100);
                            handler.sendEmptyMessageDelayed(100, 20 * 1000);
                        }
                        loadWebView(parseSessionId, mixParseUrl);
                    });
                } else {
                    rsJsonJx(parseSessionId, rs, false);
                }
            }
        });
    }

    private void rsJsonJx(String expectedSessionId, JSONObject rs, boolean isSuper) {
        if (!host.isSessionActive(expectedSessionId) || rs == null) return;
        if (isSuper) {
            if (!rs.has("url")) return;
            stopLoadWebView(expectedSessionId, shouldDestroyWebViewOnIdle(), false);
        }
        HashMap<String, String> headers = extractHeaderMap(expectedSessionId, rs);
        notifyJxFrom(expectedSessionId, rs);
        host.onResolvedPlayUrl(expectedSessionId, rs.optString("url", ""), headers);
    }

    private void notifyJxFrom(String expectedSessionId, JSONObject rs) {
        if (!rs.has("jxFrom")) return;
        final String from = rs.optString("jxFrom");
        runOnHostUi(() -> {
            if (host.isSessionActive(expectedSessionId)) {
                host.onToast("解析来自:" + from);
            }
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

    private static JSONObject jsonParse(String input, String json) throws JSONException {
        JSONObject jsonPlayData = new JSONObject(json);
        String url;
        if (jsonPlayData.has("data")) {
            url = jsonPlayData.getJSONObject("data").getString("url");
        } else {
            url = jsonPlayData.getString("url");
        }
        if (url.startsWith("//")) {
            url = "http:" + url;
        }
        if (!url.startsWith("http")) {
            return null;
        }
        JSONObject headers = new JSONObject();
        String ua = jsonPlayData.optString("user-agent", "");
        if (ua.trim().length() > 0) {
            headers.put("User-Agent", " " + ua);
        }
        String referer = jsonPlayData.optString("referer", "");
        if (referer.trim().length() > 0) {
            headers.put("Referer", " " + referer);
        }
        JSONObject taskResult = new JSONObject();
        taskResult.put("header", headers);
        taskResult.put("url", url);
        return taskResult;
    }

    private static String encodeUrl(String url) {
        try {
            return URLEncoder.encode(url, "UTF-8");
        } catch (Exception e) {
            return url;
        }
    }

    private boolean shouldDestroyWebViewOnIdle() {
        Context ctx = host.context();
        return ctx != null && LowEndProfile.isLowEndDevice(ctx);
    }

    private void runOnHostUi(Runnable task) {
        Activity activity = host.activity();
        if (activity == null || !host.isHostAlive()) return;
        activity.runOnUiThread(task);
    }

    private void loadWebView(String expectedSessionId, String url) {
        if (!host.isSessionActive(expectedSessionId)) return;
        if (sysWebView == null && xwalkWebView == null) {
            boolean useSystemWebView = Hawk.get(HawkConfig.PARSE_WEBVIEW, true);
            if (!useSystemWebView) {
                Context ctx = host.context();
                if (ctx == null) return;
                XWalkUtils.tryUseXWalk(ctx, new XWalkUtils.XWalkState() {
                    @Override
                    public void success() {
                        if (!host.isSessionActive(expectedSessionId)) return;
                        SourceBean bean = host.sourceBean();
                        boolean forceSystem = bean != null && !TextUtils.isEmpty(bean.getClickSelector());
                        initWebView(forceSystem);
                        loadUrl(expectedSessionId, url);
                    }

                    @Override
                    public void fail() {
                        if (!host.isSessionActive(expectedSessionId)) return;
                        host.onToast("XWalkView不兼容，已替换为系统自带WebView");
                        initWebView(true);
                        loadUrl(expectedSessionId, url);
                    }

                    @Override
                    public void ignore() {
                        if (!host.isSessionActive(expectedSessionId)) return;
                        host.onToast("XWalkView运行组件未下载，已替换为系统自带WebView");
                        initWebView(true);
                        loadUrl(expectedSessionId, url);
                    }
                });
            } else {
                initWebView(true);
                loadUrl(expectedSessionId, url);
            }
        } else {
            loadUrl(expectedSessionId, url);
        }
    }

    private void initWebView(boolean useSystemWebView) {
        Context ctx = host.context();
        if (ctx == null) return;
        if (useSystemWebView) {
            sysWebView = new MyWebView(ctx);
            configWebViewSys(sysWebView);
        } else {
            xwalkWebView = new MyXWalkView(ctx);
            configWebViewX5(xwalkWebView);
        }
    }

    private void loadUrl(String expectedSessionId, String url) {
        runOnHostUi(() -> {
            if (!host.isSessionActive(expectedSessionId)) return;
            if (xwalkWebView != null) {
                xwalkWebView.stopLoading();
                if (webUserAgent != null) {
                    xwalkWebView.getSettings().setUserAgentString(webUserAgent);
                }
                x5WebClient = new XWalkWebClient(xwalkWebView, expectedSessionId);
                xwalkWebView.setResourceClient(x5WebClient);
                if (webHeaderMap != null) {
                    xwalkWebView.loadUrl(url, webHeaderMap);
                } else {
                    xwalkWebView.loadUrl(url);
                }
            }
            if (sysWebView != null) {
                sysWebView.stopLoading();
                if (webUserAgent != null) {
                    sysWebView.getSettings().setUserAgentString(webUserAgent);
                }
                sysWebClient = new SysWebClient(expectedSessionId);
                sysWebView.setWebViewClient(sysWebClient);
                if (webHeaderMap != null) {
                    sysWebView.loadUrl(url, webHeaderMap);
                } else {
                    sysWebView.loadUrl(url);
                }
            }
        });
    }

    private void stopLoadWebView(String expectedSessionId, boolean destroy, boolean force) {
        Activity activity = host.activity();
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            if (!force && !TextUtils.equals(expectedSessionId, host.activeSessionId())) return;
            if (xwalkWebView != null) {
                xwalkWebView.stopLoading();
                xwalkWebView.loadUrl("about:blank");
                if (destroy) {
                    detachFromParent(xwalkWebView);
                    xwalkWebView.removeAllViews();
                    xwalkWebView.onDestroy();
                    xwalkWebView = null;
                }
            }
            if (sysWebView != null) {
                sysWebView.stopLoading();
                sysWebView.loadUrl("about:blank");
                if (destroy) {
                    detachFromParent(sysWebView);
                    sysWebView.removeAllViews();
                    sysWebView.destroy();
                    sysWebView = null;
                }
            }
        });
    }

    private static void detachFromParent(View view) {
        ViewParent parent = view.getParent();
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).removeView(view);
        }
    }

    private boolean checkVideoFormat(String url) {
        try {
            if (url.contains("url=http") || url.contains(".html")) {
                return false;
            }
            SourceBean bean = host.sourceBean();
            if (bean != null && bean.getType() == 3) {
                Spider sp = ApiConfig.get().getCSP(bean);
                if (sp != null && sp.manualVideoCheck()) {
                    return sp.isVideoFormat(url);
                }
            }
            return VideoParseRuler.checkIsVideoForParse(webUrl, url);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean yxdm(String sessionId, String url, Map<String, String> headers) {
        if (url.startsWith("https://www.ziyuantt.com/") && url.endsWith(".mp4")) {
            int st = url.indexOf("&url=");
            if (st > 1) {
                String[] urls = url.substring(st + 5).split("\\|");
                if (urls.length < 2) return false;
                stopLoadWebView(sessionId, shouldDestroyWebViewOnIdle(), false);
                HashMap<String, String> hm = new HashMap<>();
                if (headers != null && headers.keySet().size() > 0) {
                    for (String k : headers.keySet()) {
                        hm.put(k, " " + headers.get(k));
                    }
                }
                loadFoundVideoUrls.add(urls[0]);
                loadFoundVideoUrlsHeader.put(urls[0], hm);
                host.onResolvedSegmentedUrls(sessionId, Arrays.asList(urls), hm);
                return true;
            }
        }
        return false;
    }

    private class MyWebView extends WebView {
        MyWebView(@NonNull Context context) {
            super(context);
        }

        @Override
        public void setOverScrollMode(int mode) {
            super.setOverScrollMode(mode);
            Activity activity = host.activity();
            CustomAdapt adapt = host.customAdapt();
            if (activity != null && adapt != null) {
                AutoSize.autoConvertDensityOfCustomAdapt(activity, adapt);
            }
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return false;
        }
    }

    private class MyXWalkView extends XWalkView {
        MyXWalkView(Context context) {
            super(context);
        }

        @Override
        public void setOverScrollMode(int mode) {
            super.setOverScrollMode(mode);
            Activity activity = host.activity();
            CustomAdapt adapt = host.customAdapt();
            if (activity != null && adapt != null) {
                AutoSize.autoConvertDensityOfCustomAdapt(activity, adapt);
            }
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return false;
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configWebViewSys(WebView webView) {
        Activity activity = host.activity();
        if (webView == null || activity == null || !host.isHostAlive()) return;
        ViewGroup.LayoutParams layoutParams = Hawk.get(HawkConfig.DEBUG_OPEN, false)
                ? new ViewGroup.LayoutParams(800, 400)
                : new ViewGroup.LayoutParams(1, 1);
        webView.setFocusable(false);
        webView.setFocusableInTouchMode(false);
        webView.clearFocus();
        webView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        activity.addContentView(webView, layoutParams);

        final WebSettings settings = webView.getSettings();
        settings.setNeedInitialFocus(false);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setDatabaseEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            settings.setMediaPlaybackRequiresUserGesture(false);
        }
        settings.setBlockNetworkImage(!Hawk.get(HawkConfig.DEBUG_OPEN, false));
        settings.setUseWideViewPort(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setSupportZoom(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setDefaultTextEncodingName("utf-8");
        settings.setUserAgentString(webView.getSettings().getUserAgentString());

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                return false;
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, JsPromptResult result) {
                return true;
            }
        });
        sysWebClient = new SysWebClient(host.activeSessionId());
        webView.setWebViewClient(sysWebClient);
        webView.setBackgroundColor(Color.BLACK);
    }

    private class SysWebClient extends WebViewClient {
        private final String sessionId;

        SysWebClient(String sessionId) {
            this.sessionId = sessionId;
        }

        @Override
        public void onReceivedSslError(WebView webView, SslErrorHandler sslErrorHandler, SslError sslError) {
            sslErrorHandler.proceed();
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return false;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return false;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            super.onPageStarted(view, url, favicon);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (!host.isSessionActive(sessionId) || view != sysWebView) return;
            super.onPageFinished(view, url);
            LOG.i("echo-onPageFinished url:" + url);
            if (!"about:blank".equals(url)) {
                VodController controller = host.controller();
                if (controller != null) {
                    controller.evaluateScript(host.sourceBean(), url, view, null);
                }
            }
            Handler handler = host.handler();
            if (handler != null) {
                handler.sendEmptyMessage(200);
            }
        }

        WebResourceResponse checkIsVideo(String url, HashMap<String, String> headers) {
            if (!host.isSessionActive(sessionId)) return null;
            if (url.endsWith("/favicon.ico")) {
                if (url.startsWith("http://127.0.0.1")) {
                    return new WebResourceResponse("image/x-icon", "UTF-8", null);
                }
                return null;
            }
            if (VideoParseRuler.isFilter(webUrl, url)) {
                LOG.i("shouldInterceptLoadRequest filter:" + url);
                return null;
            }
            Boolean cachedAd = loadedUrls.get(url);
            boolean ad;
            if (cachedAd == null) {
                ad = AdBlocker.isAd(url);
                loadedUrls.put(url, ad);
            } else {
                ad = cachedAd;
            }
            if (!ad) {
                if (yxdm(sessionId, url, headers)) return null;
                if (checkVideoFormat(url)) {
                    loadFoundVideoUrls.add(url);
                    loadFoundVideoUrlsHeader.put(url, headers);
                    LOG.i("loadFoundVideoUrl:" + url);
                    if (loadFoundCount.incrementAndGet() == 1) {
                        String picked = loadFoundVideoUrls.poll();
                        if (picked != null) {
                            Handler handler = host.handler();
                            if (handler != null) {
                                handler.removeMessages(100);
                            }
                            String cookie = CookieManager.getInstance().getCookie(picked);
                            if (!TextUtils.isEmpty(cookie)) {
                                headers.put("Cookie", " " + cookie);
                            }
                            host.onResolvedPlayUrl(sessionId, picked, headers);
                            SuperParse.stopJsonJx(parserRequestId);
                            stopLoadWebView(sessionId, shouldDestroyWebViewOnIdle(), false);
                        }
                    }
                }
            }
            return ad || loadFoundCount.get() > 0 ? AdBlocker.createEmptyResource() : null;
        }

        @Nullable
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
            return null;
        }

        @Nullable
        @Override
        @TargetApi(Build.VERSION_CODES.LOLLIPOP)
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            LOG.i("shouldInterceptRequest url:" + url);
            HashMap<String, String> webHeaders = new HashMap<>();
            Map<String, String> hds = request.getRequestHeaders();
            if (hds != null && hds.keySet().size() > 0) {
                for (String k : hds.keySet()) {
                    if (k.equalsIgnoreCase("user-agent")
                            || k.equalsIgnoreCase("referer")
                            || k.equalsIgnoreCase("origin")) {
                        webHeaders.put(k, " " + hds.get(k));
                    }
                }
            }
            return checkIsVideo(url, webHeaders);
        }

        @Override
        public void onLoadResource(WebView webView, String url) {
            super.onLoadResource(webView, url);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configWebViewX5(XWalkView webView) {
        Activity activity = host.activity();
        if (webView == null || activity == null || !host.isHostAlive()) return;
        ViewGroup.LayoutParams layoutParams = Hawk.get(HawkConfig.DEBUG_OPEN, false)
                ? new ViewGroup.LayoutParams(800, 400)
                : new ViewGroup.LayoutParams(1, 1);
        webView.setFocusable(false);
        webView.setFocusableInTouchMode(false);
        webView.clearFocus();
        webView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        activity.addContentView(webView, layoutParams);

        final XWalkSettings settings = webView.getSettings();
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setDatabaseEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);
        settings.setBlockNetworkImage(!Hawk.get(HawkConfig.DEBUG_OPEN, false));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            settings.setMediaPlaybackRequiresUserGesture(false);
        }
        settings.setUseWideViewPort(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setSupportZoom(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);

        webView.setBackgroundColor(Color.BLACK);
        webView.setUIClient(new XWalkUIClient(webView) {
            @Override
            public boolean onConsoleMessage(XWalkView view, String message, int lineNumber, String sourceId, ConsoleMessageType messageType) {
                return false;
            }

            @Override
            public boolean onJsAlert(XWalkView view, String url, String message, XWalkJavascriptResult result) {
                return true;
            }

            @Override
            public boolean onJsConfirm(XWalkView view, String url, String message, XWalkJavascriptResult result) {
                return true;
            }

            @Override
            public boolean onJsPrompt(XWalkView view, String url, String message, String defaultValue, XWalkJavascriptResult result) {
                return true;
            }
        });
        x5WebClient = new XWalkWebClient(webView, host.activeSessionId());
        webView.setResourceClient(x5WebClient);
    }

    private class XWalkWebClient extends XWalkResourceClient {
        private final String sessionId;

        XWalkWebClient(XWalkView view, String sessionId) {
            super(view);
            this.sessionId = sessionId;
        }

        @Override
        public void onLoadFinished(XWalkView view, String url) {
            if (!host.isSessionActive(sessionId) || view != xwalkWebView) return;
            super.onLoadFinished(view, url);
            LOG.i("echo-onLoadFinished url:" + url);
            if (!"about:blank".equals(url)) {
                VodController controller = host.controller();
                if (controller != null) {
                    controller.evaluateScript(host.sourceBean(), url, null, view);
                }
            }
        }

        @Override
        public XWalkWebResourceResponse shouldInterceptLoadRequest(XWalkView view, XWalkWebResourceRequest request) {
            if (!host.isSessionActive(sessionId) || view != xwalkWebView) return null;
            String url = request.getUrl().toString();
            LOG.i("shouldInterceptLoadRequest url:" + url);
            if (url.endsWith("/favicon.ico")) {
                if (url.startsWith("http://127.0.0.1")) {
                    return createXWalkWebResourceResponse("image/x-icon", "UTF-8", null);
                }
                return null;
            }
            if (VideoParseRuler.isFilter(webUrl, url)) {
                LOG.i("shouldInterceptLoadRequest filter:" + url);
                return null;
            }
            Boolean cachedAd = loadedUrls.get(url);
            boolean ad;
            if (cachedAd == null) {
                ad = AdBlocker.isAd(url);
                loadedUrls.put(url, ad);
            } else {
                ad = cachedAd;
            }
            if (!ad && checkVideoFormat(url)) {
                HashMap<String, String> webHeaders = new HashMap<>();
                Map<String, String> hds = request.getRequestHeaders();
                if (hds != null && hds.keySet().size() > 0) {
                    for (String k : hds.keySet()) {
                        if (k.equalsIgnoreCase("user-agent")
                                || k.equalsIgnoreCase("referer")
                                || k.equalsIgnoreCase("origin")) {
                            webHeaders.put(k, " " + hds.get(k));
                        }
                    }
                }
                loadFoundVideoUrls.add(url);
                loadFoundVideoUrlsHeader.put(url, webHeaders);
                LOG.i("loadFoundVideoUrl:" + url);
                if (loadFoundCount.incrementAndGet() == 1) {
                    String picked = loadFoundVideoUrls.poll();
                    if (picked != null) {
                        Handler handler = host.handler();
                        if (handler != null) {
                            handler.removeMessages(100);
                        }
                        String cookie = CookieManager.getInstance().getCookie(picked);
                        if (!TextUtils.isEmpty(cookie)) {
                            webHeaders.put("Cookie", " " + cookie);
                        }
                        host.onResolvedPlayUrl(sessionId, picked, webHeaders);
                        SuperParse.stopJsonJx(parserRequestId);
                        stopLoadWebView(sessionId, shouldDestroyWebViewOnIdle(), false);
                    }
                }
            }
            return ad || loadFoundCount.get() > 0
                    ? createXWalkWebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream("".getBytes()))
                    : null;
        }

        @Override
        public boolean shouldOverrideUrlLoading(XWalkView view, String s) {
            return false;
        }

        @Override
        public void onReceivedSslError(XWalkView view, ValueCallback<Boolean> callback, SslError error) {
            callback.onReceiveValue(true);
        }
    }
}
