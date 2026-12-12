package com.github.tvbox.osc.core.config;

import java.util.Map;

/**
 * Minimal persistence port for {@link SettingsStore}.
 * Keeps the entire configuration domain pure Java and unit-testable in memory.
 */
public interface KeyValueStore {
    String getString(String key, String defaultValue);

    void putString(String key, String value);

    void remove(String key);

    Map<String, String> snapshot();

    void clear();
}
