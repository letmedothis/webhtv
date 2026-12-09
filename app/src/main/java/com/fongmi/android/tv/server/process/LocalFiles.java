package com.fongmi.android.tv.server.process;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

import com.github.catvod.crawler.SpiderDebug;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

final class LocalFiles {

    // Keep file opens and atomic replacements consistent without blocking reads during uploads.
    static final Object FILE_OPEN_LOCK = new Object();
    private static final Object MUTATION_LOCK = new Object();
    private static final String TEMP_PREFIX = ".webhtv-upload-";
    private final Path root;

    LocalFiles(File root) throws IOException {
        this.root = root.getCanonicalFile().toPath();
    }

    File root() {
        return root.toFile();
    }

    File resolve(String path) throws IOException {
        if (path == null) throw new IllegalArgumentException("Missing path");
        Path file = root.resolve(relative(path.startsWith("/") ? path.substring(1) : path));
        checkPath(file);
        return file.toFile();
    }

    static boolean visible(File file) {
        return !isTemporary(file.getName()) && !Files.isSymbolicLink(file.toPath());
    }

    void newFolder(String path, String name) throws IOException {
        Path leaf = fileName(name);
        synchronized (MUTATION_LOCK) {
            Path target = resolve(path).toPath().resolve(leaf);
            checkPath(target);
            if (!Files.isDirectory(target, NOFOLLOW_LINKS)) Files.createDirectory(target);
        }
    }

    void delete(String path, boolean directory) throws IOException {
        synchronized (MUTATION_LOCK) {
            Path target = resolve(path).toPath();
            if (target.equals(root)) throw new IllegalArgumentException("Cannot delete the storage root");
            BasicFileAttributes attributes = attributes(target);
            if (attributes == null) return;
            if (directory != attributes.isDirectory() || (!directory && !attributes.isRegularFile())) {
                throw new IllegalArgumentException("Wrong file type for deletion");
            }
            deleteTree(target);
        }
    }

    void upload(String path, File cache, Map<String, String> parameters, Map<String, String> uploads) throws IOException {
        if (uploads.isEmpty()) throw new IllegalArgumentException("Missing upload files");
        synchronized (MUTATION_LOCK) {
            requireDirectory(resolve(path).toPath());
        }
        Path staging = Files.createTempDirectory(cache.toPath(), "webhtv-upload-");
        try {
            Map<Path, Entry> entries = new LinkedHashMap<>();
            for (Map.Entry<String, String> upload : uploads.entrySet()) {
                String name = parameters.get(upload.getKey());
                Path relative = fileName(name);
                File source = new File(upload.getValue());
                if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                    extractZip(source, staging, entries);
                } else {
                    addEntry(entries, relative, new Entry(source.toPath()));
                }
            }
            synchronized (MUTATION_LOCK) {
                Path destination = resolve(path).toPath();
                requireDirectory(destination);
                install(destination, entries);
            }
        } finally {
            discard(staging);
        }
    }

    private void install(Path destination, Map<Path, Entry> entries) throws IOException {
        Map<Path, BasicFileAttributes> existing = new LinkedHashMap<>();
        for (Map.Entry<Path, Entry> entry : entries.entrySet()) {
            Path target = destination.resolve(entry.getKey());
            BasicFileAttributes before = checkPath(target);
            if (before != null && (entry.getValue().isDirectory() ? !before.isDirectory() : !before.isRegularFile())) {
                throw new FileAlreadyExistsException("File type conflicts with an upload entry");
            }
            existing.put(target, before);
        }

        List<Path> directories = new ArrayList<>();
        List<Replacement> replacements = new ArrayList<>();
        try {
            for (Map.Entry<Path, Entry> entry : entries.entrySet()) {
                Path target = destination.resolve(entry.getKey());
                BasicFileAttributes before = existing.get(target);
                if (entry.getValue().isDirectory()) {
                    if (before == null) {
                        checkPath(target);
                        Files.createDirectory(target);
                        directories.add(target);
                    } else {
                        requireDirectory(target);
                    }
                } else {
                    installFile(target, entry.getValue().source(), before, replacements);
                }
            }
        } catch (IOException | RuntimeException failure) {
            if (!rollback(replacements, directories, failure)) throw new RollbackException(failure);
            throw failure;
        }
        for (Replacement replacement : replacements) {
            if (replacement.backup != null) discard(replacement.backup);
        }
    }

    private void installFile(Path target, Path source, BasicFileAttributes before, List<Replacement> replacements) throws IOException {
        requireDirectory(target.getParent());
        Path incoming = Files.createTempFile(target.getParent(), TEMP_PREFIX, ".tmp");
        try {
            copyFile(source, incoming);
            BasicFileAttributes current = checkPath(target);
            if (!sameFileState(before, current)) throw new FileAlreadyExistsException("Upload target changed");
            Replacement replacement = new Replacement(target);
            replacements.add(replacement);
            if (current != null) {
                Path backup = Files.createTempFile(target.getParent(), TEMP_PREFIX, ".bak");
                try {
                    copyFile(target, backup);
                    Files.setLastModifiedTime(backup, current.lastModifiedTime());
                } catch (IOException failure) {
                    discard(backup);
                    throw failure;
                }
                replacement.backup = backup;
            }
            synchronized (FILE_OPEN_LOCK) {
                if (!sameFileState(before, checkPath(target))) throw new FileAlreadyExistsException("Upload target changed");
                Files.move(incoming, target, ATOMIC_MOVE, REPLACE_EXISTING);
                replacement.installed = true;
            }
        } finally {
            discard(incoming);
        }
    }

    private static void copyFile(Path source, Path destination) throws IOException {
        try (InputStream input = Files.newInputStream(source, NOFOLLOW_LINKS);
             OutputStream output = Files.newOutputStream(destination, WRITE, NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
    }

    private boolean rollback(List<Replacement> replacements, List<Path> directories, Throwable failure) {
        boolean complete = true;
        for (int i = replacements.size() - 1; i >= 0; i--) {
            Replacement replacement = replacements.get(i);
            if (!replacement.installed) {
                if (replacement.backup != null) discard(replacement.backup);
                continue;
            }
            try {
                synchronized (FILE_OPEN_LOCK) {
                    checkPath(replacement.target);
                    if (replacement.backup != null) {
                        Files.move(replacement.backup, replacement.target, ATOMIC_MOVE, REPLACE_EXISTING);
                    } else {
                        Files.deleteIfExists(replacement.target);
                    }
                }
            } catch (IOException | RuntimeException restoreFailure) {
                complete = false;
                failure.addSuppressed(restoreFailure);
            }
        }
        for (int i = directories.size() - 1; i >= 0; i--) {
            try {
                Path directory = directories.get(i);
                checkPath(directory);
                Files.deleteIfExists(directory);
            } catch (IOException | RuntimeException restoreFailure) {
                complete = false;
                failure.addSuppressed(restoreFailure);
            }
        }
        return complete;
    }

    private void requireDirectory(Path directory) throws IOException {
        BasicFileAttributes attributes = checkPath(directory);
        if (attributes == null || !attributes.isDirectory()) {
            throw new NoSuchFileException("Directory not found");
        }
    }

    private BasicFileAttributes checkPath(Path file) throws IOException {
        BasicFileAttributes result = attributes(root);
        if (result == null || !result.isDirectory()) throw new NoSuchFileException("Storage root unavailable");
        if (!file.startsWith(root)) throw new IllegalArgumentException("Path outside the storage root");
        Path current = root;
        if (file.equals(root)) return result;
        for (Path part : root.relativize(file)) {
            if (result != null && !result.isDirectory()) throw new IllegalArgumentException("Parent is not a directory");
            current = current.resolve(part);
            result = attributes(current);
            if (result == null) return null;
            if (result.isSymbolicLink()) throw new IllegalArgumentException("Symbolic links are not allowed");
        }
        return result;
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    private static boolean sameFileState(BasicFileAttributes before, BasicFileAttributes current) {
        if (before == null || current == null) return before == current;
        return current.isRegularFile() && before.size() == current.size()
                && before.lastModifiedTime().equals(current.lastModifiedTime())
                && Objects.equals(before.fileKey(), current.fileKey());
    }

    private static Path fileName(String name) {
        if (name == null || name.contains("/")) throw new IllegalArgumentException("Invalid file name");
        Path relative = relative(name);
        if (relative.toString().isEmpty()) throw new IllegalArgumentException("Invalid file name");
        return relative;
    }

    private static Path relative(String name) {
        if (name.startsWith("/") || name.contains("\\") || name.indexOf(0) >= 0) {
            throw new IllegalArgumentException("Invalid path");
        }
        Path path = new File("").toPath();
        for (String part : name.split("/")) {
            if (part.equals("..") || isTemporary(part)) throw new IllegalArgumentException("Invalid path component");
            if (!part.isEmpty() && !part.equals(".")) path = path.resolve(part);
        }
        return path;
    }

    private static boolean isTemporary(String name) {
        return name.regionMatches(true, 0, TEMP_PREFIX, 0, TEMP_PREFIX.length());
    }

    private static void addEntry(Map<Path, Entry> entries, Path path, Entry entry) throws IOException {
        List<Path> parents = new ArrayList<>();
        for (Path parent = path.getParent(); parent != null; parent = parent.getParent()) {
            Entry current = entries.get(parent);
            if (current != null) {
                if (!current.isDirectory()) throw new FileAlreadyExistsException("Conflicting entries in upload");
                break;
            }
            parents.add(parent);
        }
        for (int i = parents.size() - 1; i >= 0; i--) entries.put(parents.get(i), Entry.DIRECTORY);
        Entry current = entries.putIfAbsent(path, entry);
        if (current != null && (!current.isDirectory() || !entry.isDirectory())) {
            throw new FileAlreadyExistsException("Conflicting entries in upload");
        }
    }

    private static void discard(Path path) {
        try {
            deleteTree(path);
        } catch (NoSuchFileException ignored) {
            // A published temporary file has already been moved.
        } catch (IOException e) {
            SpiderDebug.log("server", "Could not clean up file operation staging: %s", e.getClass().getSimpleName());
        }
    }

    private static void extractZip(File source, Path staging, Map<Path, Entry> entries) throws IOException {
        try (ZipFile zip = new ZipFile(source)) {
            var items = zip.entries();
            while (items.hasMoreElements()) {
                var item = items.nextElement();
                Path path = relative(item.getName());
                if (path.toString().isEmpty()) {
                    if (item.isDirectory()) continue;
                    throw new ZipException("Archive entry is missing a file name");
                }
                if (item.isDirectory()) {
                    addEntry(entries, path, Entry.DIRECTORY);
                } else {
                    Path extracted = Files.createTempFile(staging, "entry-", ".tmp");
                    addEntry(entries, path, new Entry(extracted));
                    try (var input = new CheckedInputStream(zip.getInputStream(item), new CRC32())) {
                        long size = Files.copy(input, extracted, REPLACE_EXISTING);
                        if (size != item.getSize() || input.getChecksum().getValue() != item.getCrc()) {
                            throw new ZipException("Archive entry failed integrity check");
                        }
                    }
                }
            }
        }
    }

    private static void deleteTree(Path path) throws IOException {
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private record Entry(Path source) {
        private static final Entry DIRECTORY = new Entry(null);

        boolean isDirectory() {
            return source == null;
        }
    }

    private static final class Replacement {
        private final Path target;
        private Path backup;
        private boolean installed;

        private Replacement(Path target) {
            this.target = target;
        }
    }

    static final class RollbackException extends IOException {
        RollbackException(Throwable cause) {
            super(cause);
        }
    }
}
