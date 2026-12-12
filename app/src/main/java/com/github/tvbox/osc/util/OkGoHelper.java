package com.github.tvbox.osc.util;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.di.AppGraph;
import com.github.tvbox.osc.network.HttpClientFactory;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.model.HttpHeaders;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import okhttp3.ConnectionSpec;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.dnsoverhttps.DnsOverHttps;
import okhttp3.internal.Version;
import xyz.doikki.videoplayer.exo.ExoMediaSourceHelper;

/**
 * Thin static compatibility facade over {@link HttpClientFactory} for legacy callers and
 * dynamically loaded CatVod JAR spiders.
 */
public class OkGoHelper {
    public static final long DEFAULT_MILLISECONDS = HttpClientFactory.DEFAULT_TIMEOUT_MS;

    public static HashMap<Integer, String> httpPhaseMap = new HashMap<Integer, String>() {{
        put(200, "OK");
        put(301, "Moved Permanently");
        put(302, "Found");
        put(400, "Bad Request");
        put(401, "Unauthorized");
        put(403, "Forbidden");
        put(404, "Not Found");
        put(429, "Too Many Requests");
        put(500, "Internal Server Error");
        put(502, "Bad Gateway");
        put(503, "Service Unavailable");
        put(504, "Gateway Timeout");
    }};

    public static DnsOverHttps dnsOverHttps = null;
    public static ArrayList<String> dnsHttpsList = new ArrayList<>(HttpClientFactory.DOH_PROVIDER_NAMES);

    public static List<ConnectionSpec> getConnectionSpec() {
        return HttpClientFactory.connectionSpecs();
    }

    public static String getDohUrl(int type) {
        return HttpClientFactory.dohUrlForIndex(type);
    }

    public static OkHttpClient getDefaultClient() {
        return AppGraph.get().http().defaultClient();
    }

    public static OkHttpClient getSearchClient() {
        return AppGraph.get().http().searchClient();
    }

    public static OkHttpClient getM3u8ProxyClient() {
        return AppGraph.get().http().m3u8ProxyClient();
    }

    public static OkHttpClient getNoRedirectClient() {
        return AppGraph.get().http().noRedirectClient();
    }

    public static void init() {
        HttpClientFactory http = AppGraph.get().http();
        dnsOverHttps = http.dnsOverHttps();
        HttpHeaders.setUserAgent(Version.userAgent());
        OkGo.getInstance().setOkHttpClient(http.defaultClient());
        ExoMediaSourceHelper.getInstance(App.getInstance()).setOkClient(http.playbackClient());
    }

    public static OkHttpClient.Builder newSharedBuilder() {
        return AppGraph.get().http().newSharedBuilder();
    }

    public static OkHttpClient.Builder newSpiderBuilder() {
        return AppGraph.get().http().newSpiderBuilder();
    }

    public static OkHttpClient.Builder newPlaybackBuilder() {
        return AppGraph.get().http().newPlaybackBuilder();
    }

    public static Dns getDns() {
        return AppGraph.isInitialized() ? AppGraph.get().http().getDns() : Dns.SYSTEM;
    }

    public static void clearDnsCache() {
        if (AppGraph.isInitialized()) {
            AppGraph.get().http().clearDnsCache();
        }
    }
}
