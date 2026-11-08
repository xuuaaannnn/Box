package com.github.tvbox.osc.core;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DependencyDirectionTest {
    @Test public void parserPlaybackAndOtherCoresHaveNoAndroidOrUiDependency() throws Exception {
        File root = new File("src/main/java/com/github/tvbox/osc/core");
        if (!root.isDirectory()) root = new File("app", root.getPath());
        assertTrue(root.isDirectory());
        List<File> sources = new ArrayList<>();
        collect(root, sources);
        assertTrue(sources.size() > 10);
        for (File source : sources) {
            String text = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
            assertFalse(source.getPath(), text.contains("import android."));
            assertFalse(source.getPath(), text.contains("import androidx."));
            assertFalse(source.getPath(), text.contains("com.github.tvbox.osc.ui"));
            assertFalse(source.getPath(), text.contains(" record "));
            assertFalse(source.getPath(), text.contains(" sealed "));
        }
    }

    private static void collect(File directory, List<File> output) {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) collect(file, output);
            else if (file.getName().endsWith(".java")) output.add(file);
        }
    }
}
