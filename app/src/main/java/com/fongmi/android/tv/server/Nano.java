package com.fongmi.android.tv.server;

import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.bean.Device;
import com.fongmi.android.tv.server.impl.Process;
import com.fongmi.android.tv.server.process.Action;
import com.fongmi.android.tv.server.process.Cache;
import com.fongmi.android.tv.server.process.DebugLogs;
import com.fongmi.android.tv.server.process.DriveCheck;
import com.fongmi.android.tv.server.process.Local;
import com.fongmi.android.tv.server.process.M3u8;
import com.fongmi.android.tv.server.process.Manage;
import com.fongmi.android.tv.server.process.Media;
import com.fongmi.android.tv.server.process.Parse;
import com.fongmi.android.tv.server.process.PlaybackProgressApi;
import com.fongmi.android.tv.server.process.PlaybackRecordApi;
import com.fongmi.android.tv.server.process.Proxy;
import com.fongmi.android.tv.server.process.RemoteTrustSetup;
import com.fongmi.android.tv.server.process.WebResourceGateway;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Asset;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import fi.iki.elonen.NanoHTTPD;

public class Nano extends NanoHTTPD {

    private static final String INDEX = "index.html";
    private static final String AUTH_PAGE = "manage-access.html";

    private List<Process> process;
    private final ManageAccess access;

    public Nano(int port) {
        this(port, ManageAccess.get());
    }

    Nano(int port, ManageAccess access) {
        super(port);
        this.access = access;
        addProcess();
    }

    private void addProcess() {
        process = new ArrayList<>();
        process.add(new Action());
        process.add(new Cache());
        process.add(new DebugLogs());
        process.add(new DriveCheck());
        process.add(new Local());
        process.add(new M3u8());
        process.add(new Manage());
        process.add(new Media());
        process.add(new Parse());
        process.add(new PlaybackProgressApi());
        process.add(new PlaybackRecordApi());
        process.add(new Proxy());
        process.add(new RemoteTrustSetup());
        process.add(new WebResourceGateway());
    }

    public static Response ok() {
        return ok("OK");
    }

    public static Response ok(String text) {
        return newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, text);
    }

    public static Response error(String text) {
        return error(Response.Status.INTERNAL_ERROR, text);
    }

    public static Response error(Response.Status status, String text) {
        return newFixedLengthResponse(status, MIME_PLAINTEXT, text);
    }

    @Override
    public Response serve(IHTTPSession session) {
        String url = session.getUri().trim();
        if (ManageAccess.EXCHANGE_PATH.equals(url)) return exchange(session);

        boolean action = "/action".equals(url);
        ManageAccess.Requirement requirement = action ? ManageAccess.Requirement.LOCAL : ManageAccess.requirement(url);
        Response.Status denied = access.denied(session, requirement);
        if (denied != null && requirement == ManageAccess.Requirement.LOCAL) {
            boolean legacy = ManageAccess.legacyDeviceRequest(session) && legacyAllowed(url, session.getMethod());
            if (legacy || PeerTokens.authorized(session)) denied = null;
        }
        if (denied != null && !(action && mayParsePlaybackAction(session))) {
            if (denied == Response.Status.UNAUTHORIZED && session.getMethod() == Method.GET && isManagementPage(url)) {
                return privateResponse(getAssets(AUTH_PAGE));
            }
            return reject(denied);
        }
        Map<String, String> files = new HashMap<>();
        if (session.getMethod() == Method.POST && shouldParseBody(url)) parse(session, files);
        if (denied != null && !ManageAccess.playbackAction(session.getParms().get("do"))) return reject(denied);
        if (requirement != ManageAccess.Requirement.DEBUG) {
            SpiderDebug.log("server", "%s %s params=%s", session.getMethod(), url, session.getParms());
        }
        if (url.startsWith("/tvbus")) return ok(LiveConfig.getResp());
        if (url.startsWith("/device")) return ok(Device.get().toString());
        for (Process handler : process) {
            if (handler.isRequest(session, url)) {
                Response response = handler.doResponse(session, url, files);
                return requirement == ManageAccess.Requirement.PUBLIC ? response : privateResponse(response);
            }
        }
        Response response = getAssets(url.substring(1));
        return requirement == ManageAccess.Requirement.PUBLIC ? response : privateResponse(response);
    }

    /**
     * Legacy exemption whitelist for requests without browser fetch metadata:
     * device-to-device actions (sync, APK push, playback, file open) and read-only
     * local file access. Everything else now requires a session or pairing token.
     */
    static boolean legacyAllowed(String url, Method method) {
        if ("/action".equals(url)) return true;
        return method == Method.GET && url.startsWith("/file");
    }

    private boolean mayParsePlaybackAction(IHTTPSession session) {
        if (!ManageAccess.playbackOriginAllowed(session)) return false;
        if (session.getMethod() == Method.POST) return ManageAccess.playbackForm(session);
        return session.getMethod() == Method.GET && ManageAccess.playbackAction(session.getParms().get("do"));
    }

    private boolean isManagementPage(String url) {
        return "/m".equals(url) || "/manage.html".equals(url) || "/debug/logs".equals(url);
    }

    private Response exchange(IHTTPSession session) {
        if (session.getMethod() != Method.POST) return reject(Response.Status.METHOD_NOT_ALLOWED);
        String cookie = access.exchange(session);
        if (cookie == null) return reject(Response.Status.FORBIDDEN);
        Response response = newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "");
        response.addHeader("Set-Cookie", cookie);
        return privateResponse(response);
    }

    private Response reject(Response.Status status) {
        String message = status == Response.Status.UNAUTHORIZED ? "Open management from the app again."
                : status == Response.Status.FORBIDDEN ? "This operation requires an authorized local session."
                : "Unsupported management request.";
        return privateResponse(error(status, message));
    }

    private Response privateResponse(Response response) {
        response.addHeader("Cache-Control", "no-store");
        response.addHeader("Referrer-Policy", "same-origin");
        response.addHeader("X-Frame-Options", "DENY");
        response.addHeader("X-Content-Type-Options", "nosniff");
        return response;
    }

    private boolean shouldParseBody(String url) {
        return !"/api/playback/progress".equals(url)
                && !"/api/playback/progress/batch".equals(url)
                && !"/api/playback/progress/delete".equals(url)
                && !"/playback/progress".equals(url)
                && !"/playback/progress/batch".equals(url)
                && !"/playback/progress/delete".equals(url);
    }

    private void parse(IHTTPSession session, Map<String, String> files) {
        try {
            String ct = session.getHeaders().get("content-type");
            if (ct != null) session.getHeaders().put("content-type", ct.replace("multipart/form-data", "multipart/form-data; charset=utf-8"));
            session.parseBody(files);
        } catch (Exception ignored) {
        }
    }

    private Response getAssets(String path) {
        try {
            if (path.isEmpty()) path = INDEX;
            if ("m".equals(path)) path = "manage.html";
            InputStream is = Asset.open(path);
            return newFixedLengthResponse(Response.Status.OK, getMimeTypeForFile(path), is, -1);
        } catch (Exception e) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_HTML, null, 0);
        }
    }
}
