package com.github.tvbox.osc.core.playback;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;

public class SubtitleLoadGenerationTest {
    @Test public void sameUrlStillInvalidatesOldCallbackAndInstancesAreIndependent() {
        SubtitleLoadGuard first = new SubtitleLoadGuard();
        SubtitleLoadGuard second = new SubtitleLoadGuard();
        SubtitleLoadGuard.Token a = first.begin("A", "cache-A", "http://same/a.srt");
        SubtitleLoadGuard.Token b = first.begin("B", "cache-B", "http://same/a.srt");
        SubtitleLoadGuard.Token other = second.begin("A", "cache-A", "http://same/a.srt");
        assertFalse(first.isActive(a));
        assertTrue(first.isActive(b));
        assertTrue(second.isActive(other));
        assertEquals("B", b.playbackGeneration());
        assertEquals("cache-B", b.cacheKey());
        first.invalidate();
        assertFalse(first.isActive(b));
        assertTrue(second.isActive(other));
    }

    @Test public void invalidationImmediatelyAfterRenameCannotLeaveStalePublishedBytes() throws Exception {
        File directory = Files.createTempDirectory("subtitle-post-rename-race").toFile();
        try {
            File target = new File(directory, "same.srt");
            byte[] current = "current-B".getBytes(StandardCharsets.UTF_8);
            Files.write(target.toPath(), current);
            AtomicInteger activeChecks = new AtomicInteger();
            boolean published = SubtitleCacheWriter.write(target, 41,
                    "stale-A".getBytes(StandardCharsets.UTF_8), () -> {
                        int check = activeChecks.incrementAndGet();
                        // A is active for staging and the pre-rename gate, then B starts during rename.
                        return check <= 2;
                    });
            assertFalse("post-rename stale observation must be reported", published);
            assertEquals(3, activeChecks.get());
            assertArrayEquals("a false/stale result must not already have overwritten B's cache",
                    current, Files.readAllBytes(target.toPath()));
        } finally {
            File[] files = directory.listFiles();
            if (files != null) for (File file : files) assertTrue(file.delete());
            assertTrue(directory.delete());
        }
    }

    @Test public void staleWriterCannotOverwriteNewerCacheAfterPassingAnEarlierActivityCheck() throws Exception {
        File directory = Files.createTempDirectory("subtitle-cache-race").toFile();
        File target = new File(directory, "same.srt");
        SubtitleLoadGuard guard = new SubtitleLoadGuard();
        SubtitleLoadGuard.Token a = guard.begin("A", "key", "remote");
        CountDownLatch oldPassedSecondCheck = new CountDownLatch(1);
        CountDownLatch releaseOldRename = new CountDownLatch(1);
        AtomicInteger checks = new AtomicInteger();
        AtomicReference<Throwable> oldFailure = new AtomicReference<>();
        Thread oldWriter = new Thread(() -> {
            try {
                boolean published = SubtitleCacheWriter.write(target, a.loadId(),
                        "A-stale".getBytes(StandardCharsets.UTF_8), () -> {
                            boolean wasActive = guard.isActive(a);
                            if (checks.incrementAndGet() == 2) {
                                oldPassedSecondCheck.countDown();
                                try {
                                    if (!releaseOldRename.await(2, TimeUnit.SECONDS)) {
                                        throw new AssertionError("old rename gate timeout");
                                    }
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                    throw new AssertionError(interrupted);
                                }
                            }
                            return wasActive;
                        });
                if (published) throw new AssertionError("stale writer reported a current publish");
            } catch (Throwable error) {
                oldFailure.set(error);
            }
        }, "subtitle-stale-writer");
        oldWriter.start();
        try {
            assertTrue(oldPassedSecondCheck.await(1, TimeUnit.SECONDS));
            SubtitleLoadGuard.Token b = guard.begin("B", "key", "remote");
            assertTrue(SubtitleCacheWriter.write(target, b.loadId(),
                    "B-current".getBytes(StandardCharsets.UTF_8), () -> guard.isActive(b)));
            assertArrayEquals("B-current".getBytes(StandardCharsets.UTF_8),
                    Files.readAllBytes(target.toPath()));

            releaseOldRename.countDown();
            oldWriter.join(1000);
            assertFalse(oldWriter.isAlive());
            assertNull(oldFailure.get());
            assertArrayEquals("A passed its pre-rename check before B began, then overwrote B",
                    "B-current".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(target.toPath()));
        } finally {
            releaseOldRename.countDown();
            oldWriter.join(1000);
            File[] files = directory.listFiles();
            if (files != null) for (File file : files) assertTrue(file.delete());
            assertTrue(directory.delete());
        }
    }

    @Test public void cacheUsesRealBackgroundCompatibleRenameAndCleansOnlyStaleTemporary() throws Exception {
        File directory = Files.createTempDirectory("subtitle-cache").toFile();
        File target = new File(directory, "same.srt");
        SubtitleLoadGuard guard = new SubtitleLoadGuard();
        SubtitleLoadGuard.Token a = guard.begin("A", "key", "remote");
        assertTrue(SubtitleCacheWriter.write(target, a.loadId(), "old".getBytes(StandardCharsets.UTF_8),
                () -> guard.isActive(a)));
        assertArrayEquals("old".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(target.toPath()));

        SubtitleLoadGuard.Token b = guard.begin("B", "key", "remote");
        final boolean[] checked = {false};
        boolean published = SubtitleCacheWriter.write(target, b.loadId(), "new".getBytes(StandardCharsets.UTF_8),
                () -> {
                    if (!checked[0]) {
                        checked[0] = true;
                        return true; // allow staging, then invalidate before rename
                    }
                    return false;
                });
        assertFalse(published);
        assertArrayEquals("old".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(target.toPath()));
        assertFalse(new File(directory, "same.srt." + b.loadId() + ".tmp").exists());
        assertTrue(SubtitleCacheWriter.write(target, b.loadId(), "new".getBytes(StandardCharsets.UTF_8),
                () -> true));
        assertArrayEquals("new".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(target.toPath()));
        for (File file : directory.listFiles()) assertTrue(file.delete());
        assertTrue(directory.delete());
    }
}
