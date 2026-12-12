package com.github.tvbox.osc.core.proxy;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RemoteServerProxyContractTest {
    @Test public void adapterOwnsCallsResponsesStreamsAndPreservesTimeoutBudget() throws Exception {
        String server = read("src/main/java/com/github/tvbox/osc/server/RemoteServer.java");
        String http = read("src/main/java/com/github/tvbox/osc/network/HttpClientFactory.java");
        String engine = read("src/main/java/com/github/tvbox/osc/server/M3u8ProxyEngine.java");
        assertTrue(server.contains("M3U8_PROXY_MAX_ATTEMPTS = 2"));
        assertTrue(server.contains("M3U8_PROXY_STREAM_BUDGET_MS = 15000"));
        assertTrue(http.contains("M3U8_PROXY_CALL_TIMEOUT_MS = 12_000L"));
        assertTrue(http.contains(".callTimeout(M3U8_PROXY_CALL_TIMEOUT_MS"));
        assertTrue(server.contains("PathConfinement.resolveSafe"));
        assertTrue(server.contains("new SimpleStatus(429"));
        assertTrue(server.contains("new SimpleStatus(503"));
        assertTrue(server.contains("new SimpleStatus(504"));
        assertTrue(server.contains("proxyEngine.open("));
        assertTrue(server.contains("new OkHttpTransport()"));
        assertTrue(server.contains("upstreamStream.close();"));
        assertTrue(engine.contains("exchange.close();"));
        assertTrue(engine.contains("lease.close();"));
        assertTrue(engine.contains("call.cancel();"));
        assertFalse(engine.contains("dispatcher().cancelAll()"));
        assertFalse(server.contains("if (isClientAbort(e)) return -1"));
        assertFalse(server.contains("th.getMessage() == null ? \"proxy error\" : th.getMessage()"));
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        assertTrue(file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
