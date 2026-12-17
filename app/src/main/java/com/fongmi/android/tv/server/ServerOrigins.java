package com.fongmi.android.tv.server;

import com.github.catvod.Proxy;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;

/**
 * CORS policy for public device APIs: only the device's own web origins may read
 * responses cross-origin, and credentials are never granted to third-party pages.
 */
public final class ServerOrigins {

    private static volatile Set<String> cachedHosts = Collections.emptySet();

    private ServerOrigins() {
    }

    public static Response cors(Response response, IHTTPSession session, String methods) {
        String origin = session.getHeaders().get("origin");
        if (isSelf(origin)) {
            response.addHeader("Access-Control-Allow-Origin", origin);
            response.addHeader("Access-Control-Allow-Credentials", "true");
        }
        response.addHeader("Access-Control-Allow-Methods", methods);
        response.addHeader("Access-Control-Allow-Headers", "*");
        response.addHeader("Access-Control-Expose-Headers", "*");
        response.addHeader("Access-Control-Max-Age", "86400");
        response.addHeader("Cache-Control", "no-store");
        return response;
    }

    public static boolean isSelf(String origin) {
        String port = port();
        if (empty(origin) || empty(port)) return false;
        String host = normalizeHost(host(origin));
        if (empty(host)) return false;
        Set<String> hosts = cachedHosts;
        if (!hosts.contains(host)) {
            hosts = computeSelfHosts();
            cachedHosts = hosts;
        }
        return isSelf(origin, port, hosts);
    }

    static boolean isSelf(String origin, String port, Set<String> hosts) {
        if (empty(origin) || empty(port) || hosts == null || hosts.isEmpty()) return false;
        try {
            URI uri = new URI(origin.trim());
            if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) return false;
            if (uri.getRawUserInfo() != null) return false;
            String originPort = uri.getPort() < 0 ? "80" : String.valueOf(uri.getPort());
            return port.equals(originPort) && hosts.contains(normalizeHost(uri.getHost()));
        } catch (Exception e) {
            return false;
        }
    }

    static String host(String origin) {
        if (empty(origin)) return "";
        try {
            URI uri = new URI(origin.trim());
            return uri.getHost();
        } catch (Exception e) {
            return "";
        }
    }

    static String normalizeHost(String host) {
        String value = host == null ? "" : host.toLowerCase(Locale.ROOT);
        return value.startsWith("[") && value.endsWith("]") ? value.substring(1, value.length() - 1) : value;
    }

    static Set<String> computeSelfHosts() {
        Set<String> hosts = new HashSet<>();
        hosts.add("127.0.0.1");
        hosts.add("localhost");
        hosts.add("::1");
        hosts.add("0:0:0:0:0:0:0:1");
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                Enumeration<InetAddress> addresses = interfaces.nextElement().getInetAddresses();
                while (addresses.hasMoreElements()) hosts.add(normalizeHost(addresses.nextElement().getHostAddress()));
            }
        } catch (Throwable ignored) {
        }
        return hosts;
    }

    private static String port() {
        try {
            int value = Proxy.getPort();
            return value <= 0 ? "" : String.valueOf(value);
        } catch (Throwable e) {
            return "";
        }
    }

    private static boolean empty(String value) {
        return value == null || value.isEmpty();
    }
}
