package com.github.tvbox.osc.core.config;

import org.junit.Test;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Pure JVM tests for typed configuration objects and {@link SettingsStore}.
 */
public class SettingsStoreTest {

    private static final class InMemoryKeyValueStore implements KeyValueStore {
        private final Map<String, String> map = new HashMap<>();

        @Override public String getString(String key, String defaultValue) {
            return map.containsKey(key) ? map.get(key) : defaultValue;
        }
        @Override public void putString(String key, String value) { map.put(key, value); }
        @Override public void remove(String key) { map.remove(key); }
        @Override public Map<String, String> snapshot() { return new HashMap<>(map); }
        @Override public void clear() { map.clear(); }
    }

    @Test
    public void defaultsAreSingleSourceOfTruthAndValidated() {
        SettingsStore store = new SettingsStore(new InMemoryKeyValueStore());
        assertEquals(PlaybackConfig.PLAYER_EXO, store.playback().playerType);
        assertTrue(store.playback().showPreview);
        assertTrue(store.playback().adPurifyEnabled);
        assertEquals(100, store.preference().historyLimitCount());
        assertTrue(store.preference().isChinese());
        assertEquals(0, store.network().dohIndex);
        assertEquals("https://fallback.example", store.source().effectiveApiUrl("https://fallback.example"));
    }

    @Test
    public void typedUpdatesPersistAcrossStoreReloadAndExportImport() {
        InMemoryKeyValueStore backend = new InMemoryKeyValueStore();
        SettingsStore store = new SettingsStore(backend);

        store.updateSource(s -> s.toBuilder()
                .apiUrl("https://tv.example/config.json")
                .recordApiHistory("https://tv.example/config.json")
                .toggleSearchSource("https://tv.example/config.json", "site_a", true)
                .toggleSearchSource("https://tv.example/config.json", "site_b", true)
                .toggleSearchSource("https://tv.example/config.json", "site_b", false)
                .build());
        store.updatePlayback(p -> p.toBuilder()
                .playerType(1) // legacy IJK normalized to ExoPlayer
                .showPreview(false)
                .seekStepSeconds(15)
                .build());
        store.updatePreference(p -> p.toBuilder()
                .localeCode(PreferenceConfig.LOCALE_EN)
                .historyLimitIndex(1)
                .build());

        // Reload from persisted backend
        SettingsStore reloaded = new SettingsStore(backend);
        assertEquals("https://tv.example/config.json", reloaded.source().apiUrl);
        Set<String> expectedSources = new LinkedHashSet<>();
        expectedSources.add("site_a");
        assertEquals(expectedSources, reloaded.source().enabledSearchSourcesFor("https://tv.example/config.json"));
        assertEquals(PlaybackConfig.PLAYER_EXO, reloaded.playback().playerType);
        assertFalse(reloaded.playback().showPreview);
        assertEquals(15, reloaded.playback().seekStepSeconds);
        assertEquals(40, reloaded.preference().historyLimitCount());
        assertFalse(reloaded.preference().isChinese());
        assertEquals(PreferenceConfig.LOCALE_EN, SettingsStore.peekLocaleCode(backend));

        // Portable JSON export -> fresh store import
        String exported = reloaded.exportJson();
        SettingsStore imported = new SettingsStore(new InMemoryKeyValueStore());
        assertTrue(imported.importJson(exported));
        assertEquals("https://tv.example/config.json", imported.source().apiUrl);
        assertEquals(15, imported.playback().seekStepSeconds);
        assertEquals(40, imported.preference().historyLimitCount());

        // Reset restores clean defaults
        imported.resetAll();
        assertEquals("", imported.source().apiUrl);
        assertEquals(100, imported.preference().historyLimitCount());
        assertTrue(imported.preference().isChinese());
    }

    @Test
    public void dailyHotCacheExpiresWhenDayStampChanges() {
        SettingsStore store = new SettingsStore(new InMemoryKeyValueStore());
        store.putDailyHotCache("20261212", "{\"subjects\":[]}");
        assertEquals("{\"subjects\":[]}", store.getDailyHotCache("20261212"));
        assertEquals("", store.getDailyHotCache("20261213"));
    }
}
