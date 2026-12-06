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
    public void playbackHostsDelegateToSingleCoordinatorWithoutDuplicatingPipeline() throws Exception {
        for (String path : new String[]{
                "src/main/java/com/github/tvbox/osc/ui/activity/PlayActivity.java",
                "src/main/java/com/github/tvbox/osc/ui/fragment/PlayFragment.java"}) {
            String src = read(path);
            assertTrue(path + " must use PlaybackSessionCoordinator",
                    src.contains("PlaybackSessionCoordinator"));
            assertTrue(path + " must use TrackAndSubtitleCoordinator",
                    src.contains("TrackAndSubtitleCoordinator"));
            assertTrue(path + " must use MediaResolveCoordinator",
                    src.contains("MediaResolveCoordinator"));
            assertTrue(path + " must delegate M3U8 pipeline",
                    src.contains("coordinator().prepareAndPlayUrl("));
            assertTrue(path + " must delegate autoRetry",
                    src.contains("coordinator().executeAutoRetry()"));
            assertTrue(path + " must delegate external player dispatch",
                    src.contains("coordinator().dispatchExternalPlayerIfConfigured("));
            assertTrue(path + " must forward VideoView telemetry into onProgressTick",
                    src.contains("coordinator().onProgressTick(mVideoView,"));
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

        String sessionCoord = read("src/main/java/com/github/tvbox/osc/player/session/PlaybackSessionCoordinator.java");
        assertTrue(sessionCoord.contains("shouldProactivelyFailover("));
        assertTrue(sessionCoord.contains("acceptCandidatePlaylistDuration("));
        assertTrue(sessionCoord.contains("M3u8EvidenceFilter.totalDurationSeconds("));

        String resolveCoord = read("src/main/java/com/github/tvbox/osc/player/session/MediaResolveCoordinator.java");
        assertTrue(resolveCoord.contains("LowEndProfile.isLowEndDevice("));
        assertTrue(resolveCoord.contains("detachFromParent("));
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
    public void searchScreensUseEarlyReturnCoordinatorAndHealthRanking() throws Exception {
        String fastSearch = read("src/main/java/com/github/tvbox/osc/ui/activity/FastSearchActivity.java");
        String search = read("src/main/java/com/github/tvbox/osc/ui/activity/SearchActivity.java");
        assertTrue(fastSearch.contains("new EarlyReturnSearchCoordinator("));
        assertTrue(fastSearch.contains("SourceHealthManager::score"));
        assertTrue(fastSearch.contains("rankedGroups()"));
        assertTrue(search.contains("new EarlyReturnSearchCoordinator("));
        assertTrue(search.contains("SourceHealthManager.score("));
    }

    @Test
    public void javaSerializationIsReplacedAndDoubanUsesSwrCache() throws Exception {
        String cacheMgr = read("src/main/java/com/github/tvbox/osc/cache/CacheManager.java");
        String detail = read("src/main/java/com/github/tvbox/osc/ui/activity/DetailActivity.java");
        String doubanVm = read("src/main/java/com/github/tvbox/osc/viewmodel/DoubanHomeViewModel.java");

        assertTrue(cacheMgr.contains("CacheValueCodec.encode("));
        assertTrue(cacheMgr.contains("CacheValueCodec.decode("));
        assertFalse(cacheMgr.contains("ObjectOutputStream"));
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
