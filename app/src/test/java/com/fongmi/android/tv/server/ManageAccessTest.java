package com.fongmi.android.tv.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;

import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Method;
import fi.iki.elonen.NanoHTTPD.Response.Status;

public class ManageAccessTest {

    private static final String LAN_URL = "http://192.168.1.5:9978/m";
    private static final String LAN_HOST = "192.168.1.5:9978";
    private static final String LOOPBACK_URL = "http://127.0.0.1:9978/m";
    private static final String LOOPBACK_HOST = "127.0.0.1:9978";
    private static final String LAN_PEER = "192.168.1.9";
    private static final String LOCAL_PEER = "127.0.0.1";

    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final ManageAccess access = new ManageAccess(clock::get);

    @Test
    public void lanManagementNeedsOneTimeExchangeBeforeUse() {
        String link = access.issueLink(LAN_URL, ManageAccess.Scope.LAN_MANAGE);
        assertTrue(link, link.startsWith(LAN_URL + "#manage="));
        String grant = grantOf(link);

        assertEquals(Status.UNAUTHORIZED, access.denied(get(LAN_HOST, LAN_PEER), ManageAccess.Requirement.MANAGE));

        String cookie = access.exchange(post(LAN_HOST, LAN_PEER, grant));
        assertNotNull(cookie);
        assertTrue(cookie, cookie.startsWith("WebHTVManage="));
        assertTrue(cookie, cookie.contains("HttpOnly"));
        assertTrue(cookie, cookie.contains("SameSite=Strict"));
        assertNull("grant is single use", access.exchange(post(LAN_HOST, LAN_PEER, grant)));
        assertNull(access.denied(get(LAN_HOST, LAN_PEER, cookieOf(cookie)), ManageAccess.Requirement.MANAGE));
        assertNull("authorized pages may manage files", access.denied(get(LAN_HOST, LAN_PEER, cookieOf(cookie)), ManageAccess.Requirement.LOCAL));
        assertEquals(Status.FORBIDDEN, access.denied(get(LAN_HOST, LAN_PEER, cookieOf(cookie)), ManageAccess.Requirement.DEBUG));
    }

    @Test
    public void localManagementRequiresLoopbackPeerAndHost() {
        String grant = grantOf(access.issueLink(LOOPBACK_URL, ManageAccess.Scope.LOCAL_MANAGE));
        assertNull("non-loopback peer", access.exchange(post(LOOPBACK_HOST, LAN_PEER, grant)));
        assertNull("loopback grant used for another host", access.exchange(post(LAN_HOST, LAN_PEER, grant)));

        String cookie = access.exchange(post(LOOPBACK_HOST, LOCAL_PEER, grant));
        assertNotNull(cookie);
        assertEquals(Status.UNAUTHORIZED, access.denied(get(LOOPBACK_HOST, "192.168.1.7", cookieOf(cookie)), ManageAccess.Requirement.LOCAL));
    }

    @Test
    public void debugScopeCannotReachManagementOrFiles() {
        String grant = grantOf(access.issueLink("http://127.0.0.1:9978/debug/logs", ManageAccess.Scope.LOCAL_DEBUG));
        String cookie = access.exchange(post(LOOPBACK_HOST, LOCAL_PEER, grant));
        assertNotNull(cookie);
        assertTrue(cookie, cookie.startsWith("WebHTVDebug="));
        assertTrue(cookie, cookie.contains("Path=/debug"));

        String pair = cookieOf(cookie);
        assertNull(access.denied(get(LOOPBACK_HOST, LOCAL_PEER, pair), ManageAccess.Requirement.DEBUG));
        assertEquals(Status.FORBIDDEN, access.denied(get(LOOPBACK_HOST, LOCAL_PEER, pair), ManageAccess.Requirement.MANAGE));
        assertEquals(Status.FORBIDDEN, access.denied(get(LOOPBACK_HOST, LOCAL_PEER, pair), ManageAccess.Requirement.LOCAL));
    }

    @Test
    public void exchangeRejectsForeignOriginAndCrossSiteRequests() {
        String grant = grantOf(access.issueLink(LAN_URL, ManageAccess.Scope.LAN_MANAGE));
        assertNull(access.exchange(post(LAN_HOST, LAN_PEER, grant, Map.of("origin", "http://evil.test"))));
        assertNull(access.exchange(post(LAN_HOST, LAN_PEER, grant, Map.of("origin", "http://" + LAN_HOST, "sec-fetch-site", "cross-site"))));
        assertNotNull("rejected exchanges keep the grant usable", access.exchange(post(LAN_HOST, LAN_PEER, grant)));
    }

    @Test
    public void sessionsAreBoundToAuthorityAndPeer() {
        String cookie = cookieOf(access.exchange(post(LAN_HOST, LAN_PEER, grantOf(access.issueLink(LAN_URL, ManageAccess.Scope.LAN_MANAGE)))));
        assertEquals(Status.UNAUTHORIZED, access.denied(get(LAN_HOST, "192.168.1.20", cookie), ManageAccess.Requirement.MANAGE));
        assertEquals(Status.UNAUTHORIZED, access.denied(get("192.168.1.6:9978", LAN_PEER, cookie), ManageAccess.Requirement.MANAGE));
    }

    @Test
    public void revokedManagementClearsSessions() {
        String cookie = cookieOf(access.exchange(post(LAN_HOST, LAN_PEER, grantOf(access.issueLink(LAN_URL, ManageAccess.Scope.LAN_MANAGE)))));
        access.revokeManagement();
        assertEquals(Status.UNAUTHORIZED, access.denied(get(LAN_HOST, LAN_PEER, cookie), ManageAccess.Requirement.MANAGE));
    }

    @Test
    public void expiredGrantAndIdleSessionAreRejected() {
        String staleGrant = grantOf(access.issueLink(LAN_URL, ManageAccess.Scope.LAN_MANAGE));
        clock.addAndGet(TimeUnit.MINUTES.toMillis(6));
        assertNull(access.exchange(post(LAN_HOST, LAN_PEER, staleGrant)));

        String cookie = cookieOf(access.exchange(post(LAN_HOST, LAN_PEER, grantOf(access.issueLink(LAN_URL, ManageAccess.Scope.LAN_MANAGE)))));
        clock.addAndGet(TimeUnit.MINUTES.toMillis(11));
        assertEquals(Status.UNAUTHORIZED, access.denied(get(LAN_HOST, LAN_PEER, cookie), ManageAccess.Requirement.MANAGE));
    }

    @Test
    public void requirementsAndPlaybackActionsMatchPublicSurface() {
        assertEquals(ManageAccess.Requirement.MANAGE, ManageAccess.requirement("/m"));
        assertEquals(ManageAccess.Requirement.MANAGE, ManageAccess.requirement("/manage/devices"));
        assertEquals(ManageAccess.Requirement.LOCAL, ManageAccess.requirement("/file"));
        assertEquals(ManageAccess.Requirement.LOCAL, ManageAccess.requirement("/upload"));
        assertEquals(ManageAccess.Requirement.DEBUG, ManageAccess.requirement("/debug/logs"));
        assertEquals(ManageAccess.Requirement.PUBLIC, ManageAccess.requirement("/playback/current"));
        assertEquals("trust setup is token-gated in its handler, not by session", ManageAccess.Requirement.PUBLIC, ManageAccess.requirement("/remote/trust/setup"));

        for (String action : new String[]{"cast", "push", "search", "control", "danmaku"}) {
            assertTrue(action, ManageAccess.playbackAction(action));
        }
        assertFalse(ManageAccess.playbackAction("backup"));
        assertFalse(ManageAccess.playbackAction(null));
    }

    @Test
    public void legacyDeviceClientsStaySeparateFromBrowsers() {
        assertTrue(ManageAccess.legacyDeviceRequest(request(Method.POST, LAN_HOST, LAN_PEER, Map.of())));
        assertFalse(ManageAccess.legacyDeviceRequest(request(Method.POST, LAN_HOST, LAN_PEER, Map.of("origin", "http://" + LAN_HOST))));
        assertFalse(ManageAccess.legacyDeviceRequest(request(Method.GET, LAN_HOST, LAN_PEER, Map.of("sec-fetch-site", "same-origin"))));
        assertFalse(ManageAccess.legacyDeviceRequest(request(Method.POST, LAN_HOST, LAN_PEER, Map.of("sec-fetch-mode", "cors"))));
    }

    @Test
    public void invalidLinkAddressIsRejected() {
        for (String url : new String[]{"https://192.168.1.5:9978/m", "http://192.168.1.5/m", "http://user@192.168.1.5:9978/m", "http://192.168.1.5:9978/m#m"}) {
            try {
                access.issueLink(url, ManageAccess.Scope.LAN_MANAGE);
                throw new AssertionError("accepted " + url);
            } catch (IllegalArgumentException expected) {
                // management links must stay plain loopback/LAN HTTP without credentials or fragments
            }
        }
        try {
            access.issueLink("http://192.168.1.5:9978/m", ManageAccess.Scope.LOCAL_MANAGE);
            throw new AssertionError("local management must stay on loopback");
        } catch (IllegalArgumentException expected) {
        }
    }

    private IHTTPSession get(String host, String peer) {
        return request(Method.GET, host, peer, Map.of());
    }

    private IHTTPSession get(String host, String peer, String cookie) {
        return request(Method.GET, host, peer, Map.of("cookie", cookie));
    }

    private IHTTPSession post(String host, String peer, String grant) {
        return post(host, peer, grant, Map.of());
    }

    private IHTTPSession post(String host, String peer, String grant, Map<String, String> extra) {
        Map<String, String> headers = new LinkedHashMap<>(extra);
        headers.putIfAbsent("origin", "http://" + host);
        headers.put("x-webhtv-grant", grant);
        return request(Method.POST, host, peer, headers);
    }

    private IHTTPSession request(Method method, String host, String peer, Map<String, String> extra) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("host", host);
        headers.putAll(extra);
        return (IHTTPSession) Proxy.newProxyInstance(IHTTPSession.class.getClassLoader(),
                new Class<?>[]{IHTTPSession.class}, (proxy, called, args) -> switch (called.getName()) {
                    case "getMethod" -> method;
                    case "getHeaders" -> headers;
                    case "getRemoteIpAddress" -> peer;
                    default -> throw new UnsupportedOperationException(called.getName());
                });
    }

    private static String grantOf(String link) {
        return link.substring(link.indexOf("#manage=") + "#manage=".length());
    }

    private static String cookieOf(String cookie) {
        return cookie.substring(0, cookie.indexOf(';'));
    }
}
