package com.fongmi.android.tv.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

public class PeerTokensTest {

    @Test
    public void matchesRejectsEmptyOrMissingTokens() {
        assertFalse(PeerTokens.matches(null, "token"));
        assertFalse(PeerTokens.matches("", "token"));
        assertFalse(PeerTokens.matches("token", null));
        assertFalse(PeerTokens.matches("token", ""));
    }

    @Test
    public void matchesOnlyAcceptsExactToken() {
        assertTrue(PeerTokens.matches("abc123", "abc123"));
        assertFalse(PeerTokens.matches("abc124", "abc123"));
    }

    @Test
    public void hostExtractsLowerCaseHostWithoutPortOrPath() {
        assertEquals("192.168.1.5", PeerTokens.host("http://192.168.1.5:9978/remote/trust/setup?p=x"));
        assertEquals("device.local", PeerTokens.host("http://Device.LOCAL:9978"));
        assertEquals("", PeerTokens.host("not a url"));
        assertEquals("", PeerTokens.host(""));
        assertEquals("", PeerTokens.host(null));
    }

    @Test
    public void peerMapRoundTrips() {
        Map<String, String> peers = new LinkedHashMap<>();
        peers.put("192.168.1.5", "token-a");
        peers.put("device.local", "token-b");
        Map<String, String> parsed = PeerTokens.parse(PeerTokens.serialize(peers));
        assertEquals("token-a", parsed.get("192.168.1.5"));
        assertEquals("token-b", parsed.get("device.local"));
    }

    @Test
    public void parseSkipsMalformedLines() {
        Map<String, String> parsed = PeerTokens.parse("malformed\n\n192.168.1.5 token-a\n");
        assertEquals(1, parsed.size());
        assertEquals("token-a", parsed.get("192.168.1.5"));
    }

    @Test
    public void serializeSkipsKeysThatWouldCorruptTheFormat() {
        Map<String, String> peers = new LinkedHashMap<>();
        peers.put("bad key", "token");
        peers.put("good", "token");
        String stored = PeerTokens.serialize(peers);
        assertFalse(stored, stored.contains("bad key"));
        assertTrue(stored, stored.contains("good"));
    }
}
