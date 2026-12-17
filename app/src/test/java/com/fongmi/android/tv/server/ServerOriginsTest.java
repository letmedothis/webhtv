package com.fongmi.android.tv.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public class ServerOriginsTest {

    private static final Set<String> HOSTS = new HashSet<>(Arrays.asList("127.0.0.1", "localhost", "192.168.1.5", "::1"));

    @Test
    public void acceptsOwnHostOnServerPort() {
        assertTrue(ServerOrigins.isSelf("http://192.168.1.5:9978", "9978", HOSTS));
    }

    @Test
    public void acceptsLoopbackHost() {
        assertTrue(ServerOrigins.isSelf("http://127.0.0.1:9978", "9978", HOSTS));
    }

    @Test
    public void rejectsOtherPort() {
        assertFalse(ServerOrigins.isSelf("http://192.168.1.5:8080", "9978", HOSTS));
    }

    @Test
    public void rejectsUnknownHost() {
        assertFalse(ServerOrigins.isSelf("http://evil.example:9978", "9978", HOSTS));
    }

    @Test
    public void rejectsHttpsOrigin() {
        assertFalse(ServerOrigins.isSelf("https://192.168.1.5:9978", "9978", HOSTS));
    }

    @Test
    public void rejectsNullOrEmptyOrigin() {
        assertFalse(ServerOrigins.isSelf(null, "9978", HOSTS));
        assertFalse(ServerOrigins.isSelf("", "9978", HOSTS));
    }

    @Test
    public void rejectsOriginWithUserInfo() {
        assertFalse(ServerOrigins.isSelf("http://user@192.168.1.5:9978", "9978", HOSTS));
    }

    @Test
    public void normalizesBracketedIpv6Host() {
        assertTrue(ServerOrigins.isSelf("http://[::1]:9978", "9978", HOSTS));
    }

    @Test
    public void comparesHostCaseInsensitively() {
        assertTrue(ServerOrigins.isSelf("http://LOCALHOST:9978", "9978", HOSTS));
    }

    @Test
    public void normalizeHostStripsIpv6Brackets() {
        assertEquals("::1", ServerOrigins.normalizeHost("[::1]"));
        assertEquals("192.168.1.5", ServerOrigins.normalizeHost("192.168.1.5"));
        assertEquals("", ServerOrigins.normalizeHost(null));
    }
}
