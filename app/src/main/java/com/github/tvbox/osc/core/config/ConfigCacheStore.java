package com.github.tvbox.osc.core.config;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Small UTF-8 cache writer which never truncates the last known-good file before replacement. */
public final class ConfigCacheStore {
    private ConfigCacheStore() {
    }

    public static String read(File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    public static synchronized void writeAtomically(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Cannot create cache directory");
        }
        File temporary = new File(file.getAbsolutePath() + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temporary, false)) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
            output.flush();
            output.getFD().sync();
        }
        if (temporary.renameTo(file)) return;

        // Some platforms cannot rename over an existing file. Keep a backup during that fallback.
        File backup = new File(file.getAbsolutePath() + ".bak");
        if (backup.exists() && !backup.delete()) throw new IOException("Cannot remove stale cache backup");
        boolean hadOriginal = file.exists();
        if (hadOriginal && !file.renameTo(backup)) {
            throw new IOException("Cannot preserve existing config cache");
        }
        if (temporary.renameTo(file)) {
            if (backup.exists()) backup.delete();
            return;
        }
        if (hadOriginal) backup.renameTo(file);
        throw new IOException("Cannot replace config cache");
    }
}
