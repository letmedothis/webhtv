package com.fongmi.android.tv.server.process;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;
import fi.iki.elonen.NanoHTTPD.Response.Status;

public class LocalFilesTest {

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private Path root;
    private Path cache;
    private Local local;

    @Before
    public void setUp() throws IOException {
        root = folder.newFolder("shared").toPath();
        cache = folder.newFolder("cache").toPath();
        local = new Local(root::toFile, cache::toFile);
    }

    @Test
    public void browsesRootAndServesMediaRanges() throws IOException {
        Files.writeString(root.resolve("剧 集.mp4"), "0123456789");
        try (Response listing = request("/file", Map.of(), Map.of(), Map.of())) {
            assertEquals(Status.OK, listing.getStatus());
            String body = new String(listing.getData().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(body.contains("/剧 集.mp4"));
            assertTrue(body.contains("\"parent\":\".\""));
        }
        try (Response media = request("/file/剧 集.mp4", Map.of("download", "1"), Map.of("range", "bytes=3-5"), Map.of())) {
            assertEquals(Status.PARTIAL_CONTENT, media.getStatus());
            assertEquals("bytes 3-5/10", media.getHeader("Content-Range"));
            assertEquals("bytes", media.getHeader("Accept-Ranges"));
            assertTrue(media.getHeader("Content-Disposition").contains("filename*=UTF-8''"));
            assertEquals("345", new String(media.getData().readNBytes(3), StandardCharsets.UTF_8));
        }
    }

    @Test
    public void createsUploadsAndDeletesWithinRoot() throws IOException {
        assertStatus(Status.OK, "/newFolder", Map.of("path", "", "name", "影视"), Map.of());
        Path media = Files.writeString(cache.resolve("upload"), "movie");
        Path zip = zip("aux.zip", Map.of("./subs/subtitle.srt", "subtitle", "empty/", ""));
        Map<String, String> parameters = Map.of("path", "/影视", "media", "剧 集.mp4", "archive", "aux.ZIP");
        assertStatus(Status.OK, "/upload", parameters, Map.of("media", media.toString(), "archive", zip.toString()));
        Path destination = root.resolve("影视");
        assertEquals("movie", Files.readString(destination.resolve("剧 集.mp4")));
        assertEquals("subtitle", Files.readString(destination.resolve("subs/subtitle.srt")));
        assertTrue(Files.isDirectory(destination.resolve("empty")));
        assertStatus(Status.OK, "/delFile", Map.of("path", "/影视/剧 集.mp4"), Map.of());
        assertFalse(Files.exists(destination.resolve("剧 集.mp4")));
        assertStatus(Status.OK, "/delFolder", Map.of("path", "/影视"), Map.of());
        assertFalse(Files.exists(destination));
    }

    @Test
    public void rejectsOutOfRootAndLinkedPathsAndKeepsLinkTarget() throws IOException {
        Path sibling = folder.newFolder("outside").toPath();
        Path outside = Files.writeString(sibling.resolve("keep.txt"), "keep");
        Path subfolder = Files.createDirectory(root.resolve("inside"));
        Files.createSymbolicLink(subfolder.resolve("linked"), sibling);
        assertStatus(Status.BAD_REQUEST, "/file/../outside/keep.txt", Map.of(), Map.of());
        assertStatus(Status.BAD_REQUEST, "/file/inside/linked/keep.txt", Map.of(), Map.of());
        assertStatus(Status.BAD_REQUEST, "/newFolder", Map.of("path", "/inside/linked", "name", "other"), Map.of());
        assertStatus(Status.BAD_REQUEST, "/delFolder", Map.of("path", "/"), Map.of());
        assertStatus(Status.OK, "/delFolder", Map.of("path", "inside"), Map.of());
        assertEquals("keep", Files.readString(outside));
        assertFalse(Files.exists(subfolder));
    }

    @Test
    public void rejectsInvalidArchivesAndBatchConflictsBeforePublishing() throws IOException {
        Path old = Files.writeString(root.resolve("copy.txt"), "original");
        Path replacement = Files.writeString(cache.resolve("upload"), "replacement");
        Path invalid = Files.writeString(cache.resolve("invalid"), "not an archive");
        Map<String, String> parameters = Map.of("path", "", "plain", "copy.txt", "archive", "contents.zip");
        assertStatus(Status.BAD_REQUEST, "/upload", parameters, uploads(replacement, invalid));
        assertEquals("original", Files.readString(old));
        Path absoluteEntry = zip("absolute-entry.zip", Map.of("/outside.txt", "sample"));
        assertStatus(Status.BAD_REQUEST, "/upload", parameters, uploads(replacement, absoluteEntry));
        assertEquals("original", Files.readString(old));
        Path conflicting = zip("conflicting.zip", Map.of("folder/inside.txt", "new", "copy.txt", "duplicate"));
        assertStatus(Status.CONFLICT, "/upload", parameters, uploads(replacement, conflicting));
        assertEquals("original", Files.readString(old));
        assertFalse(Files.exists(root.resolve("folder")));
    }

    @Test
    public void restoresOverwrittenFilesAndRemovesNewEntriesAfterWriteFailure() throws IOException {
        Path original = Files.writeString(root.resolve("keep.txt"), "original");
        Path archive = zip("update.zip", Map.of("created/part.txt", "new", "keep.txt", "updated"));
        Map<String, String> uploads = new LinkedHashMap<>();
        uploads.put("archive", archive.toString());
        uploads.put("removed", cache.resolve("missing-upload").toString());
        assertStatus(Status.NOT_FOUND, "/upload", Map.of("path", "", "archive", "update.zip", "removed", "last.txt"), uploads);
        assertEquals("original", Files.readString(original));
        try (var entries = Files.list(root)) {
            assertEquals(List.of(original), entries.toList());
        }
        try (var entries = Files.list(cache)) {
            assertEquals(List.of(archive), entries.toList());
        }
    }

    private Path zip(String name, Map<String, String> entries) throws IOException {
        Path path = cache.resolve(name);
        try (ZipOutputStream stream = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                stream.putNextEntry(new ZipEntry(entry.getKey()));
                stream.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                stream.closeEntry();
            }
        }
        return path;
    }

    private Map<String, String> uploads(Path plain, Path archive) {
        Map<String, String> uploads = new LinkedHashMap<>();
        uploads.put("plain", plain.toString());
        uploads.put("archive", archive.toString());
        return uploads;
    }

    private void assertStatus(Status status, String path, Map<String, String> params, Map<String, String> files) throws IOException {
        try (Response response = request(path, params, Map.of(), files)) {
            assertEquals(status, response.getStatus());
        }
    }

    private Response request(String path, Map<String, String> params, Map<String, String> headers, Map<String, String> files) {
        IHTTPSession session = (IHTTPSession) Proxy.newProxyInstance(IHTTPSession.class.getClassLoader(),
                new Class<?>[]{IHTTPSession.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getParms" -> params;
                    case "getHeaders" -> headers;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        assertTrue(local.isRequest(session, path));
        return local.doResponse(session, path, files);
    }
}
