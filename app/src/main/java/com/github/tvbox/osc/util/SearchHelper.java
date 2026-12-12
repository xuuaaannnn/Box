package com.github.tvbox.osc.util;

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.di.AppGraph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Bridges searchable source toggles to {@link com.github.tvbox.osc.core.config.SourceConfig}
 * without depending on UI activities.
 */
public class SearchHelper {

    public static HashMap<String, String> getSourcesForSearch() {
        String api = AppGraph.get().effectiveApiUrl();
        if (api.isEmpty()) {
            return null;
        }
        Set<String> enabled = AppGraph.get().settings().source().enabledSearchSourcesFor(api);
        HashMap<String, String> map = new HashMap<>();
        if (enabled != null && !enabled.isEmpty()) {
            for (String key : enabled) {
                map.put(key, "1");
            }
            return map;
        }
        for (SourceBean bean : ApiConfig.get().getSourceBeanList()) {
            if (bean != null && bean.isSearchable()) {
                map.put(bean.getKey(), "1");
            }
        }
        return map;
    }

    public static void putCheckedSources(HashMap<String, String> checkedSources) {
        String api = AppGraph.get().effectiveApiUrl();
        if (api.isEmpty()) return;
        Set<String> keys = checkedSources == null
                ? new LinkedHashSet<>()
                : new LinkedHashSet<>(checkedSources.keySet());
        AppGraph.get().settings().updateSource(s -> s.toBuilder().enabledSearchSources(api, keys).build());
    }

    public static void putCheckedSource(String siteKey, boolean checked) {
        String api = AppGraph.get().effectiveApiUrl();
        if (api.isEmpty()) return;
        AppGraph.get().settings().updateSource(s -> s.toBuilder().toggleSearchSource(api, siteKey, checked).build());
    }

    public static List<String> splitWords(String text) {
        List<String> result = new ArrayList<>();
        result.add(text);
        String[] parts = text.split("\\W+");
        if (parts.length > 1) {
            result.addAll(Arrays.asList(parts));
        }
        return result;
    }
}
