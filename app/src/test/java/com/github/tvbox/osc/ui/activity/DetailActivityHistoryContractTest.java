package com.github.tvbox.osc.ui.activity;

import com.github.tvbox.osc.core.history.HistoryRepository;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Quick Search A/B ownership regression for the long-lived ordered history writer. */
public class DetailActivityHistoryContractTest {
    @Test public void eachSubmissionCarriesItsOwnSourceKeyAcrossQuickSearchSwitch() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        List<String> written = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(2);
        HistoryRepository<DetailActivity.HistorySnapshot> repository = new HistoryRepository<>(executor, value -> {
            written.add(value.sourceKey);
            done.countDown();
        });
        try {
            repository.submit(new DetailActivity.HistorySnapshot("source-A", null), (sequence, error) -> { });
            repository.submit(new DetailActivity.HistorySnapshot("source-B", null), (sequence, error) -> { });
            assertTrue(done.await(1, TimeUnit.SECONDS));
            assertEquals(Arrays.asList("source-A", "source-B"), written);

            String source = read("src/main/java/com/github/tvbox/osc/ui/activity/DetailActivity.java");
            assertTrue(source.contains("value -> RoomDataManger.insertVodRecord(value.sourceKey, value.vodInfo)"));
            assertTrue(source.contains("new HistorySnapshot(sourceKey, snapshot)"));
            assertFalse(source.contains("RoomDataManger.insertVodRecord(sourceKey, value)"));
        } finally {
            repository.close();
            executor.shutdownNow();
        }
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        assertTrue(file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
