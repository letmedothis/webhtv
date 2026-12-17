package com.fongmi.android.tv.server;

import java.io.File;

/** Canonical containment check for client supplied local file paths. */
public final class PathGuard {

    private PathGuard() {
    }

    public static boolean isInside(File root, File target) {
        if (root == null || target == null) return false;
        return isInside(canonical(root), canonical(target));
    }

    static boolean isInside(String rootPath, String targetPath) {
        if (rootPath == null || targetPath == null) return false;
        String base = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
        return targetPath.equals(rootPath) || targetPath.startsWith(base);
    }

    private static String canonical(File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception e) {
            return file.getAbsolutePath();
        }
    }
}
