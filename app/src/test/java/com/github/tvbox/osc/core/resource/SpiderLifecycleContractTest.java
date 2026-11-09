package com.github.tvbox.osc.core.resource;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SpiderLifecycleContractTest {
    @Test public void globalCloseRunsDirectlyOnOwnerWithoutSecondQueueHop() throws Exception {
        String global = read("src/main/java/com/github/tvbox/osc/util/js/Global.java");
        int start = global.indexOf("void closeOnOwningThread()");
        int end = global.indexOf("@Keep", start);
        assertTrue(start >= 0 && end > start);
        String close = global.substring(start, end);
        assertTrue(close.contains("JsResourceLifecycle.closeOnOwningThread"));
        assertFalse(close.contains("executor.execute"));
        assertFalse(close.contains("executor.submit"));
    }

    @Test public void bothSpiderImplementationsAwaitActualCloseWithoutInterruptingNativeCode() throws Exception {
        for (String name : new String[]{"JsSpider", "SpiderJS"}) {
            String source = read("src/main/java/com/github/tvbox/osc/util/js/" + name + ".java");
            int start = source.indexOf("public void destroy()");
            int end = source.indexOf("private", start);
            assertTrue(name + " destroy not found", start >= 0 && end > start);
            String destroy = source.substring(start, end);
            assertTrue(destroy.contains("global.closeOnOwningThread()"));
            assertTrue(destroy.contains("close.get(3, TimeUnit.SECONDS)"));
            assertTrue(destroy.contains("Thread.currentThread() == ownerThread"));
            assertFalse(destroy.contains("close.cancel(true)"));
            assertTrue(destroy.contains("state=timeout"));
        }
    }

    @Test public void playbackWhitelistAlsoBlocksLateRuntimeCreation() throws Exception {
        String loader = read("src/main/java/com/github/catvod/crawler/JsLoader.java");
        assertTrue(loader.contains("public static synchronized void suspendExcept"));
        assertTrue(loader.contains("public static synchronized void resume"));
        assertTrue(loader.contains("suspended && !key.equals(retainedSpiderKey)"));
        assertTrue(loader.contains("synchronized (JsLoader.class)"));
        assertTrue(loader.contains("spiders.remove(entry.getKey(), spider)"));
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        assertTrue(file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
