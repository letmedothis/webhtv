package com.fongmi.android.tv.server;

import com.github.catvod.utils.Prefers;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import okhttp3.Request;

/**
 * Bearer capability pairing two WebHTV devices on one LAN. The token is exchanged
 * once through the remote trust setup scan flow and later authorizes forwarded
 * file-write requests between paired peers in place of a browser session.
 */
public final class PeerTokens {

    public static final String HEADER = "X-WebHTV-Peer";
    private static final String KEY_LOCAL = "peer_pair_token";
    private static final String KEY_PEERS = "peer_pair_tokens";

    private PeerTokens() {
    }

    /** This device's pairing token, created on first use. */
    public static String local() {
        String token = Prefers.getString(KEY_LOCAL);
        if (empty(token)) {
            token = generate();
            Prefers.put(KEY_LOCAL, token);
        }
        return token;
    }

    /** True when the request presents this device's own pairing token. */
    public static boolean authorized(IHTTPSession session) {
        return matches(session.getHeaders().get(HEADER.toLowerCase(Locale.ROOT)), local());
    }

    public static boolean matches(String presented, String local) {
        if (empty(presented) || empty(local)) return false;
        return MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), local.getBytes(StandardCharsets.UTF_8));
    }

    /** Attach this device's token for the target host, if the peers have been paired. */
    public static void attach(Request.Builder builder, String target) {
        String token = peer(host(target));
        if (!empty(token)) builder.header(HEADER, token);
    }

    /** Store the paired peer's token under the target address host. */
    public static void remember(String target, String token) {
        store(host(target), token);
    }

    /** Store the paired peer's token under its remote address literal. */
    public static void rememberPeerAddress(String address, String token) {
        store(empty(address) ? "" : address.toLowerCase(Locale.ROOT), token);
    }

    private static void store(String key, String token) {
        if (empty(key) || empty(token)) return;
        Map<String, String> peers = parse(Prefers.getString(KEY_PEERS));
        peers.put(key, token);
        Prefers.put(KEY_PEERS, serialize(peers));
    }

    private static String peer(String host) {
        return parse(Prefers.getString(KEY_PEERS)).get(host);
    }

    static String host(String target) {
        if (empty(target)) return "";
        try {
            URI uri = new URI(target.trim());
            String value = uri.getHost();
            return empty(value) ? "" : value.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }

    static Map<String, String> parse(String stored) {
        Map<String, String> peers = new LinkedHashMap<>();
        if (empty(stored)) return peers;
        for (String line : stored.split("\n")) {
            int split = line.indexOf(' ');
            if (split <= 0 || split == line.length() - 1) continue;
            peers.put(line.substring(0, split), line.substring(split + 1));
        }
        return peers;
    }

    static String serialize(Map<String, String> peers) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : peers.entrySet()) {
            if (entry.getKey().contains(" ") || entry.getKey().contains("\n")) continue;
            builder.append(entry.getKey()).append(' ').append(entry.getValue()).append('\n');
        }
        return builder.toString().trim();
    }

    private static boolean empty(String value) {
        return value == null || value.isEmpty();
    }

    private static String generate() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
