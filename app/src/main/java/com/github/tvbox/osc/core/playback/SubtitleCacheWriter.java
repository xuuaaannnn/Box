package com.github.tvbox.osc.core.playback;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Real filesystem staging with deterministic temporary-file ownership and atomic publish. */
public final class SubtitleCacheWriter {
    public interface PublishAction { void run() throws IOException; }
    public interface Active {
        boolean isActive();
        /** Default compatibility boundary; SubtitleLoadGuard overrides this atomically. */
        default boolean publish(PublishAction publication) throws IOException {
            if (!isActive()) return false;
            publication.run();
            return true;
        }
    }

    private static final int TARGET_LOCK_COUNT = 64;
    private static final Object[] TARGET_LOCKS = new Object[TARGET_LOCK_COUNT];
    static {
        for (int i = 0; i < TARGET_LOCKS.length; i++) TARGET_LOCKS[i] = new Object();
    }

    private SubtitleCacheWriter() { }

    public static boolean write(File target, long loadId, byte[] content, Active active) throws IOException {
        if (target == null || content == null || active == null) throw new IllegalArgumentException("invalid subtitle cache input");
        File directory = target.getParentFile();
        if (directory == null) throw new IOException("subtitle target has no parent");
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("subtitle cache directory unavailable");
        }
        File temporary = new File(directory, target.getName() + "." + loadId + ".tmp");
        boolean published = false;
        try {
            if (!active.isActive()) return false;
            try (FileOutputStream output = new FileOutputStream(temporary, false)) {
                output.write(content);
                output.flush();
                output.getFD().sync();
            }
            if (!active.isActive()) return false;
            synchronized (targetLock(target)) {
                // This final identity check and rename are atomic for the production guard.
                // The preliminary check above remains outside the lock so a blocked/stale
                // supplier cannot hold up a newer writer before its ownership is known.
                published = active.publish(() -> renameReplacing(temporary, target, loadId));
                return published;
            }
        } finally {
            // Only this load's unique staging file is owned here; never delete another load's target.
            if (!published && temporary.exists() && !temporary.delete()) {
                throw new IOException("stale subtitle temporary cleanup failed: " + temporary.getName());
            }
        }
    }

    private static Object targetLock(File target) throws IOException {
        int hash = target.getCanonicalPath().hashCode();
        return TARGET_LOCKS[(hash & Integer.MAX_VALUE) % TARGET_LOCKS.length];
    }

    private static void renameReplacing(File temporary, File target, long loadId) throws IOException {
        // Android/Linux atomically replaces the old inode here.
        if (temporary.renameTo(target)) return;
        if (!target.exists()) throw new IOException("subtitle cache rename failed");
        // Windows JVMs do not replace an existing file with File.renameTo. Keep the old
        // complete file in a uniquely owned backup and roll back if the second rename fails.
        File backup = new File(target.getParentFile(), target.getName() + "." + loadId + ".bak");
        if (backup.exists() && !backup.delete()) throw new IOException("stale subtitle backup cleanup failed");
        if (!target.renameTo(backup)) throw new IOException("subtitle cache backup failed");
        if (temporary.renameTo(target)) {
            if (backup.exists() && !backup.delete()) throw new IOException("subtitle backup cleanup failed");
            return;
        }
        if (!backup.renameTo(target)) throw new IOException("subtitle cache rollback failed");
        throw new IOException("subtitle cache rename failed");
    }
}
