package com.github.tvbox.osc.util;

import com.github.catvod.crawler.SpiderDebug;
import com.github.tvbox.osc.util.parser.SuperParse;

import java.util.Map;

public class Proxy {
    public static Object[] proxy(Map<String, String> params) {
        try {
            String what = params.get("go");
            if ("SuperParse".equals(what)) {
                return SuperParse.loadHtml(params.get("flag"), params.get("url"), params.get("request"));
            }
        } catch (Throwable error) {
            // Local proxy failures return null to the existing fallback path, with a diagnostic cause.
            SpiderDebug.log(error);
        }
        return null;
    }
}
