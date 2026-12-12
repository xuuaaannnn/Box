package com.github.tvbox.osc.di;

import android.app.Application;
import android.content.Context;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.core.config.SettingsStore;
import com.github.tvbox.osc.network.HttpClientFactory;
import com.github.tvbox.osc.player.core.MediaPlayerFactory;
import com.github.tvbox.osc.player.media3.Media3PlayerAdapter;
import com.github.tvbox.osc.player.system.SystemMediaPlayerAdapter;
import com.github.tvbox.osc.source.CatalogRepository;
import com.github.tvbox.osc.source.SuggestService;
import com.github.tvbox.osc.storage.BoxDatabaseManager;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.storage.FavoriteRepository;
import com.github.tvbox.osc.storage.SearchHistoryRepository;
import com.github.tvbox.osc.storage.WatchHistoryRepository;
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
    private final BoxDatabaseManager databaseManager;
    private final WatchHistoryRepository watchHistory;
    private final FavoriteRepository favorites;
    private final SearchHistoryRepository searchHistory;
    private final HttpClientFactory http;
    private final CatalogRepository catalog;
    private final SuggestService suggest;
    private final MediaPlayerFactory playerFactory;

    private AppGraph(Application app) {
        this.app = app;
        this.gson = new Gson();
        this.settings = new SettingsStore(new SharedPrefsKeyValueStore(app), gson);
        this.databaseManager = new BoxDatabaseManager(app);
        this.watchHistory = new WatchHistoryRepository(databaseManager, settings);
        this.favorites = new FavoriteRepository(databaseManager);
        this.searchHistory = new SearchHistoryRepository(databaseManager);
        this.http = new HttpClientFactory(app, settings);
        this.catalog = new CatalogRepository(http, gson);
        this.suggest = new SuggestService(http);
        java.util.Map<Integer, MediaPlayerFactory.Provider> engines = new java.util.LinkedHashMap<>();
        engines.put(PlayerHelper.PLAYER_EXO, ctx -> new Media3PlayerAdapter(ctx, http, settings));
        engines.put(PlayerHelper.PLAYER_SYSTEM, SystemMediaPlayerAdapter::new);
        this.playerFactory = new MediaPlayerFactory(PlayerHelper.PLAYER_EXO, engines);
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

    public BoxDatabaseManager databaseManager() {
        return databaseManager;
    }

    public WatchHistoryRepository watchHistory() {
        return watchHistory;
    }

    public FavoriteRepository favorites() {
        return favorites;
    }

    public SearchHistoryRepository searchHistory() {
        return searchHistory;
    }

    public HttpClientFactory http() {
        return http;
    }

    public CatalogRepository catalog() {
        return catalog;
    }

    public SuggestService suggest() {
        return suggest;
    }

    public MediaPlayerFactory playerFactory() {
        return playerFactory;
    }
}
