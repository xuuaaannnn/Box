package com.github.tvbox.osc.util;

import static okhttp3.ConnectionSpec.CLEARTEXT;
import static okhttp3.ConnectionSpec.COMPATIBLE_TLS;
import static okhttp3.ConnectionSpec.MODERN_TLS;
import static okhttp3.ConnectionSpec.RESTRICTED_TLS;
import com.github.catvod.net.SSLCompat;
import com.github.tvbox.osc.base.App;

import com.github.tvbox.osc.di.AppGraph;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.https.HttpsUtils;
import com.lzy.okgo.interceptor.HttpLoggingInterceptor;
import com.lzy.okgo.model.HttpHeaders;

import java.io.File;
import java.util.List;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import okhttp3.Cache;
import okhttp3.ConnectionPool;
import okhttp3.ConnectionSpec;
import okhttp3.Dispatcher;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.dnsoverhttps.DnsOverHttps;
import okhttp3.internal.Util;
import okhttp3.internal.Version;
import xyz.doikki.videoplayer.exo.ExoMediaSourceHelper;

public class OkGoHelper {
    public static final long DEFAULT_MILLISECONDS = 10000;      //默认的超时时间
    private static final int MAX_REQUESTS = 24;
    private static final int MAX_REQUESTS_PER_HOST = 6;
    private static final int SEARCH_MAX_REQUESTS = 32;
    private static final int SEARCH_MAX_REQUESTS_PER_HOST = 6;
    private static final int SPIDER_MAX_REQUESTS = 6;
    private static final int SPIDER_MAX_REQUESTS_PER_HOST = 3;
    private static final int MAX_IDLE_CONNECTIONS = 8;

    private static final Dispatcher sharedDispatcher = createDispatcher();
    private static final Dispatcher searchDispatcher = createSearchDispatcher();
    // Playback transport is isolated from aggregate-search/API work. Keep DNS/TLS/connection-pool
    // sharing, but never let a search backlog starve media reads.
    private static final Dispatcher playbackDispatcher = createDispatcher();
    private static final Dispatcher spiderDispatcher = createSpiderDispatcher();
    private static final ConnectionPool sharedConnectionPool = new ConnectionPool(MAX_IDLE_CONNECTIONS, 5, TimeUnit.MINUTES);

    //https://developer.mozilla.org/en-US/docs/Web/HTTP/Status/200
    public static HashMap<Integer, String > httpPhaseMap  = new HashMap<Integer, String>(){{
        put(200,"OK");
        put(301,"Moved Permanently");
        put(302,"Found");
        put(400,"Bad Request");
        put(401,"Unauthorized");
        put(403,"Forbidden");
        put(404,"Not Found");
        put(429,"Too Many Requests");
        put(500,"Internal Server Error");
        put(502,"Bad Gateway");
        put(503,"Service Unavailable");
        put(504,"Gateway Timeout");
    }};

    static void initExoOkHttpClient() {
        OkHttpClient.Builder builder = newPlaybackBuilder();
        HttpLoggingInterceptor loggingInterceptor = new HttpLoggingInterceptor("OkExoPlayer");

        if (AppGraph.get().settings().network().debugLogging) {
            loggingInterceptor.setPrintLevel(HttpLoggingInterceptor.Level.BODY);
            loggingInterceptor.setColorLevel(Level.INFO);
        } else {
            loggingInterceptor.setPrintLevel(HttpLoggingInterceptor.Level.NONE);
            loggingInterceptor.setColorLevel(Level.OFF);
        }
        builder.addInterceptor(loggingInterceptor);
        builder.followRedirects(true);
        builder.followSslRedirects(true);

        ExoMediaSourceHelper.getInstance(App.getInstance()).setOkClient(builder.build());
    }

    public static DnsOverHttps dnsOverHttps = null;
    private static volatile Cache dohCache = null;
    private static final Dns DYNAMIC_DNS = hostname -> getDns().lookup(hostname);

    public static ArrayList<String> dnsHttpsList = new ArrayList<>();

    public static List<ConnectionSpec> getConnectionSpec() {
        return Util.immutableList(RESTRICTED_TLS, MODERN_TLS, COMPATIBLE_TLS, CLEARTEXT);
    }


    public static String getDohUrl(int type) {
        switch (type) {
            case 1: {
                return "https://doh.pub/dns-query";
            }
            case 2: {
                return "https://dns.alidns.com/dns-query";
            }
            case 3: {
                return "https://doh.360.cn/dns-query";
            }
            case 4: {
                // return "https://1.1.1.1/dns-query";   // takagen99 - removed Cloudflare
                return "https://dns.google/dns-query";
            }
            case 5: {
                return "https://dns.adguard.com/dns-query";
            }
            case 6: {
                return "https://dns.quad9.net/dns-query";
            }
        }
        return "";
    }

    static void initDnsOverHttps() {
        dnsHttpsList.add("关闭");
        dnsHttpsList.add("腾讯");
        dnsHttpsList.add("阿里");
        dnsHttpsList.add("360");
        dnsHttpsList.add("Google");
        dnsHttpsList.add("AdGuard");
        dnsHttpsList.add("Quad9");
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .dispatcher(sharedDispatcher)
                .connectionPool(sharedConnectionPool);
        HttpLoggingInterceptor loggingInterceptor = new HttpLoggingInterceptor("OkExoPlayer");
        if (AppGraph.get().settings().network().debugLogging) {
            loggingInterceptor.setPrintLevel(HttpLoggingInterceptor.Level.BODY);
            loggingInterceptor.setColorLevel(Level.INFO);
        } else {
            loggingInterceptor.setPrintLevel(HttpLoggingInterceptor.Level.NONE);
            loggingInterceptor.setColorLevel(Level.OFF);
        }
        builder.addInterceptor(loggingInterceptor);
        try {
            setOkHttpSsl(builder);
        } catch (Throwable th) {
            th.printStackTrace();
        }
        builder.connectionSpecs(getConnectionSpec());
        long dohCacheBytes = LowEndProfile.isLowEndDevice(App.getInstance()) ? 2 * 1024 * 1024L : 4 * 1024 * 1024L;
        dohCache = new Cache(new File(App.getInstance().getCacheDir().getAbsolutePath(), "dohcache"), dohCacheBytes);
        builder.cache(dohCache);
        OkHttpClient dohClient = builder.build();
        String dohUrl = getDohUrl(AppGraph.get().settings().network().dohIndex);
        dnsOverHttps = new DnsOverHttps.Builder().client(dohClient).url(dohUrl.isEmpty() ? null : HttpUrl.get(dohUrl)).build();
    }

    static OkHttpClient defaultClient = null;
    static OkHttpClient noRedirectClient = null;
    private static volatile OkHttpClient m3u8ProxyClient = null;
    private static volatile OkHttpClient searchClient = null;
    /** m3u8 分片代理分段超时：避免 2s 全调用超时误杀高码率 1080p/4K 切片，同时保持快速断连。 */
    private static final long M3U8_PROXY_CONNECT_TIMEOUT_MS = 3000;
    private static final long M3U8_PROXY_READ_TIMEOUT_MS = 6000;
    private static final long M3U8_PROXY_WRITE_TIMEOUT_MS = 4000;
    private static final long M3U8_PROXY_CALL_TIMEOUT_MS = 12000;
    /** 聚合搜索专用紧凑超时：防止慢/死源拖垮并发槽位并配合可控单次重试提升稳定性。 */
    private static final long SEARCH_CONNECT_TIMEOUT_MS = 4000;
    private static final long SEARCH_READ_TIMEOUT_MS = 6000;
    private static final long SEARCH_WRITE_TIMEOUT_MS = 4000;
    private static final long SEARCH_CALL_TIMEOUT_MS = 8000;

    public static OkHttpClient getDefaultClient() {
        return defaultClient;
    }

    public static OkHttpClient getSearchClient() {
        OkHttpClient client = searchClient;
        if (client == null) {
            OkHttpClient built = newSharedBuilder()
                    .dispatcher(searchDispatcher)
                    .connectTimeout(SEARCH_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .readTimeout(SEARCH_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .writeTimeout(SEARCH_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .callTimeout(SEARCH_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .build();
            synchronized (OkGoHelper.class) {
                client = searchClient;
                if (client == null) {
                    searchClient = client = built;
                }
            }
        }
        return client;
    }

    /**
     * m3u8 分片代理（/m3u8-proxy）专用 client：独立播放连接池 + 分段 connect/read/call 超时，
     * 不随全局 defaultClient 漂移；懒加载双检锁，避免依赖 OkGoHelper.init() 的调用时序。
     */
    public static OkHttpClient getM3u8ProxyClient() {
        OkHttpClient client = m3u8ProxyClient;
        if (client == null) {
            // 构建放在锁外：锁内只做引用发布，避免持锁执行 SSL/Hawk 初始化；
            // 极端并发下可能重复构建，代价仅为多一个临时 client 实例，可接受
            OkHttpClient built = newPlaybackBuilder()
                    .callTimeout(M3U8_PROXY_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .connectTimeout(M3U8_PROXY_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .readTimeout(M3U8_PROXY_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .writeTimeout(M3U8_PROXY_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .build();
            synchronized (OkGoHelper.class) {
                client = m3u8ProxyClient;
                if (client == null) {
                    m3u8ProxyClient = client = built;
                }
            }
        }
        return client;
    }

    public static OkHttpClient getNoRedirectClient() {
        return noRedirectClient;
    }

    public static void init() {
        initDnsOverHttps();

        OkHttpClient.Builder builder = newSharedBuilder();
        HttpLoggingInterceptor loggingInterceptor = new HttpLoggingInterceptor("OkGo");

        if (AppGraph.get().settings().network().debugLogging) {
            loggingInterceptor.setPrintLevel(HttpLoggingInterceptor.Level.BODY);
            loggingInterceptor.setColorLevel(Level.INFO);
        } else {
            loggingInterceptor.setPrintLevel(HttpLoggingInterceptor.Level.NONE);
            loggingInterceptor.setColorLevel(Level.OFF);
        }

        //builder.retryOnConnectionFailure(false);
        builder.addInterceptor(loggingInterceptor)
                .readTimeout(DEFAULT_MILLISECONDS, TimeUnit.MILLISECONDS)
                .writeTimeout(DEFAULT_MILLISECONDS, TimeUnit.MILLISECONDS)
                .connectTimeout(DEFAULT_MILLISECONDS, TimeUnit.MILLISECONDS);

        HttpHeaders.setUserAgent(Version.userAgent());
        OkHttpClient okHttpClient = builder.build();
        OkGo.getInstance().setOkHttpClient(okHttpClient);

        defaultClient = okHttpClient;
        builder.followRedirects(false);
        builder.followSslRedirects(false);
        noRedirectClient = builder.build();

        ExoMediaSourceHelper.getInstance(App.getInstance()).setOkClient(newPlaybackBuilder().build());
    }

    public static OkHttpClient.Builder newSharedBuilder() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .dispatcher(sharedDispatcher)
                .connectionPool(sharedConnectionPool)
                .connectionSpecs(getConnectionSpec())
                .dns(DYNAMIC_DNS)
                .retryOnConnectionFailure(true);
        try {
            setOkHttpSsl(builder);
        } catch (Throwable th) {
            th.printStackTrace();
        }
        return builder;
    }

    public static OkHttpClient.Builder newSpiderBuilder() {
        return newSharedBuilder().dispatcher(spiderDispatcher);
    }

    public static OkHttpClient.Builder newPlaybackBuilder() {
        return newSharedBuilder().dispatcher(playbackDispatcher);
    }

    private static Dispatcher createDispatcher() {
        Dispatcher dispatcher = new Dispatcher();
        dispatcher.setMaxRequests(MAX_REQUESTS);
        dispatcher.setMaxRequestsPerHost(MAX_REQUESTS_PER_HOST);
        return dispatcher;
    }

    private static Dispatcher createSearchDispatcher() {
        Dispatcher dispatcher = new Dispatcher();
        dispatcher.setMaxRequests(SEARCH_MAX_REQUESTS);
        dispatcher.setMaxRequestsPerHost(SEARCH_MAX_REQUESTS_PER_HOST);
        return dispatcher;
    }

    private static Dispatcher createSpiderDispatcher() {
        Dispatcher dispatcher = createDispatcher();
        dispatcher.setMaxRequests(SPIDER_MAX_REQUESTS);
        dispatcher.setMaxRequestsPerHost(SPIDER_MAX_REQUESTS_PER_HOST);
        return dispatcher;
    }

    public static Dns getDns() {
        int doh = AppGraph.isInitialized() ? AppGraph.get().settings().network().dohIndex : 0;
        return doh == 0 || dnsOverHttps == null ? Dns.SYSTEM : dnsOverHttps;
    }

    public static void clearDnsCache() {
        Cache cache = dohCache;
        if (cache != null) {
            try {
                cache.evictAll();
            } catch (Throwable ignored) {
                // DNS cache eviction failure is non-fatal.
            }
        }
    }

    private static synchronized void setOkHttpSsl(OkHttpClient.Builder builder) {
        try {
            final SSLSocketFactory sslSocketFactory = new SSLCompat();
            builder.sslSocketFactory(sslSocketFactory, SSLCompat.TM);
            builder.hostnameVerifier(HttpsUtils.UnSafeHostnameVerifier);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static class Tls12SocketFactory extends SSLSocketFactory {

        private static final String[] TLS_SUPPORT_VERSION = {"TLSv1.1", "TLSv1.2"};

        final SSLSocketFactory delegate;

        private Tls12SocketFactory(SSLSocketFactory base) {
            this.delegate = base;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return patch(delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return patch(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return patch(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return patch(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
            return patch(delegate.createSocket(address, port, localAddress, localPort));
        }

        private Socket patch(Socket s) {
            //代理SSLSocketFactory在创建一个Socket连接的时候，会设置Socket的可用的TLS版本。
            if (s instanceof SSLSocket) {
                ((SSLSocket) s).setEnabledProtocols(TLS_SUPPORT_VERSION);
            }
            return s;
        }
    }
}