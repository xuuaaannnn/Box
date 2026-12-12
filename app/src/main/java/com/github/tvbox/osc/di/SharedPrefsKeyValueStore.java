package com.github.tvbox.osc.di;

import android.content.Context;
import android.content.SharedPreferences;

import com.github.tvbox.osc.core.config.KeyValueStore;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Standard Android SharedPreferences backend for {@link com.github.tvbox.osc.core.config.SettingsStore}.
 * Replaces Hawk + legacy native libconceal.so with zero native dependencies.
 */
public final class SharedPrefsKeyValueStore implements KeyValueStore {
    public static final String PREFS_NAME = "box_settings";

    private final SharedPreferences prefs;

    public SharedPrefsKeyValueStore(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    @Override
    public String getString(String key, String defaultValue) {
        return prefs.getString(key, defaultValue);
    }

    @Override
    public void putString(String key, String value) {
        prefs.edit().putString(key, value).apply();
    }

    @Override
    public void remove(String key) {
        prefs.edit().remove(key).apply();
    }

    @Override
    public Map<String, String> snapshot() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (entry.getValue() != null) {
                out.put(entry.getKey(), String.valueOf(entry.getValue()));
            }
        }
        return out;
    }

    @Override
    public void clear() {
        prefs.edit().clear().commit();
    }
}
