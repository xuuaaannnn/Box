package com.github.tvbox.osc.core.source;

import java.util.Locale;
import java.util.Map;

/**
 * Deterministic router for local /proxy?do=... spider callbacks.
 * Resolves explicit siteKey/sourceKey/key/site parameters before falling back to
 * the active or home source, eliminating cross-source races under concurrent execution.
 */
public final class SourceProxyRouter {
    public enum RuntimeKind {
        JAR,
        JS,
        PYTHON
    }

    public interface ApiLookup {
        String apiForSourceKey(String sourceKey);
    }

    public static final class RouteDecision {
        public final RuntimeKind runtime;
        public final String sourceKey;

        public RouteDecision(RuntimeKind runtime, String sourceKey) {
            this.runtime = runtime;
            this.sourceKey = sourceKey == null ? "" : sourceKey;
        }
    }

    private SourceProxyRouter() {}

    public static String extractExplicitSourceKey(Map<String, String> params) {
        if (params == null || params.isEmpty()) return null;
        String[] candidates = new String[]{"siteKey", "sourceKey", "key", "site"};
        for (String name : candidates) {
            String value = params.get(name);
            if (value != null && value.trim().length() > 0) {
                return value.trim();
            }
        }
        return null;
    }

    public static RuntimeKind runtimeForApi(String api) {
        if (api == null || api.length() == 0) return RuntimeKind.JAR;
        String lower = api.toLowerCase(Locale.US);
        if (lower.endsWith(".js") || lower.contains(".js?")) return RuntimeKind.JS;
        if (lower.contains(".py")) return RuntimeKind.PYTHON;
        return RuntimeKind.JAR;
    }

    public static RouteDecision route(Map<String, String> params, ApiLookup apiLookup,
                                      String activeSourceKey, String homeSourceKey) {
        String explicitKey = extractExplicitSourceKey(params);
        String resolvedKey = firstNonEmpty(explicitKey, activeSourceKey, homeSourceKey);
        String action = params == null ? null : params.get("do");
        if (action != null) {
            String lowerDo = action.trim().toLowerCase(Locale.US);
            if ("js".equals(lowerDo)) {
                return new RouteDecision(RuntimeKind.JS, resolvedKey);
            }
            if ("py".equals(lowerDo) || "python".equals(lowerDo)) {
                return new RouteDecision(RuntimeKind.PYTHON, resolvedKey);
            }
        }
        String api = (apiLookup != null && resolvedKey != null && resolvedKey.length() > 0)
                ? apiLookup.apiForSourceKey(resolvedKey) : null;
        if ((api == null || api.length() == 0) && apiLookup != null && homeSourceKey != null
                && !homeSourceKey.equals(resolvedKey)) {
            api = apiLookup.apiForSourceKey(homeSourceKey);
            if (api != null && api.length() > 0) {
                resolvedKey = homeSourceKey;
            }
        }
        return new RouteDecision(runtimeForApi(api), resolvedKey);
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && v.trim().length() > 0) return v.trim();
        }
        return "";
    }
}
