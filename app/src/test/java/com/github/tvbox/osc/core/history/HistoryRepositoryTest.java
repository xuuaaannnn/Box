package com.github.tvbox.osc.core.history;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HistoryRepositoryTest {
    @Test public void clickReturnsBeforeDaoAndRefreshesInOrderAfterReadYourWrite() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        List<String> store = Collections.synchronizedList(new ArrayList<String>());
        List<String> events = Collections.synchronizedList(new ArrayList<String>());
        CountDownLatch gate = new CountDownLatch(1);
        CountDownLatch completions = new CountDownLatch(2);
        HistoryRepository<String> repository = new HistoryRepository<>(executor, value -> {
            if (value.equals("A")) gate.await(2, TimeUnit.SECONDS);
            store.add(value);
        });
        String caller = Thread.currentThread().getName();
        long a = repository.submit("A", completion(events, store, completions, caller));
        long b = repository.submit("B", completion(events, store, completions, caller));
        assertEquals(1L, a);
        assertEquals(2L, b);
        assertTrue(store.isEmpty());
        gate.countDown();
        assertTrue(completions.await(3, TimeUnit.SECONDS));
        assertEquals("[A, B]", store.toString());
        assertEquals("[1:A, 2:B]", events.toString());
        repository.close();
        assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
        assertEquals(0L, repository.submit("C", (sequence, error) -> {
            assertEquals(0L, sequence);
            assertEquals("Closed", error);
        }));
    }

    @Test public void failedWriteDoesNotPublishSuccessRefresh() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch done = new CountDownLatch(1);
        List<String> callbacks = new ArrayList<>();
        HistoryRepository<String> repository = new HistoryRepository<>(executor, value -> {
            throw new IllegalStateException("dao failed");
        });
        repository.submit("A", (sequence, error) -> {
            callbacks.add(sequence + ":" + error);
            done.countDown();
        });
        assertTrue(done.await(2, TimeUnit.SECONDS));
        assertEquals("[1:IllegalStateException]", callbacks.toString());
        repository.close();
        assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
    }

    private static HistoryRepository.Completion completion(List<String> events, List<String> store,
                                                            CountDownLatch done, String caller) {
        return (sequence, error) -> {
            assertTrue(error.isEmpty());
            assertFalse(Thread.currentThread().getName().equals(caller));
            // This read is after the writer mutation, proving read-your-write before refresh.
            assertTrue(store.contains(sequence == 1 ? "A" : "B"));
            events.add(sequence + ":" + (sequence == 1 ? "A" : "B"));
            done.countDown();
        };
    }
}
