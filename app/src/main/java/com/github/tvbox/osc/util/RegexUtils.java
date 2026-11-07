package com.github.tvbox.osc.util;

import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public class RegexUtils {

    private static final ConcurrentHashMap<String, Pattern> PATTERN_CACHE = new ConcurrentHashMap<>();

    public static Pattern getPattern(String regex) {
        return getPattern(regex, 0);
    }

    public static Pattern getPattern(String regex, int flag) {
        // flags 必须参与缓存键；并发 putIfAbsent 保证配置热加载/代理 worker 不破坏 HashMap。
        String key = flag + ":" + regex;
        Pattern pattern = PATTERN_CACHE.get(key);
        if (pattern != null) return pattern;
        Pattern compiled = Pattern.compile(regex, flag);
        Pattern previous = PATTERN_CACHE.putIfAbsent(key, compiled);
        return previous == null ? compiled : previous;
    }
}
