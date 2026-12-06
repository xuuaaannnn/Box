package com.github.tvbox.osc.core.proxy;

import java.io.File;
import java.io.IOException;

/**
 * Canonical path confinement helper to prevent LAN directory traversal in RemoteServer
 * (/file/, /upload, /newFolder, /delFolder, /delFile).
 */
public final class PathConfinement {
    private PathConfinement() {}

    /**
     * Resolves {@code relativePath} strictly inside {@code rootDir}.
     * Returns {@code null} if {@code relativePath} escapes {@code rootDir} via {@code ..},
     * absolute paths, or symlink traversal.
     */
    public static File resolveSafe(File rootDir, String relativePath) {
        if (rootDir == null) return null;
        try {
            File canonicalRoot = rootDir.getCanonicalFile();
            String cleaned = relativePath == null ? "" : relativePath.replace('\\', '/').trim();
            while (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
            if (cleaned.indexOf('\0') >= 0) return null;
            File candidate = cleaned.length() == 0
                    ? canonicalRoot
                    : new File(canonicalRoot, cleaned).getCanonicalFile();
            String rootPath = canonicalRoot.getPath();
            String candidatePath = candidate.getPath();
            if (candidatePath.equals(rootPath)) return candidate;
            String prefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
            return candidatePath.startsWith(prefix) ? candidate : null;
        } catch (IOException ignored) {
            return null;
        }
    }
}
