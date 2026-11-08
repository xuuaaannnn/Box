package com.github.tvbox.osc.core.parser;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Transport port. Implementations must not retain mutable request state across sessions. */
public interface ParserTransport {
    TransportCall newCall(Endpoint endpoint, String sourceUrl);

    interface TransportCall {
        TransportResponse execute() throws IOException;
        void cancel();
    }

    interface TransportResponse extends Closeable {
        int statusCode();
        String readBodyUtf8() throws IOException;
        @Override void close() throws IOException;
    }

    final class Endpoint {
        private final String name;
        private final String url;
        private final Map<String, String> headers;

        public Endpoint(String name, String url, Map<String, String> headers) {
            if (name == null || name.length() == 0) throw new IllegalArgumentException("endpoint name empty");
            if (url == null || url.length() == 0) throw new IllegalArgumentException("endpoint url empty");
            this.name = name;
            this.url = url;
            this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(
                    headers == null ? Collections.<String, String>emptyMap() : headers));
        }

        public String name() { return name; }
        public String url() { return url; }
        public Map<String, String> headers() { return headers; }
    }

    final class Request {
        private final String requestId;
        private final String sourceUrl;
        private final long deadlineMs;
        private final ParserConfigSnapshot config;
        private final List<Endpoint> endpoints;

        public Request(String requestId, String sourceUrl, long deadlineMs,
                       ParserConfigSnapshot config, List<Endpoint> endpoints) {
            if (requestId == null || requestId.length() == 0) throw new IllegalArgumentException("requestId empty");
            if (sourceUrl == null) throw new IllegalArgumentException("sourceUrl == null");
            if (deadlineMs <= 0) throw new IllegalArgumentException("deadlineMs <= 0");
            if (config == null) throw new IllegalArgumentException("config == null");
            if (endpoints == null) throw new IllegalArgumentException("endpoints == null");
            this.requestId = requestId;
            this.sourceUrl = sourceUrl;
            this.deadlineMs = deadlineMs;
            this.config = config;
            this.endpoints = Collections.unmodifiableList(new ArrayList<>(endpoints));
        }

        public String requestId() { return requestId; }
        public String sourceUrl() { return sourceUrl; }
        public long deadlineMs() { return deadlineMs; }
        public ParserConfigSnapshot config() { return config; }
        public List<Endpoint> endpoints() { return endpoints; }
    }

    interface Decoder<T> {
        /** Return null when a response is not a usable parse result. */
        T decode(String sourceUrl, String responseBody, String endpointName) throws Exception;
    }

    interface Clock {
        long nanoTime();
    }

    interface ExecutorFactory {
        java.util.concurrent.ExecutorService create(int endpointCount);
    }
}
