package com.github.tvbox.osc.core.parser;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SourcePlaySessionContractTest {
    @Test public void parserAndBothUiAdaptersDoNotUseSharedDispatcherCancellation() throws Exception {
        String jsonParallel = read("src/main/java/com/github/tvbox/osc/util/parser/JsonParallel.java");
        String source = read("src/main/java/com/github/tvbox/osc/viewmodel/SourceViewModel.java");
        String activity = read("src/main/java/com/github/tvbox/osc/ui/activity/PlayActivity.java");
        String fragment = read("src/main/java/com/github/tvbox/osc/ui/fragment/PlayFragment.java");
        String resolver = read("src/main/java/com/github/tvbox/osc/player/session/MediaResolveCoordinator.java");
        assertFalse(jsonParallel.contains("dispatcher().cancelAll()"));
        assertFalse(jsonParallel.contains("static ExecutorService executorService"));
        assertFalse(source.contains("future = threadPoolGetPlay.submit(callable)"));
        assertTrue(source.contains("future.cancel(true)"));
        assertTrue(source.contains("executor.shutdownNow()"));
        assertFalse(source.contains("getFixUrl("));
        assertFalse(source.contains("future.get(5, TimeUnit.SECONDS)"));
        assertFalse(source.contains("CompletableFuture"));
        assertTrue(activity.contains("sourceViewModel.cancelPlay()"));
        assertTrue(fragment.contains("sourceViewModel.cancelPlay()"));
        assertTrue(resolver.contains("SuperParse.doJsonJx(superRequestId, sourceUrl)"));
    }

    @Test public void playSourceHasNoSilentEmptyCatchThatSuppressesCleanupFailures() throws Exception {
        String source = read("src/main/java/com/github/tvbox/osc/viewmodel/SourceViewModel.java");
        java.util.regex.Matcher emptyCatch = java.util.regex.Pattern.compile(
                "catch\\s*\\([^)]*\\)\\s*\\{\\s*\\}").matcher(source);
        StringBuilder offenders = new StringBuilder();
        while (emptyCatch.find()) {
            int line = source.substring(0, emptyCatch.start()).split("\\R", -1).length;
            if (offenders.length() > 0) offenders.append(", ");
            offenders.append("line ").append(line).append(": ").append(emptyCatch.group());
        }
        assertTrue("silent empty catch blocks must be explained or removed: " + offenders,
                offenders.length() == 0);
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        assertTrue("missing source " + file.getAbsolutePath(), file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
