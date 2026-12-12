package com.github.tvbox.osc.di;

import android.app.Application;
import android.content.Context;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.core.config.SettingsStore;
import com.google.gson.Gson;

/**
 * Explicit pure-Java Composition Root for Box.
 *
 * Centralizes dependency wiring and typed configuration access so modules compose from
 * explicit collaborators instead of hidden global singletons or scattered Hawk lookups.
 */
public final class AppGraph {
    private static volatile AppGraph instance;

    private final Application app;
    private final Gson gson;
    private final SettingsStore settings;
    private final String defaultApiUrl;

    private AppGraph(Application app) {
        this.app = app;
        this.gson = new Gson();
        this.settings = new SettingsStore(new SharedPrefsKeyValueStore(app), gson);
        String resApi = "";
        try {
            resApi = app.getString(R.string.app_source);
        } catch (Throwable ignored) {
            // Best-effort fallback if string resource is empty.
        }
        this.defaultApiUrl = resApi == null ? "" : resApi.trim();
    }

    public static AppGraph init(Application app) {
        if (instance == null) {
            synchronized (AppGraph.class) {
                if (instance == null) {
                    instance = new AppGraph(app);
                }
            }
        }
        return instance;
    }

    public static AppGraph get() {
        AppGraph current = instance;
        if (current == null) {
            throw new IllegalStateException("AppGraph.init(application) must be called in App.onCreate()");
        }
        return current;
    }

    public static boolean isInitialized() {
        return instance != null;
    }

    /** Safe locale peek usable inside BaseActivity.attachBaseContext() before Application.onCreate(). */
    public static String peekLocaleCode(Context base) {
        AppGraph current = instance;
        if (current != null) {
            return current.settings.preference().localeCode;
        }
        if (base == null) return com.github.tvbox.osc.core.config.PreferenceConfig.LOCALE_ZH;
        return SettingsStore.peekLocaleCode(new SharedPrefsKeyValueStore(base));
    }

    public Application app() {
        return app;
    }

    public Gson gson() {
        return gson;
    }

    public SettingsStore settings() {
        return settings;
    }

    public String defaultApiUrl() {
        return defaultApiUrl;
    }

    public String effectiveApiUrl() {
        return settings.source().effectiveApiUrl(defaultApiUrl);
    }
}
