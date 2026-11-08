package com.github.tvbox.osc.core.source;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PythonLazyInitTest {
    @Test public void concurrentFirstUseInitializesOnceAndFailureIsNotMarkedStarted() throws Exception {
        LazyRuntime runtime = new LazyRuntime();
        AtomicInteger starts = new AtomicInteger();
        try {
            runtime.ensureStarted(() -> {
                starts.incrementAndGet();
                throw new IllegalStateException("init failed");
            });
        } catch (IllegalStateException expected) {
            assertEquals("init failed", expected.getMessage());
        }
        assertFalse(runtime.isStarted());
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread thread = new Thread(() -> {
                ready.countDown();
                try {
                    go.await(2, TimeUnit.SECONDS);
                    runtime.ensureStarted(starts::incrementAndGet);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            workers.add(thread);
            thread.start();
        }
        assertTrue(ready.await(2, TimeUnit.SECONDS));
        go.countDown();
        for (Thread worker : workers) worker.join(2000);
        assertEquals(2, starts.get()); // one failed attempt + exactly one successful attempt
        assertTrue(runtime.isStarted());
        runtime.ensureStarted(starts::incrementAndGet);
        assertEquals(2, starts.get());
    }

    @Test public void constructorConfigAndNormalFlavorDoNotStartChaquopy() throws Exception {
        String python = read("src/python/java/com/undcover/freedom/pyramid/PythonLoader.java");
        String loader = read("src/python/java/com/github/catvod/crawler/pyLoader.java");
        String normal = read("src/normal/java/com/github/catvod/crawler/pyLoader.java");
        String setApplication = python.substring(python.indexOf("public synchronized PythonLoader setApplication"),
                python.indexOf("public PythonLoader ensureStarted"));
        assertFalse(setApplication.contains("Python.start"));
        assertTrue(python.contains("pythonRuntime.ensureStarted"));
        assertTrue(loader.contains("!cls.contains(\".py\")"));
        assertFalse(normal.contains("Python.start"));
        assertFalse(normal.contains("ensureStarted"));
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        assertTrue(file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
