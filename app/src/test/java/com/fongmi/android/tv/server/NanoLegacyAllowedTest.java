package com.fongmi.android.tv.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import fi.iki.elonen.NanoHTTPD.Method;

public class NanoLegacyAllowedTest {

    @Test
    public void deviceActionsRemainAllowed() {
        assertTrue(Nano.legacyAllowed("/action", Method.POST));
        assertTrue(Nano.legacyAllowed("/action", Method.GET));
    }

    @Test
    public void readOnlyFileAccessRemainsAllowed() {
        assertTrue(Nano.legacyAllowed("/file", Method.GET));
        assertTrue(Nano.legacyAllowed("/file/media/movie.mp4", Method.GET));
        assertFalse("file access is read-only", Nano.legacyAllowed("/file", Method.POST));
    }

    @Test
    public void writeEndpointsRequireSessionOrPairingToken() {
        assertFalse(Nano.legacyAllowed("/upload", Method.POST));
        assertFalse(Nano.legacyAllowed("/delFile", Method.POST));
        assertFalse(Nano.legacyAllowed("/newFolder", Method.POST));
        assertFalse(Nano.legacyAllowed("/delFolder", Method.POST));
        assertFalse(Nano.legacyAllowed("/manage/file/archive", Method.POST));
        assertFalse(Nano.legacyAllowed("/remote/trust/setup", Method.POST));
    }
}
