package com.github.tvbox.osc.player.core;

import android.content.Context;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Registry mapping engine type codes to pluggable {@link MediaPlayerAdapter} providers.
 */
public final class MediaPlayerFactory {
    public interface Provider {
        MediaPlayerAdapter create(Context context);
    }

    private final Map<Integer, Provider> registry;
    private final int defaultEngineType;

    public MediaPlayerFactory(int defaultEngineType, Map<Integer, Provider> providers) {
        this.defaultEngineType = defaultEngineType;
        this.registry = Collections.unmodifiableMap(new LinkedHashMap<>(providers));
    }

    public MediaPlayerAdapter create(Context context, int engineType) {
        Provider provider = registry.get(engineType);
        if (provider == null) {
            provider = registry.get(defaultEngineType);
        }
        if (provider == null) {
            throw new IllegalStateException("No MediaPlayerAdapter registered for engineType=" + engineType);
        }
        return provider.create(context);
    }

    public boolean supports(int engineType) {
        return registry.containsKey(engineType);
    }
}
