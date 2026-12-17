package com.fongmi.android.tv.server;

import java.net.URI;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Method;
import fi.iki.elonen.NanoHTTPD.Response.Status;

public final class ManageAccess {

    public static final String EXCHANGE_PATH = "/manage/auth";
    public static final String GRANT_HEADER = "X-WebHTV-Grant";
    private static final String MANAGE_COOKIE = "WebHTVManage";
    private static final String DEBUG_COOKIE = "WebHTVDebug";
    private static final long GRANT_TTL = TimeUnit.MINUTES.toMillis(5);
    private static final long IDLE_TTL = TimeUnit.MINUTES.toMillis(10);
    private static final long SESSION_TTL = TimeUnit.HOURS.toMillis(2);
    private static final int MAX_ENTRIES = 64;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ManageAccess INSTANCE = new ManageAccess(() -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));

    public enum Scope { LAN_MANAGE, LOCAL_MANAGE, LOCAL_DEBUG }

    enum Requirement { PUBLIC, MANAGE, LOCAL, DEBUG }

    private final LongSupplier clock;
    private final Map<String, Grant> grants = new LinkedHashMap<>();
    private final Map<String, Session> sessions = new LinkedHashMap<>();

    ManageAccess(LongSupplier clock) {
        this.clock = clock;
    }

    public static ManageAccess get() {
        return INSTANCE;
    }

    public synchronized String issueLink(String url, Scope scope) {
        URI uri = URI.create(url);
        String authority = uri.getRawAuthority();
        if (!"http".equals(uri.getScheme()) || uri.getHost() == null || uri.getPort() <= 0
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Invalid management address");
        }
        if (requiresLoopback(scope) && !"127.0.0.1".equals(uri.getHost())) {
            throw new IllegalArgumentException("Local management requires a loopback address");
        }
        prune();
        String key = token();
        remember(grants, key, new Grant(scope, authority.toLowerCase(Locale.ROOT), clock.getAsLong() + GRANT_TTL));
        return url + "#manage=" + key;
    }

    public synchronized void revokeManagement() {
        grants.values().removeIf(grant -> isManagement(grant.scope()));
        sessions.values().removeIf(session -> isManagement(session.scope));
    }

    synchronized String exchange(IHTTPSession request) {
        String authority = authority(request);
        if (request.getMethod() != Method.POST || !originAllowed(request, authority, true)) return null;
        Grant grant = consume(request);
        if (grant == null) return null;
        long now = clock.getAsLong();
        String key = token();
        remember(sessions, key, new Session(grant.scope(), authority, request.getRemoteIpAddress(), now + SESSION_TTL, now));
        return cookie(grant.scope()) + "=" + key + "; Path=" + cookiePath(grant.scope())
                + "; HttpOnly; SameSite=Strict; Max-Age=" + TimeUnit.MILLISECONDS.toSeconds(SESSION_TTL);
    }

    synchronized Status denied(IHTTPSession request, Requirement required) {
        if (required == Requirement.PUBLIC) return null;
        prune();
        String authority = authority(request);
        if (!originAllowed(request, authority, request.getMethod() == Method.POST)) return Status.FORBIDDEN;
        boolean otherScope = false;
        for (String pair : request.getHeaders().getOrDefault("cookie", "").split(";")) {
            String entry = pair.trim();
            int equals = entry.indexOf('=');
            if (equals < 0) continue;
            Session session = sessions.get(entry.substring(equals + 1));
            if (session == null || !entry.substring(0, equals).equals(cookie(session.scope))
                    || !session.authority.equals(authority) || !session.peer.equals(request.getRemoteIpAddress())
                    || (requiresLoopback(session.scope) && !isLoopback(request.getRemoteIpAddress()))) continue;
            if (allows(session.scope, required)) {
                session.lastAccess = clock.getAsLong();
                return null;
            }
            otherScope = true;
        }
        return otherScope ? Status.FORBIDDEN : Status.UNAUTHORIZED;
    }

    static Requirement requirement(String path) {
        return switch (path) {
            case "/m", "/manage.html", "/manage/session", "/manage/devices", "/manage/action",
                 "/manage/remote/ping" -> Requirement.MANAGE;
            case "/file", "/upload", "/newFolder", "/delFolder", "/delFile" -> Requirement.LOCAL;
            default -> {
                if (path.startsWith("/manage/") || path.startsWith("/file/")) yield Requirement.LOCAL;
                if (path.startsWith("/debug/")) yield Requirement.DEBUG;
                yield Requirement.PUBLIC;
            }
        };
    }

    /**
     * Requests from another device's app or from automation tools carry no browser
     * fetch metadata. {@code Nano} keeps that behavior only for the narrowed whitelist
     * (device actions and read-only file access) plus paired-peer tokens; writes to
     * remote files now require either a session or a pairing token.
     */
    static boolean legacyDeviceRequest(IHTTPSession request) {
        Map<String, String> headers = request.getHeaders();
        return !headers.containsKey("origin") && !headers.containsKey("sec-fetch-site")
                && !headers.containsKey("sec-fetch-mode");
    }

    static boolean playbackAction(String action) {
        if (action == null) return false;
        return switch (action) {
            case "cast", "push", "search", "control", "danmaku" -> true;
            default -> false;
        };
    }

    static boolean playbackForm(IHTTPSession request) {
        if (request.getMethod() != Method.POST || request.getHeaders().containsKey("transfer-encoding")) return false;
        String type = request.getHeaders().getOrDefault("content-type", "");
        if (!type.split(";", 2)[0].trim().equalsIgnoreCase("application/x-www-form-urlencoded")) return false;
        try {
            long length = Long.parseLong(request.getHeaders().getOrDefault("content-length", ""));
            return length >= 0 && length <= 1024 * 1024;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static boolean playbackOriginAllowed(IHTTPSession request) {
        return originAllowed(request, authority(request), false);
    }

    private Grant consume(IHTTPSession request) {
        prune();
        String key = request.getHeaders().get(GRANT_HEADER.toLowerCase(Locale.ROOT));
        Grant grant = grants.get(key);
        if (grant == null || !grant.authority().equals(authority(request))
                || (requiresLoopback(grant.scope()) && !isLoopback(request.getRemoteIpAddress()))) return null;
        return grants.remove(key);
    }

    private void prune() {
        long now = clock.getAsLong();
        grants.values().removeIf(grant -> now >= grant.expires());
        sessions.values().removeIf(session -> now >= session.expires || now - session.lastAccess >= IDLE_TTL);
    }

    private static <T> void remember(Map<String, T> entries, String key, T entry) {
        if (entries.size() >= MAX_ENTRIES) entries.remove(entries.keySet().iterator().next());
        entries.put(key, entry);
    }

    private static boolean allows(Scope scope, Requirement requirement) {
        if (scope == Scope.LOCAL_MANAGE) return true;
        return switch (scope) {
            case LAN_MANAGE -> requirement == Requirement.MANAGE || requirement == Requirement.LOCAL;
            case LOCAL_DEBUG -> requirement == Requirement.DEBUG;
            default -> false;
        };
    }

    private static boolean isManagement(Scope scope) {
        return scope == Scope.LOCAL_MANAGE || scope == Scope.LAN_MANAGE;
    }

    private static boolean requiresLoopback(Scope scope) {
        return scope == Scope.LOCAL_MANAGE || scope == Scope.LOCAL_DEBUG;
    }

    private static boolean isLoopback(String peer) {
        return "127.0.0.1".equals(peer) || "::1".equals(peer) || "0:0:0:0:0:0:0:1".equals(peer);
    }

    private static String authority(IHTTPSession request) {
        return request.getHeaders().getOrDefault("host", "").toLowerCase(Locale.ROOT);
    }

    private static boolean originAllowed(IHTTPSession request, String authority, boolean required) {
        Map<String, String> headers = request.getHeaders();
        String site = headers.get("sec-fetch-site");
        if ("cross-site".equals(site) || "same-site".equals(site) || authority.isEmpty()) return false;
        String expected = "http://" + authority;
        String origin = headers.get("origin");
        if (origin != null) return expected.equalsIgnoreCase(origin);
        String referer = headers.get("referer");
        if (referer == null) return !required;
        try {
            URI uri = URI.create(referer);
            return "http".equalsIgnoreCase(uri.getScheme()) && authority.equalsIgnoreCase(uri.getRawAuthority());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String cookie(Scope scope) {
        return scope == Scope.LOCAL_DEBUG ? DEBUG_COOKIE : MANAGE_COOKIE;
    }

    private static String cookiePath(Scope scope) {
        return scope == Scope.LOCAL_DEBUG ? "/debug" : "/";
    }

    private static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private record Grant(Scope scope, String authority, long expires) {}

    private static final class Session {
        private final Scope scope;
        private final String authority;
        private final String peer;
        private final long expires;
        private long lastAccess;

        private Session(Scope scope, String authority, String peer, long expires, long lastAccess) {
            this.scope = scope;
            this.authority = authority;
            this.peer = peer;
            this.expires = expires;
            this.lastAccess = lastAccess;
        }
    }
}
