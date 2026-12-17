package com.fongmi.android.tv.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;

public class PathGuardTest {

    @Test
    public void allowsRootItself() {
        assertTrue(PathGuard.isInside("/data/media/0/webhtv", "/data/media/0/webhtv"));
    }

    @Test
    public void allowsNestedPath() {
        assertTrue(PathGuard.isInside("/data/media/0/webhtv", "/data/media/0/webhtv/sub/movie.apk"));
    }

    @Test
    public void rejectsSiblingDirectoryWithSharedPrefix() {
        assertFalse(PathGuard.isInside("/data/media/0/webhtv", "/data/media/0/webhtv2/evil.apk"));
    }

    @Test
    public void rejectsOutsidePath() {
        assertFalse(PathGuard.isInside("/data/media/0/webhtv", "/data/data/com.evil/evil.apk"));
    }

    @Test
    public void rejectsNullInput() {
        assertFalse(PathGuard.isInside((String) null, "/data/media/0/webhtv/a"));
        assertFalse(PathGuard.isInside("/data/media/0/webhtv", (String) null));
    }

    @Test
    public void fileBasedCheckResolvesParentSegments() throws Exception {
        File root = new File(System.getProperty("java.io.tmpdir"), "pathguard-root").getCanonicalFile();
        assertTrue(PathGuard.isInside(root, new File(root, "movie.apk")));
        assertFalse(PathGuard.isInside(root, new File(root, "../escaped.apk")));
    }
}
