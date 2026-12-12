package com.github.tvbox.osc.network;

import static okhttp3.ConnectionSpec.CLEARTEXT;
import static okhttp3.ConnectionSpec.COMPATIBLE_TLS;
import static okhttp3.ConnectionSpec.MODERN_TLS;
import static okhttp3.ConnectionSpec.RESTRICTED_TLS;

import android.app.Application;

import com.github.catvod.net.SSLCompat;
import com.github.tvbox.osc.core.config.SettingsStore;
import com.github.tvbox.osc.util.LowEndProfile;
import com.lzy.okgo.https.HttpsUtils;
import com.lzy.okgo.interceptor.HttpLoggingInterceptor;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import javax.net.ssl.SSLSocketFactory;

import okhttp3.Cache;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.ConnectionSpec;
import okhttp3.Dispatcher;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.dnsoverhttps.DnsOverHttps;
import okhttp3.internal.Util;

/**
 * Single configurable HTTP transport factory for Box.
 *
 * Owns shared connection pooling, workload-isolated dispatchers (general / search / playback / spider),
 * DNS-over-HTTPS lifecycle, TLS compatibility, and typed OkHttpClient profiles.
 */
public final class HttpClientFactory {
    public static final long DEFAULT_TIMEOUT_MS = 10_000L;
    public static final long M3U8_PROXY_CONNECT_TIMEOUT_MS = 3_000L;
    public static final long M3U8_PROXY_READ_TIMEOUT_MS = 6_000L;
    public static final long M3U8_PROXY_WRITE_TIMEOUT_MS = 4_000L;
    public static final long M3U8_PROXY_CALL_TIMEOUT_MS = 12_000L;

    private static final long SEARCH_CONNECT_TIMEOUT_MS = 4_000L;
    private static final long SEARCH_READ_TIMEOUT_MS = 6_000L;
    private static final long SEARCH_WRITE_TIMEOUT_MS = 4_000L;
    private static final long SEARCH_CALL_TIMEOUT_MS = 8_000L;

    private static final int MAX_REQUESTS = 24;
    private static final int MAX_REQUESTS_PER_HOST = 6;
    private static final int SEARCH_MAX_REQUESTS = 32;
    private static final int SEARCH_MAX_REQUESTS_PER_HOST = 6;
    private static final int SPIDER_MAX_REQUESTS = 6;
    private static final int SPIDER_MAX_REQUESTS_PER_HOST = 3;
    private static final int MAX_IDLE_CONNECTIONS = 8;

    public static final List<String> DOH_PROVIDER_NAMES = Collections.unmodifiableList(
            Arrays.asList("关闭", "腾讯", "阿里", "360", "Google", "AdGuard", "Quad9"));

    private final Application app;
    private final SettingsStore settings;

    private final Dispatcher sharedDispatcher = createDispatcher(MAX_REQUESTS, MAX_REQUESTS_PER_HOST);
    private final Dispatcher searchDispatcher = createDispatcher(SEARCH_MAX_REQUESTS, SEARCH_MAX_REQUESTS_PER_HOST);
    // Playback transport is isolated from search/API work so a search burst never starves media reads.
    private final Dispatcher playbackDispatcher = createDispatcher(MAX_REQUESTS, MAX_REQUESTS_PER_HOST);
    private final Dispatcher spiderDispatcher = createDispatcher(SPIDER_MAX_REQUESTS, SPIDER_MAX_REQUESTS_PER_HOST);
    private final ConnectionPool sharedConnectionPool =
            new ConnectionPool(MAX_IDLE_CONNECTIONS, 5, TimeUnit.MINUTES);

    private final Dns dynamicDns = hostname -> getDns().lookup(hostname);

    private volatile DnsOverHttps dnsOverHttps;
    private volatile Cache dohCache;
    private volatile OkHttpClient defaultClient;
    private volatile OkHttpClient noRedirectClient;
    private volatile OkHttpClient searchClient;
    private volatile OkHttpClient m3u8ProxyClient;
    private volatile OkHttpClient playbackClient;

    public HttpClientFactory(Application app, SettingsStore settings) {
        this.app = app;
        this.settings = settings;
        initDnsOverHttps();
    }

    public static List<ConnectionSpec> connectionSpecs() {
        return Util.immutableList(RESTRICTED_TLS, MODERN_TLS, COMPATIBLE_TLS, CLEARTEXT);
    }

    public static String dohUrlForIndex(int index) {
        switch (index) {
            case 1: return "https://doh.pub/dns-query";
            case 2: return "https://dns.alidns.com/dns-query";
            case 3: return "https://doh.360.cn/dns-query";
            case 4: return "https://dns.google/dns-query";
            case 5: return "https://dns.adguard.com/dns-query";
            case 6: return "https://dns.quad9.net/dns-query";
            default: return "";
        }
    }

    private void initDnsOverHttps() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .dispatcher(sharedDispatcher)
                .connectionPool(sharedConnectionPool)
                .addInterceptor(createLoggingInterceptor("OkDns"))
                .connectionSpecs(connectionSpecs());
        applySsl(builder);
        long dohCacheBytes = LowEndProfile.isLowEndDevice(app) ? 2 * 1024 * 1024L : 4 * 1024 * 1024L;
        dohCache = new Cache(new File(app.getCacheDir().getAbsolutePath(), "dohcache"), dohCacheBytes);
        builder.cache(dohCache);
        OkHttpClient dohClient = builder.build();
        String dohUrl = dohUrlForIndex(settings.network().dohIndex);
        dnsOverHttps = new DnsOverHttps.Builder()
                .client(dohClient)
                .url(dohUrl.isEmpty() ? null : HttpUrl.get(dohUrl))
                .build();
    }

    public DnsOverHttps dnsOverHttps() {
        return dnsOverHttps;
    }

    public Dns getDns() {
        int doh = settings.network().dohIndex;
        DnsOverHttps current = dnsOverHttps;
        return doh == 0 || current == null ? Dns.SYSTEM : current;
    }

    public void updateDohProvider(int index) {
        String url = dohUrlForIndex(index);
        if (dnsOverHttps != null) {
            dnsOverHttps.setUrl(url.isEmpty() ? null : HttpUrl.get(url));
        }
        clearDnsCache();
    }

    public void clearDnsCache() {
        Cache cache = dohCache;
        if (cache != null) {
            try {
                cache.evictAll();
            } catch (Throwable ignored) {
                // DNS cache eviction failure is non-fatal.
            }
        }
    }

    public OkHttpClient.Builder newSharedBuilder() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .dispatcher(sharedDispatcher)
                .connectionPool(sharedConnectionPool)
                .connectionSpecs(connectionSpecs())
                .dns(dynamicDns)
                .retryOnConnectionFailure(true);
        applySsl(builder);
        return builder;
    }

    public OkHttpClient.Builder newSpiderBuilder() {
        return newSharedBuilder().dispatcher(spiderDispatcher);
    }

    public OkHttpClient.Builder newPlaybackBuilder() {
        return newSharedBuilder().dispatcher(playbackDispatcher);
    }

    public OkHttpClient defaultClient() {
        OkHttpClient client = defaultClient;
        if (client == null) {
            OkHttpClient built = newSharedBuilder()
                    .addInterceptor(createLoggingInterceptor("OkHttp"))
                    .connectTimeout(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .readTimeout(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .writeTimeout(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .build();
            synchronized (this) {
                client = defaultClient;
                if (client == null) {
                    defaultClient = client = built;
                }
            }
        }
        return client;
    }

    public OkHttpClient noRedirectClient() {
        OkHttpClient client = noRedirectClient;
        if (client == null) {
            OkHttpClient built = defaultClient().newBuilder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build();
            synchronized (this) {
                client = noRedirectClient;
                if (client == null) {
                    noRedirectClient = client = built;
                }
            }
        }
        return client;
    }

    public OkHttpClient searchClient() {
        OkHttpClient client = searchClient;
        if (client == null) {
            OkHttpClient built = newSharedBuilder()
                    .dispatcher(searchDispatcher)
                    .connectTimeout(SEARCH_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .readTimeout(SEARCH_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .writeTimeout(SEARCH_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .callTimeout(SEARCH_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .build();
            synchronized (this) {
                client = searchClient;
                if (client == null) {
                    searchClient = client = built;
                }
            }
        }
        return client;
    }

    public OkHttpClient m3u8ProxyClient() {
        OkHttpClient client = m3u8ProxyClient;
        if (client == null) {
            OkHttpClient built = newPlaybackBuilder()
                    .callTimeout(M3U8_PROXY_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .connectTimeout(M3U8_PROXY_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .readTimeout(M3U8_PROXY_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .writeTimeout(M3U8_PROXY_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .build();
            synchronized (this) {
                client = m3u8ProxyClient;
                if (client == null) {
                    m3u8ProxyClient = client = built;
                }
            }
        }
        return client;
    }

    public OkHttpClient playbackClient() {
        OkHttpClient client = playbackClient;
        if (client == null) {
            OkHttpClient built = newPlaybackBuilder()
                    .addInterceptor(createLoggingInterceptor("OkPlayback"))
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build();
            synchronized (this) {
                client = playbackClient;
                if (client == null) {
                    playbackClient = client = built;
                }
            }
        }
        return client;
    }

    /** Synchronous GET returning body string, or empty string on error. Replaces legacy OkHttpUtil.string(). */
    public String getStringSync(String url, Map<String, String> headers) {
        if (url == null || url.isEmpty()) return "";
        Request.Builder rb = new Request.Builder().url(url);
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    rb.header(entry.getKey(), entry.getValue());
                }
            }
        }
        try (Response resp = defaultClient().newCall(rb.build()).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) return "";
            return resp.body().string();
        } catch (IOException | IllegalArgumentException ignored) {
            return "";
        }
    }

    /** Cancels all queued and running calls carrying {@code tag} on the given client without touching others. */
    public static void cancelTag(OkHttpClient client, Object tag) {
        if (client == null || tag == null) return;
        for (Call call : client.dispatcher().queuedCalls()) {
            if (tag.equals(call.request().tag())) {
                call.cancel();
            }
        }
        for (Call call : client.dispatcher().runningCalls()) {
            if (tag.equals(call.request().tag())) {
                call.cancel();
            }
        }
    }

    private HttpLoggingInterceptor createLoggingInterceptor(String tag) {
        HttpLoggingInterceptor interceptor = new HttpLoggingInterceptor(tag);
        if (settings.network().debugLogging) {
            interceptor.setPrintLevel(HttpLoggingInterceptor.Level.BODY);
            interceptor.setColorLevel(Level.INFO);
        } else {
            interceptor.setPrintLevel(HttpLoggingInterceptor.Level.NONE);
            interceptor.setColorLevel(Level.OFF);
        }
        return interceptor;
    }

    private static Dispatcher createDispatcher(int maxRequests, int maxRequestsPerHost) {
        Dispatcher dispatcher = new Dispatcher();
        dispatcher.setMaxRequests(maxRequests);
        dispatcher.setMaxRequestsPerHost(maxRequestsPerHost);
        return dispatcher;
    }

    private static synchronized void applySsl(OkHttpClient.Builder builder) {
        try {
            SSLSocketFactory sslSocketFactory = new SSLCompat();
            builder.sslSocketFactory(sslSocketFactory, SSLCompat.TM);
            builder.hostnameVerifier(HttpsUtils.UnSafeHostnameVerifier);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
