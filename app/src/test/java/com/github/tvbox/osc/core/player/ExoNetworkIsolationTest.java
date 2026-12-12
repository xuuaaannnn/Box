package com.github.tvbox.osc.core.player;

import org.junit.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import okhttp3.OkHttpClient;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ExoNetworkIsolationTest {
    @Test public void customThenEmptyThenProxyCannotLeakNetworkStateOrMutateCallerMap() {
        Map<String, String> caller = new HashMap<>();
        caller.put("User-Agent", " ua-A ");
        caller.put("Referer", " https://referer-A/ ");
        caller.put("Cookie", " secret=A ");
        ExoNetworkSnapshot a = new ExoNetworkSnapshot("app-ua", caller);
        assertEquals("ua-A", a.userAgent());
        assertEquals("https://referer-A/", a.defaultRequestProperties().get("Referer"));
        assertEquals("secret=A", a.defaultRequestProperties().get("Cookie"));
        assertFalse(a.defaultRequestProperties().containsKey("User-Agent"));
        assertEquals(" ua-A ", caller.get("User-Agent"));
        assertEquals(3, caller.size());
        caller.put("Referer", "https://mutated-after-snapshot/");
        assertEquals("https://referer-A/", a.defaultRequestProperties().get("Referer"));
        try {
            a.defaultRequestProperties().put("Cookie", "mutated");
            fail("per-play request properties must be immutable");
        } catch (UnsupportedOperationException expected) {
            assertEquals("secret=A", a.defaultRequestProperties().get("Cookie"));
        }

        ExoNetworkSnapshot b = new ExoNetworkSnapshot("app-ua", Collections.<String, String>emptyMap());
        assertEquals("app-ua", b.userAgent());
        assertTrue(b.defaultRequestProperties().isEmpty());
        assertFalse(b.hasProxy());
        assertNotSame(a.defaultRequestProperties(), b.defaultRequestProperties());

        ExoNetworkSnapshot c = b.withSocksProxy("127.0.0.1", 1080);
        assertTrue(c.hasProxy());
        assertEquals("app-ua", c.userAgent());
        assertFalse(b.hasProxy());
        assertTrue(c.defaultRequestProperties().isEmpty());

        OkHttpClient shared = new OkHttpClient();
        OkHttpClient proxyClient = shared.newBuilder()
                .proxy(new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", 1080)))
                .build();
        assertNotSame(shared, proxyClient);
        assertSame(shared.connectionPool(), proxyClient.connectionPool());
        assertSame(shared.dispatcher(), proxyClient.dispatcher());
        assertNull(shared.proxy());
        assertEquals(new InetSocketAddress("127.0.0.1", 1080), proxyClient.proxy().address());
    }

    @Test public void snapshotIsDetachedFromLaterCallerMutationAndStructurallyImmutable() {
        Map<String, String> caller = new HashMap<>();
        caller.put("user-agent", " ua-A ");
        caller.put("Referer", " https://private-A/ ");
        caller.put("Cookie", " secret=A ");
        ExoNetworkSnapshot snapshot = new ExoNetworkSnapshot("app-ua", caller);
        caller.put("user-agent", "ua-poisoned");
        caller.put("Referer", "https://attacker/");
        caller.put("Cookie", "secret=poisoned");
        caller.put("X-Late", "late");
        assertEquals("ua-A", snapshot.userAgent());
        assertEquals("https://private-A/", snapshot.defaultRequestProperties().get("Referer"));
        assertEquals("secret=A", snapshot.defaultRequestProperties().get("Cookie"));
        assertFalse(snapshot.defaultRequestProperties().containsKey("X-Late"));
        try {
            snapshot.defaultRequestProperties().put("Referer", "https://attacker/");
            throw new AssertionError("request properties must be immutable");
        } catch (UnsupportedOperationException expected) {
            // Required public-boundary encapsulation.
        }
    }

    @Test public void socksProxyRejectsPortPoisonAndDoesNotMutateOriginalSnapshot() {
        ExoNetworkSnapshot original = new ExoNetworkSnapshot("app-ua", Collections.<String, String>emptyMap());
        for (int invalid : new int[]{Integer.MIN_VALUE, -1, 0, 65536, Integer.MAX_VALUE}) {
            try {
                original.withSocksProxy("127.0.0.1", invalid);
                throw new AssertionError("invalid proxy port accepted: " + invalid);
            } catch (IllegalArgumentException expected) {
                // Required exact scalar rejection.
            }
        }
        for (String invalidHost : new String[]{null, "", "   "}) {
            try {
                original.withSocksProxy(invalidHost, 1080);
                throw new AssertionError("invalid proxy host accepted");
            } catch (IllegalArgumentException expected) {
                // Required exact string rejection.
            }
        }
        assertEquals(1, original.withSocksProxy(" 127.0.0.1 ", 1).proxyPort());
        assertEquals(65534, original.withSocksProxy("127.0.0.1", 65534).proxyPort());
        assertEquals(65535, original.withSocksProxy("127.0.0.1", 65535).proxyPort());
        assertFalse(original.hasProxy());
        assertEquals(-1, original.proxyPort());
    }

    @Test public void proxySnapshotRetainsOwnHeadersAndIsDetachedFromLaterCallerMutation() {
        Map<String, String> caller = new HashMap<>();
        caller.put("User-Agent", "ua-A");
        caller.put("Referer", "https://referer-A/private");
        caller.put("Cookie", "secret=A");
        ExoNetworkSnapshot original = new ExoNetworkSnapshot("app-ua", caller);
        ExoNetworkSnapshot proxy = original.withSocksProxy("127.0.0.1", 1080);

        caller.put("User-Agent", "ua-mutated");
        caller.put("Referer", "https://referer-mutated/");
        caller.clear();
        assertEquals("ua-A", proxy.userAgent());
        assertEquals("https://referer-A/private", proxy.defaultRequestProperties().get("Referer"));
        assertEquals("secret=A", proxy.defaultRequestProperties().get("Cookie"));
        assertTrue(proxy.hasProxy());
        assertFalse(original.hasProxy());
        try {
            proxy.defaultRequestProperties().put("Cookie", "hostile");
            throw new AssertionError("request properties must be immutable");
        } catch (UnsupportedOperationException expected) {
            assertEquals("secret=A", proxy.defaultRequestProperties().get("Cookie"));
        }
    }

    @Test public void media3AdapterHasNoMutableSharedFactoryOrReflection() throws Exception {
        java.io.File file = new java.io.File("src/main/java/com/github/tvbox/osc/player/media3/Media3SourceBuilder.java");
        if (!file.isFile()) file = new java.io.File("app", file.getPath());
        String source = new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(source.contains("mHttpDataSourceFactory"));
        assertFalse(source.contains("java.lang.reflect"));
        assertFalse(source.contains("setSocksProxy"));
        assertFalse(source.contains("clearSocksProxy"));
        assertTrue(source.contains("new ExoNetworkSnapshot(defaultUserAgent, headers)"));
        assertTrue(source.contains("new DefaultDataSource.Factory(appContext, httpFactory)"));
    }
}
