package com.github.tvbox.osc.core.config;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.Map;

/**
 * Deep, thread-safe, typed configuration store backed by a pluggable {@link KeyValueStore}.
 *
 * Replaces scattered Hawk string keys and divergent defaults across the codebase with
 * 5 cohesive, immutable config value objects and single-call JSON backup/restore.
 */
public final class SettingsStore {
    public interface Updater<T> {
        T apply(T current);
    }

    private static final String KEY_NETWORK = "cfg.network";
    private static final String KEY_SOURCE = "cfg.source";
    private static final String KEY_PLAYBACK = "cfg.playback";
    private static final String KEY_SUBTITLE = "cfg.subtitle";
    private static final String KEY_PREFERENCE = "cfg.preference";
    private static final String KEY_HOT_DAY = "cache.home_hot_day";
    private static final String KEY_HOT_JSON = "cache.home_hot_json";

    private final KeyValueStore backend;
    private final Gson gson;

    private volatile NetworkConfig networkConfig;
    private volatile SourceConfig sourceConfig;
    private volatile PlaybackConfig playbackConfig;
    private volatile SubtitleConfig subtitleConfig;
    private volatile PreferenceConfig preferenceConfig;

    public SettingsStore(KeyValueStore backend) {
        this(backend, new Gson());
    }

    public SettingsStore(KeyValueStore backend, Gson gson) {
        if (backend == null) throw new IllegalArgumentException("backend == null");
        this.backend = backend;
        this.gson = gson == null ? new Gson() : gson;
        reloadFromBackend();
    }

    public NetworkConfig network() { return networkConfig; }
    public SourceConfig source() { return sourceConfig; }
    public PlaybackConfig playback() { return playbackConfig; }
    public SubtitleConfig subtitle() { return subtitleConfig; }
    public PreferenceConfig preference() { return preferenceConfig; }

    public synchronized NetworkConfig updateNetwork(Updater<NetworkConfig> updater) {
        NetworkConfig next = updater.apply(networkConfig);
        if (next == null) next = NetworkConfig.defaults();
        networkConfig = next;
        backend.putString(KEY_NETWORK, gson.toJson(next));
        return next;
    }

    public synchronized SourceConfig updateSource(Updater<SourceConfig> updater) {
        SourceConfig next = updater.apply(sourceConfig);
        if (next == null) next = SourceConfig.defaults();
        sourceConfig = next;
        backend.putString(KEY_SOURCE, gson.toJson(next));
        return next;
    }

    public synchronized PlaybackConfig updatePlayback(Updater<PlaybackConfig> updater) {
        PlaybackConfig next = updater.apply(playbackConfig);
        if (next == null) next = PlaybackConfig.defaults();
        playbackConfig = next;
        backend.putString(KEY_PLAYBACK, gson.toJson(next));
        return next;
    }

    public synchronized SubtitleConfig updateSubtitle(Updater<SubtitleConfig> updater) {
        SubtitleConfig next = updater.apply(subtitleConfig);
        if (next == null) next = SubtitleConfig.defaults();
        subtitleConfig = next;
        backend.putString(KEY_SUBTITLE, gson.toJson(next));
        return next;
    }

    public synchronized PreferenceConfig updatePreference(Updater<PreferenceConfig> updater) {
        PreferenceConfig next = updater.apply(preferenceConfig);
        if (next == null) next = PreferenceConfig.defaults();
        preferenceConfig = next;
        backend.putString(KEY_PREFERENCE, gson.toJson(next));
        return next;
    }

    public synchronized String getDailyHotCache(String dayStamp) {
        if (dayStamp == null || dayStamp.isEmpty()) return "";
        String savedDay = backend.getString(KEY_HOT_DAY, "");
        if (!dayStamp.equals(savedDay)) return "";
        return backend.getString(KEY_HOT_JSON, "");
    }

    public synchronized void putDailyHotCache(String dayStamp, String json) {
        if (dayStamp == null || json == null) return;
        backend.putString(KEY_HOT_DAY, dayStamp);
        backend.putString(KEY_HOT_JSON, json);
    }

    /** Exports all typed configuration objects as a clean portable JSON snapshot. */
    public synchronized String exportJson() {
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        root.add(KEY_NETWORK, gson.toJsonTree(networkConfig));
        root.add(KEY_SOURCE, gson.toJsonTree(sourceConfig));
        root.add(KEY_PLAYBACK, gson.toJsonTree(playbackConfig));
        root.add(KEY_SUBTITLE, gson.toJsonTree(subtitleConfig));
        root.add(KEY_PREFERENCE, gson.toJsonTree(preferenceConfig));
        return gson.toJson(root);
    }

    /** Restores configuration from a JSON snapshot exported by {@link #exportJson()}. */
    public synchronized boolean importJson(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) return false;
        try {
            JsonElement parsed = JsonParser.parseString(rawJson);
            if (!parsed.isJsonObject()) return false;
            JsonObject root = parsed.getAsJsonObject();
            boolean any = false;
            for (String key : new String[]{KEY_NETWORK, KEY_SOURCE, KEY_PLAYBACK, KEY_SUBTITLE, KEY_PREFERENCE}) {
                if (root.has(key) && root.get(key).isJsonObject()) {
                    backend.putString(key, root.get(key).toString());
                    any = true;
                }
            }
            if (any) {
                reloadFromBackend();
            }
            return any;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public synchronized void resetAll() {
        backend.clear();
        reloadFromBackend();
    }

    public synchronized void reloadFromBackend() {
        networkConfig = decodeOrDefault(KEY_NETWORK, NetworkConfig.class, NetworkConfig.defaults());
        sourceConfig = decodeOrDefault(KEY_SOURCE, SourceConfig.class, SourceConfig.defaults());
        playbackConfig = decodeOrDefault(KEY_PLAYBACK, PlaybackConfig.class, PlaybackConfig.defaults());
        subtitleConfig = decodeOrDefault(KEY_SUBTITLE, SubtitleConfig.class, SubtitleConfig.defaults());
        preferenceConfig = decodeOrDefault(KEY_PREFERENCE, PreferenceConfig.class, PreferenceConfig.defaults());
        // Re-validate invariants through constructors after Gson field deserialization.
        networkConfig = networkConfig.toBuilder().build();
        sourceConfig = sourceConfig.toBuilder().build();
        playbackConfig = playbackConfig.toBuilder().build();
        subtitleConfig = subtitleConfig.toBuilder().build();
        preferenceConfig = preferenceConfig.toBuilder().build();
    }

    private <T> T decodeOrDefault(String key, Class<T> type, T fallback) {
        String raw = backend.getString(key, null);
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            T decoded = gson.fromJson(raw, type);
            return decoded != null ? decoded : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    /** Utility for early attachBaseContext locale lookup before Application.onCreate(). */
    public static String peekLocaleCode(KeyValueStore backend) {
        if (backend == null) return PreferenceConfig.LOCALE_ZH;
        try {
            String raw = backend.getString(KEY_PREFERENCE, null);
            if (raw == null || raw.isEmpty()) return PreferenceConfig.LOCALE_ZH;
            JsonElement el = JsonParser.parseString(raw);
            if (el.isJsonObject() && el.getAsJsonObject().has("localeCode")) {
                String code = el.getAsJsonObject().get("localeCode").getAsString();
                return PreferenceConfig.LOCALE_ZH.equals(code) ? PreferenceConfig.LOCALE_ZH : PreferenceConfig.LOCALE_EN;
            }
        } catch (Throwable ignored) {
            // Fall through to default Chinese locale.
        }
        return PreferenceConfig.LOCALE_ZH;
    }

    public Map<String, String> debugSnapshot() {
        return backend.snapshot();
    }
}
