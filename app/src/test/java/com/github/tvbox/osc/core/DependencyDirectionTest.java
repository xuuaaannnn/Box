package com.github.tvbox.osc.core;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Architectural boundary guardrail enforcing strict unidirectional dependency rules across Box:
 *  - Zero Hawk or Doikki imports anywhere in the codebase.
 *  - Pure-Java {@code core/} has zero {@code android.*} imports and zero outward layer imports.
 *  - Non-UI layers ({@code core/}, {@code storage/}, {@code network/}, {@code source/},
 *    {@code player/}, {@code viewmodel/}, {@code util/}, {@code base/}, {@code server/})
 *    have zero upward imports into {@code com.github.tvbox.osc.ui.*}.
 *  - {@code storage/} has zero imports of {@code ApiConfig}.
 */
public class DependencyDirectionTest {
    private static final List<String> NON_UI_LAYERS = Arrays.asList(
            "com/github/tvbox/osc/core/",
            "com/github/tvbox/osc/storage/",
            "com/github/tvbox/osc/network/",
            "com/github/tvbox/osc/source/",
            "com/github/tvbox/osc/player/",
            "com/github/tvbox/osc/viewmodel/",
            "com/github/tvbox/osc/util/",
            "com/github/tvbox/osc/base/",
            "com/github/tvbox/osc/server/"
    );

    @Test
    public void enforcesCleanLayeredDependenciesAndBansRemovedFrameworks() throws Exception {
        File javaRoot = resolveJavaRoot();
        assertTrue("missing java root: " + javaRoot.getAbsolutePath(), javaRoot.isDirectory());

        assertFalse("xyz.doikki directory must stay completely deleted",
                new File(javaRoot, "xyz/doikki").exists());

        List<String> violations = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(javaRoot.toPath())) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java") || p.toString().endsWith(".kt"))
                    .forEach(p -> inspectFile(javaRoot.toPath(), p, violations));
        }

        assertTrue("Architectural dependency violations found:\n" + String.join("\n", violations),
                violations.isEmpty());
    }

    private static void inspectFile(Path root, Path file, List<String> violations) {
        String rel = root.relativize(file).toString().replace('\\', '/');
        String content;
        try {
            content = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            violations.add(rel + ": unreadable (" + e.getMessage() + ")");
            return;
        }
        String[] lines = content.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (!trimmed.startsWith("import ")) continue;

            if (trimmed.contains("com.orhanobut.hawk")) {
                violations.add(rel + ":" + (i + 1) + " forbidden Hawk import: " + trimmed);
            }
            if (trimmed.contains("xyz.doikki")) {
                violations.add(rel + ":" + (i + 1) + " forbidden Doikki import: " + trimmed);
            }
            if (rel.startsWith("com/github/tvbox/osc/core/")) {
                if (trimmed.contains("android.") || trimmed.contains("androidx.")) {
                    violations.add(rel + ":" + (i + 1) + " core/ must stay pure JVM: " + trimmed);
                }
                if (trimmed.contains("com.github.tvbox.osc.ui.")
                        || trimmed.contains("com.github.tvbox.osc.storage.")
                        || trimmed.contains("com.github.tvbox.osc.network.")
                        || trimmed.contains("com.github.tvbox.osc.source.")
                        || trimmed.contains("com.github.tvbox.osc.player.")) {
                    violations.add(rel + ":" + (i + 1) + " core/ must not depend on outer layers: " + trimmed);
                }
            }
            if (rel.startsWith("com/github/tvbox/osc/storage/")
                    && trimmed.contains("com.github.tvbox.osc.api.ApiConfig")) {
                violations.add(rel + ":" + (i + 1) + " storage/ must not depend on ApiConfig: " + trimmed);
            }
            for (String layer : NON_UI_LAYERS) {
                if (rel.startsWith(layer) && trimmed.contains("com.github.tvbox.osc.ui.")) {
                    violations.add(rel + ":" + (i + 1) + " upward UI import from " + layer + ": " + trimmed);
                }
            }
        }
    }

    private static File resolveJavaRoot() {
        File direct = new File("src/main/java");
        if (direct.isDirectory()) return direct;
        return new File("app/src/main/java");
    }
}
