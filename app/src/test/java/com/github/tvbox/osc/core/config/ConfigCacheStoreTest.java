package com.github.tvbox.osc.core.config;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class ConfigCacheStoreTest {
    @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test public void cachedUtf8ConfigRoundTripsWithoutAddingLines() throws Exception {
        File cache = new File(temporaryFolder.newFolder("nested"), "source.json");
        String json = "{\"sites\":[{\"name\":\"测试源\"}]}";
        ConfigCacheStore.writeAtomically(cache, json);
        assertEquals(json, ConfigCacheStore.read(cache));
        assertFalse(new File(cache.getAbsolutePath() + ".tmp").exists());
    }

    @Test public void replacementPreservesCompleteNewContent() throws Exception {
        File cache = temporaryFolder.newFile("source.json");
        Files.write(cache.toPath(), "old-valid-config".getBytes(StandardCharsets.UTF_8));
        ConfigCacheStore.writeAtomically(cache, "new-valid-config-中文");
        assertEquals("new-valid-config-中文", ConfigCacheStore.read(cache));
        assertFalse(new File(cache.getAbsolutePath() + ".tmp").exists());
        assertFalse(new File(cache.getAbsolutePath() + ".bak").exists());
    }
}
