package com.fongmi.android.tv.server.process;

import static fi.iki.elonen.NanoHTTPD.MIME_PLAINTEXT;
import static fi.iki.elonen.NanoHTTPD.getMimeTypeForFile;
import static fi.iki.elonen.NanoHTTPD.newFixedLengthResponse;

import com.fongmi.android.tv.server.Nano;
import com.fongmi.android.tv.server.impl.Process;
import com.fongmi.android.tv.utils.Formatters;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.utils.Path;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.zip.CRC32;
import java.util.zip.ZipException;

import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;
import fi.iki.elonen.NanoHTTPD.Response.Status;

public class Local implements Process {

    private final Supplier<File> root;
    private final Supplier<File> cache;

    public Local() {
        this(Path::root, Path::cache);
    }

    Local(Supplier<File> root, Supplier<File> cache) {
        this.root = root;
        this.cache = cache;
    }

    @Override
    public boolean isRequest(IHTTPSession session, String url) {
        return isFileRequest(url) || switch (url) {
            case "/upload", "/newFolder", "/delFolder", "/delFile" -> true;
            default -> false;
        };
    }

    @Override
    public Response doResponse(IHTTPSession session, String url, Map<String, String> files) {
        try {
            LocalFiles storage = new LocalFiles(root.get());
            Map<String, String> params = session.getParms();
            if (isFileRequest(url)) {
                File file;
                synchronized (LocalFiles.FILE_OPEN_LOCK) {
                    file = storage.resolve(url.substring(5));
                    if (file.isFile()) return getFile(session.getHeaders(), params, file, getMimeTypeForFile(url));
                    if (!file.isDirectory()) return Nano.error(Status.NOT_FOUND, "File not found");
                }
                return getFolder(file, storage.root());
            }
            String path = params.get("path");
            switch (url) {
                case "/upload" -> storage.upload(path, cache.get(), params, files);
                case "/newFolder" -> storage.newFolder(path, params.get("name"));
                case "/delFolder", "/delFile" -> storage.delete(path, url.equals("/delFolder"));
                default -> {
                    return Nano.error(Status.NOT_FOUND, "File operation not found");
                }
            }
            return Nano.ok();
        } catch (LocalFiles.RollbackException e) {
            SpiderDebug.log("server", "File upload rollback incomplete: %s", e.getCause());
            return Nano.error("File operation failed and could not be fully rolled back");
        } catch (IllegalArgumentException | ZipException e) {
            return Nano.error(Status.BAD_REQUEST, e.getMessage());
        } catch (FileAlreadyExistsException e) {
            return Nano.error(Status.CONFLICT, "File conflicts with an existing entry");
        } catch (NoSuchFileException e) {
            return Nano.error(Status.NOT_FOUND, "File or directory not found");
        } catch (IOException e) {
            return Nano.error("File operation failed");
        }
    }

    private boolean isFileRequest(String url) {
        return url.equals("/file") || url.startsWith("/file/");
    }

    private Response getFile(Map<String, String> headers, Map<String, String> params, File file, String mime) throws IOException {
        Response response = getFile(headers, file, mime);
        if (isDownload(params)) addDownloadHeader(response, file.getName());
        return response;
    }

    private Response getFolder(File dir, File rootDir) {
        String rootPath = rootDir.getAbsolutePath();
        JsonArray files = new JsonArray();
        for (File file : Path.list(dir)) {
            if (!LocalFiles.visible(file)) continue;
            JsonObject obj = new JsonObject();
            obj.addProperty("name", file.getName());
            obj.addProperty("path", relativeTo(file, rootPath));
            obj.addProperty("time", Formatters.LOCAL_DATETIME.format(Instant.ofEpochMilli(file.lastModified()).atZone(ZoneId.systemDefault())));
            obj.addProperty("dir", file.isDirectory() ? 1 : 0);
            obj.addProperty("size", file.isDirectory() ? 0 : file.length());
            files.add(obj);
        }
        JsonObject info = new JsonObject();
        info.addProperty("parent", parentOf(dir, rootDir, rootPath));
        info.add("files", files);
        return Nano.ok(info.toString());
    }

    private Response getFile(Map<String, String> headers, File file, String mime) throws IOException {
        long fileLen = file.length();
        String etag = etag(file, fileLen);
        String ifNoneMatch = headers.get("if-none-match");
        if (ifNoneMatch != null && (ifNoneMatch.equals("*") || ifNoneMatch.equals(etag))) {
            return newFixedLengthResponse(Status.NOT_MODIFIED, mime, "");
        }
        HttpRange range = HttpRange.from(fileLen, headers, etag);
        if (!range.valid()) return createRangeNotSatisfiableResponse(fileLen);
        SeekableByteChannel channel = Files.newByteChannel(file.toPath(), Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
        try {
            channel.position(range.start);
        } catch (IOException e) {
            channel.close();
            throw e;
        }
        InputStream input = Channels.newInputStream(channel);
        Response res;
        if (range.isPartial(fileLen)) {
            res = newFixedLengthResponse(Status.PARTIAL_CONTENT, mime, input, range.length);
            res.addHeader("Content-Range", "bytes " + range.start + "-" + range.end + "/" + fileLen);
        } else {
            res = newFixedLengthResponse(Status.OK, mime, input, range.length);
        }
        res.addHeader("Content-Length", String.valueOf(range.length));
        res.addHeader("Accept-Ranges", "bytes");
        res.addHeader("ETag", etag);
        return res;
    }

    private boolean isDownload(Map<String, String> params) {
        String value = params.get("download");
        return "1".equals(value) || "true".equalsIgnoreCase(value);
    }

    private void addDownloadHeader(Response response, String name) {
        String fallback = name.replaceAll("[\\\\\"\\r\\n]", "_");
        String encoded;
        try {
            encoded = URLEncoder.encode(name, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (Exception e) {
            encoded = fallback;
        }
        response.addHeader("Content-Disposition", "attachment; filename=\"" + fallback + "\"; filename*=UTF-8''" + encoded);
        response.addHeader("X-Content-Type-Options", "nosniff");
    }

    private String etag(File file, long fileLen) {
        CRC32 crc = new CRC32();
        crc.update((file.getAbsolutePath() + file.lastModified() + fileLen).getBytes());
        return Long.toHexString(crc.getValue());
    }

    private Response createRangeNotSatisfiableResponse(long fileLen) {
        Response res = newFixedLengthResponse(Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "");
        res.addHeader("Content-Range", "bytes */" + fileLen);
        return res;
    }

    private static String relativeTo(File file, String rootPath) {
        String path = file.getAbsolutePath();
        return path.startsWith(rootPath) ? path.substring(rootPath.length()) : path;
    }

    private static String parentOf(File dir, File rootDir, String rootPath) {
        if (dir.equals(rootDir)) return ".";
        File parent = dir.getParentFile();
        if (parent == null || parent.equals(rootDir)) return "";
        return relativeTo(parent, rootPath);
    }

    private record HttpRange(long start, long end, long length, boolean valid) {

        public boolean isPartial(long total) {
            return length < total;
        }

        public static HttpRange invalid() {
            return new HttpRange(0, 0, 0, false);
        }

        public static HttpRange from(long fileLen, Map<String, String> headers, String etag) {
            long start = 0;
            long end = fileLen - 1;
            String rangeHeader = headers.get("range");
            String ifRange = headers.get("if-range");
            if (ifRange != null && !ifRange.equals(etag)) rangeHeader = null;
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                try {
                    String[] parts = rangeHeader.substring(6).split("-", 2);
                    if (!parts[0].isEmpty()) start = Long.parseLong(parts[0]);
                    if (parts.length > 1 && !parts[1].isEmpty()) end = Long.parseLong(parts[1]);
                    if (start >= fileLen || start > end) return invalid();
                } catch (NumberFormatException e) {
                    return invalid();
                }
            }
            if (end >= fileLen) end = fileLen - 1;
            return new HttpRange(start, end, end - start + 1, true);
        }
    }
}
