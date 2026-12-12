package com.github.tvbox.osc.core;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Architectural guardrail contract tests ensuring the refactored boundaries remain intact.
 */
public class SystemArchitectureContractTest {

    @Test
    public void playbackHostsAreThinShellsDelegatingToUnifiedVodEngine() throws Exception {
        for (String path : new String[]{
                "src/main/java/com/github/tvbox/osc/ui/activity/PlayActivity.java",
                "src/main/java/com/github/tvbox/osc/ui/fragment/PlayFragment.java"}) {
            String src = read(path);
            assertTrue(path + " must delegate to VodPlaybackEngine",
                    src.contains("new VodPlaybackEngine("));
            assertTrue(path + " must attach views through VodPlaybackEngine",
                    src.contains("engine.attachViews("));
            assertFalse(path + " must not duplicate proxyPurifiedM3u8",
                    src.contains("private void proxyPurifiedM3u8("));
            assertFalse(path + " must not duplicate MXPlayer.run",
                    src.contains("MXPlayer.run("));
            assertFalse(path + " must not duplicate SysWebClient",
                    src.contains("class SysWebClient"));
            assertFalse(path + " must not duplicate XWalkWebClient",
                    src.contains("class XWalkWebClient"));
            assertFalse(path + " must not duplicate selectMyAudioTrack",
                    src.contains("void selectMyAudioTrack("));
            assertFalse(path + " must not duplicate initSubtitleView",
                    src.contains("void initSubtitleView("));
            assertFalse(path + " must not duplicate initDanmuView",
                    src.contains("void initDanmuView("));
            assertFalse(path + " must not duplicate parseMix",
                    src.contains("void parseMix("));
        }

        String engine = read("src/main/java/com/github/tvbox/osc/player/session/VodPlaybackEngine.java");
        assertTrue(engine.contains("PlaybackSessionCoordinator"));
        assertTrue(engine.contains("TrackAndSubtitleCoordinator"));
        assertTrue(engine.contains("MediaResolveCoordinator"));
        assertTrue(engine.contains("VodEpisodeNavigator."));
        assertTrue(engine.contains("coordinator().prepareAndPlayUrl("));
        assertTrue(engine.contains("coordinator().executeAutoRetry()"));
        assertTrue(engine.contains("coordinator().dispatchExternalPlayerIfConfigured("));
        assertTrue(engine.contains("coordinator().onProgressTick(videoView,"));

        String sessionCoord = read("src/main/java/com/github/tvbox/osc/player/session/PlaybackSessionCoordinator.java");
        assertTrue(sessionCoord.contains("shouldProactivelyFailover("));
        assertTrue(sessionCoord.contains("acceptCandidatePlaylistDuration("));
        assertTrue(sessionCoord.contains("M3u8EvidenceFilter.totalDurationSeconds("));

        String resolveCoord = read("src/main/java/com/github/tvbox/osc/player/session/MediaResolveCoordinator.java");
        assertFalse("WebView sniffing must stay removed", resolveCoord.contains("android.webkit.WebView"));
        assertFalse("XWalkView sniffing must stay removed", resolveCoord.contains("XWalkView"));
        assertTrue(resolveCoord.contains("host.isSessionActive(parseSessionId)"));
    }

    @Test
    public void removedLegacyModulesAndNativeBloatStayDeleted() {
        for (String removed : new String[]{
                "src/main/java/com/github/tvbox/osc/ui/activity/LivePlayActivity.java",
                "src/main/java/com/github/tvbox/osc/ui/activity/DriveActivity.java",
                "src/main/java/com/github/tvbox/osc/ui/activity/AppsActivity.java",
                "src/main/java/com/github/tvbox/osc/ui/activity/FastSearchActivity.java",
                "src/main/java/com/github/tvbox/osc/ui/activity/HistoryActivity.java",
                "src/main/java/com/github/tvbox/osc/ui/activity/CollectActivity.java",
                "src/main/java/com/github/tvbox/osc/ui/fragment/ModelSettingFragment.java",
                "src/main/java/com/github/tvbox/osc/player/IjkmPlayer.java",
                "src/main/java/com/github/catvod/crawler/JsLoader.java",
                "src/main/java/com/github/tvbox/osc/util/XWalkUtils.java",
                "src/main/jniLibs"}) {
            assertFalse("removed legacy artifact must stay deleted: " + removed,
                    new File(removed).exists() || new File("app", removed).exists());
        }
    }

    @Test
    public void gatewayAndSourceRuntimeRoutingAreDecoupled() throws Exception {
        String apiConfig = read("src/main/java/com/github/tvbox/osc/api/ApiConfig.java");
        String remoteServer = read("src/main/java/com/github/tvbox/osc/server/RemoteServer.java");
        String app = read("src/main/java/com/github/tvbox/osc/base/App.java");
        String sourceVm = read("src/main/java/com/github/tvbox/osc/viewmodel/SourceViewModel.java");
        String rootBuild = readFile(new File("settings.gradle").isFile()
                ? new File("build.gradle") : new File("../build.gradle"));
        String appBuild = readFile(new File("settings.gradle").isFile()
                ? new File("app/build.gradle") : new File("build.gradle"));

        assertTrue(apiConfig.contains("SourceRuntimeRegistry.resolveSpider("));
        assertTrue(apiConfig.contains("SourceRuntimeRegistry.dispatchLocalProxy("));
        assertFalse(apiConfig.contains("getHomeSourceBean().getApi()"));
        assertTrue(remoteServer.contains("\"/api/updateUrl\""));
        assertTrue(remoteServer.contains("\"/api/remote/version\""));
        assertTrue(app.contains("ControlManager.get().startServer()"));
        assertFalse(app.contains("AndServer"));
        assertFalse(rootBuild.contains("andserver"));
        assertFalse(appBuild.contains("andserver"));
        assertFalse("Legacy WebController.kt must stay removed",
                new File("app/src/main/java/com/github/tvbox/osc/server/WebController.kt").exists()
                        || new File("src/main/java/com/github/tvbox/osc/server/WebController.kt").exists());
        assertTrue(sourceVm.contains("AppExecutors.newSpiderPool("));
    }

    @Test
    public void searchScreensAndDetailShareUnifiedSearchControllerAndPartitioner() throws Exception {
        String search = read("src/main/java/com/github/tvbox/osc/ui/activity/SearchActivity.java");
        String detail = read("src/main/java/com/github/tvbox/osc/ui/activity/DetailActivity.java");
        String controller = read("src/main/java/com/github/tvbox/osc/util/SearchSessionController.java");

        String routeDiscovery = read("src/main/java/com/github/tvbox/osc/source/RouteDiscoveryService.java");
        assertTrue(search.contains("new SearchSessionController("));
        assertTrue(detail.contains("new RouteDiscoveryService()"));
        assertTrue(routeDiscovery.contains("new SearchSessionController("));
        assertTrue(routeDiscovery.contains("RouteRanker.rank("));
        assertTrue(detail.contains("EpisodeGroupPartitioner.partition("));
        assertTrue(controller.contains("new EarlyReturnSearchCoordinator("));
        assertTrue(controller.contains("SourceHealthManager::score"));
        assertTrue(controller.contains("rankedGroups()"));
        assertTrue(controller.contains("SourceHealthManager.score("));
        String suggest = read("src/main/java/com/github/tvbox/osc/source/SuggestService.java");
        String catalog = read("src/main/java/com/github/tvbox/osc/source/CatalogRepository.java");
        assertTrue(search.contains("AppGraph.get().suggest()"));
        assertTrue(suggest.contains("SearchSuggestCache"));
        assertTrue(suggest.contains("fetchFallbackSuggest("));
        assertTrue(catalog.contains("Map<Integer, VodSourceDriver>"));
        assertFalse("Redundant urlhttp package must stay removed",
                new File("app/src/main/java/com/github/tvbox/osc/util/urlhttp").exists()
                        || new File("src/main/java/com/github/tvbox/osc/util/urlhttp").exists());
        assertFalse("Static search-titles.tsv must stay removed",
                new File("app/src/main/assets/search-titles.tsv").exists()
                        || new File("src/main/assets/search-titles.tsv").exists());
    }

    @Test
    public void greenfieldStorageReplacesLegacyCacheAndDoubanUsesSwrCache() throws Exception {
        String db = read("src/main/java/com/github/tvbox/osc/storage/db/BoxDatabase.java");
        String progressEntity = read("src/main/java/com/github/tvbox/osc/storage/db/EpisodeProgressEntity.java");
        String historyRepo = read("src/main/java/com/github/tvbox/osc/storage/WatchHistoryRepository.java");
        String detail = read("src/main/java/com/github/tvbox/osc/ui/activity/DetailActivity.java");
        String doubanVm = read("src/main/java/com/github/tvbox/osc/viewmodel/DoubanHomeViewModel.java");

        assertTrue(db.contains("version = 1"));
        assertTrue(progressEntity.contains("onDelete = ForeignKey.CASCADE"));
        assertTrue(historyRepo.contains("RouteProgressResolver.resolve("));
        assertFalse(historyRepo.contains("ObjectOutputStream"));
        assertFalse(historyRepo.contains("import com.github.tvbox.osc.api.ApiConfig"));
        assertFalse("Legacy CacheManager must stay removed",
                new File("app/src/main/java/com/github/tvbox/osc/cache/CacheManager.java").exists()
                        || new File("src/main/java/com/github/tvbox/osc/cache/CacheManager.java").exists());
        assertTrue(detail.contains("vodInfo.copy()"));
        assertFalse(detail.contains("new ObjectOutputStream"));
        assertTrue(doubanVm.contains("DoubanSwrCache"));
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        return readFile(file);
    }

    private static String readFile(File file) throws Exception {
        assertTrue("missing file: " + file.getPath(), file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
