package com.github.tvbox.osc.core.source;

import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public class SourceProxyRouterTest {

    @Test
    public void routesExplicitActionAndSiteKeyWithoutHomeSourceLeak() {
        Map<String, String> apis = new HashMap<>();
        apis.put("js_site", "https://example.com/drpy.js?v=1");
        apis.put("py_site", "https://example.com/spider.py");
        apis.put("jar_site", "csp_AppYsV2");
        SourceProxyRouter.ApiLookup lookup = apis::get;

        // Explicit do=js prefers siteKey
        Map<String, String> jsParams = new HashMap<>();
        jsParams.put("do", "js");
        jsParams.put("siteKey", "js_site");
        SourceProxyRouter.RouteDecision d1 = SourceProxyRouter.route(jsParams, lookup, "jar_site", "py_site");
        assertEquals(SourceProxyRouter.RuntimeKind.JS, d1.runtime);
        assertEquals("js_site", d1.sourceKey);

        // Explicit sourceKey resolves Python even when homeSource is JAR
        Map<String, String> pyParams = new HashMap<>();
        pyParams.put("do", "custom");
        pyParams.put("sourceKey", "py_site");
        SourceProxyRouter.RouteDecision d2 = SourceProxyRouter.route(pyParams, lookup, "jar_site", "jar_site");
        assertEquals(SourceProxyRouter.RuntimeKind.PYTHON, d2.runtime);
        assertEquals("py_site", d2.sourceKey);

        // Active source wins over home source when params omit siteKey
        SourceProxyRouter.RouteDecision d3 = SourceProxyRouter.route(
                Collections.singletonMap("do", "pic"), lookup, "py_site", "jar_site");
        assertEquals(SourceProxyRouter.RuntimeKind.PYTHON, d3.runtime);
        assertEquals("py_site", d3.sourceKey);

        // Null home source & empty params default safely to JAR without NPE
        SourceProxyRouter.RouteDecision d4 = SourceProxyRouter.route(null, lookup, null, null);
        assertEquals(SourceProxyRouter.RuntimeKind.JAR, d4.runtime);
        assertEquals("", d4.sourceKey);
    }
}
