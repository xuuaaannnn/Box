package com.github.tvbox.osc.util;

import com.github.catvod.crawler.JarLoader;
import com.github.catvod.crawler.JsLoader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.python.IPyLoader;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.core.source.SourceProxyRouter;

import java.util.Map;

/**
 * Explicit runtime registry and local-proxy dispatcher decoupling Spider runtime routing
 * from {@link ApiConfig}.
 */
public final class SourceRuntimeRegistry {
    private static volatile String activeSourceKey = "";

    private SourceRuntimeRegistry() {}

    public static void markActiveSource(String sourceKey) {
        if (sourceKey != null && sourceKey.length() > 0) {
            activeSourceKey = sourceKey;
        }
    }

    public static String activeSourceKey() {
        return activeSourceKey;
    }

    public static Spider resolveSpider(SourceBean sourceBean, JsLoader jsLoader,
                                       IPyLoader pythonLoader, JarLoader jarLoader) {
        if (sourceBean == null) return null;
        markActiveSource(sourceBean.getKey());
        SourceProxyRouter.RuntimeKind kind = SourceProxyRouter.runtimeForApi(sourceBean.getApi());
        if (kind == SourceProxyRouter.RuntimeKind.JS) {
            return jsLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt(), sourceBean.getJar());
        }
        if (kind == SourceProxyRouter.RuntimeKind.PYTHON) {
            return pythonLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt());
        }
        return jarLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt(), sourceBean.getJar());
    }

    public static Object[] dispatchLocalProxy(Map<String, String> params, ApiConfig config,
                                              JsLoader jsLoader, IPyLoader pythonLoader, JarLoader jarLoader) {
        SourceBean home = config == null ? null : config.getHomeSourceBean();
        String homeKey = home == null ? "" : home.getKey();
        SourceProxyRouter.RouteDecision decision = SourceProxyRouter.route(
                params,
                key -> {
                    SourceBean bean = config == null ? null : config.getSource(key);
                    return bean == null ? null : bean.getApi();
                },
                activeSourceKey,
                homeKey
        );
        if (decision.runtime == SourceProxyRouter.RuntimeKind.JS) {
            return jsLoader.proxyInvoke(params, decision.sourceKey);
        }
        if (decision.runtime == SourceProxyRouter.RuntimeKind.PYTHON) {
            return pythonLoader.proxyInvoke(params);
        }
        SourceBean target = (config != null && decision.sourceKey.length() > 0)
                ? config.getSource(decision.sourceKey) : null;
        String jarKey = null;
        if (target != null && target.getJar() != null && target.getJar().length() > 0) {
            String[] parts = target.getJar().split(";md5;");
            jarKey = MD5.string2MD5(parts[0]);
        }
        return jarLoader.proxyInvoke(params, jarKey);
    }
}
