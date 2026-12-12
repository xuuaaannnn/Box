package com.github.tvbox.osc.core.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable VOD source subscription & searchable route preference configuration.
 */
public final class SourceConfig {
    public static final int MAX_API_HISTORY = 20;

    public final String apiUrl;
    public final List<String> apiHistory;
    public final String homeSourceKey;
    public final String defaultParseName;
    public final Map<String, Set<String>> enabledSearchSourcesByApi;

    public SourceConfig(String apiUrl,
                        List<String> apiHistory,
                        String homeSourceKey,
                        String defaultParseName,
                        Map<String, Set<String>> enabledSearchSourcesByApi) {
        this.apiUrl = apiUrl == null ? "" : apiUrl.trim();
        this.apiHistory = apiHistory == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(apiHistory));
        this.homeSourceKey = homeSourceKey == null ? "" : homeSourceKey;
        this.defaultParseName = defaultParseName == null ? "" : defaultParseName;
        Map<String, Set<String>> copy = new LinkedHashMap<>();
        if (enabledSearchSourcesByApi != null) {
            for (Map.Entry<String, Set<String>> e : enabledSearchSourcesByApi.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    copy.put(e.getKey(), Collections.unmodifiableSet(new LinkedHashSet<>(e.getValue())));
                }
            }
        }
        this.enabledSearchSourcesByApi = Collections.unmodifiableMap(copy);
    }

    public static SourceConfig defaults() {
        return new SourceConfig("", Collections.emptyList(), "", "", Collections.emptyMap());
    }

    public String effectiveApiUrl(String fallbackUrl) {
        if (!apiUrl.isEmpty()) return apiUrl;
        return fallbackUrl == null ? "" : fallbackUrl.trim();
    }

    public Set<String> enabledSearchSourcesFor(String effectiveApi) {
        if (effectiveApi == null || effectiveApi.isEmpty()) return null;
        return enabledSearchSourcesByApi.get(effectiveApi);
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public static final class Builder {
        private String apiUrl;
        private List<String> apiHistory;
        private String homeSourceKey;
        private String defaultParseName;
        private final Map<String, Set<String>> enabledSearchSourcesByApi = new LinkedHashMap<>();

        private Builder(SourceConfig base) {
            this.apiUrl = base.apiUrl;
            this.apiHistory = new ArrayList<>(base.apiHistory);
            this.homeSourceKey = base.homeSourceKey;
            this.defaultParseName = base.defaultParseName;
            for (Map.Entry<String, Set<String>> e : base.enabledSearchSourcesByApi.entrySet()) {
                this.enabledSearchSourcesByApi.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
            }
        }

        public Builder apiUrl(String apiUrl) {
            this.apiUrl = apiUrl == null ? "" : apiUrl.trim();
            return this;
        }

        public Builder recordApiHistory(String url) {
            String trimmed = url == null ? "" : url.trim();
            if (!trimmed.isEmpty()) {
                apiHistory.remove(trimmed);
                apiHistory.add(0, trimmed);
                while (apiHistory.size() > MAX_API_HISTORY) {
                    apiHistory.remove(apiHistory.size() - 1);
                }
            }
            return this;
        }

        public Builder apiHistory(List<String> history) {
            this.apiHistory = history == null ? new ArrayList<>() : new ArrayList<>(history);
            while (this.apiHistory.size() > MAX_API_HISTORY) {
                this.apiHistory.remove(this.apiHistory.size() - 1);
            }
            return this;
        }

        public Builder homeSourceKey(String homeSourceKey) {
            this.homeSourceKey = homeSourceKey;
            return this;
        }

        public Builder defaultParseName(String defaultParseName) {
            this.defaultParseName = defaultParseName;
            return this;
        }

        public Builder enabledSearchSources(String api, Set<String> sourceKeys) {
            if (api != null && !api.isEmpty()) {
                if (sourceKeys == null) {
                    enabledSearchSourcesByApi.remove(api);
                } else {
                    enabledSearchSourcesByApi.put(api, new LinkedHashSet<>(sourceKeys));
                }
            }
            return this;
        }

        public Builder toggleSearchSource(String api, String siteKey, boolean enabled) {
            if (api == null || api.isEmpty() || siteKey == null || siteKey.isEmpty()) return this;
            Set<String> set = enabledSearchSourcesByApi.get(api);
            if (set == null) {
                set = new LinkedHashSet<>();
                enabledSearchSourcesByApi.put(api, set);
            }
            if (enabled) set.add(siteKey);
            else set.remove(siteKey);
            return this;
        }

        public SourceConfig build() {
            return new SourceConfig(
                    apiUrl, apiHistory, homeSourceKey, defaultParseName, enabledSearchSourcesByApi
            );
        }
    }
}
