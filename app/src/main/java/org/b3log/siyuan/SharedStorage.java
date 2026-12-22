package org.b3log.siyuan;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;

/**
 * 只读访问 Android 共享存储（如下载目录）下的文件，路径限定在共享存储根目录内。
 */
final class SharedStorage {
    static final int DEFAULT_CHUNK_BYTES = 1024 * 1024;
    static final int MAX_CHUNK_BYTES = 2 * 1024 * 1024;
    static final int MAX_LIST_ENTRIES = 2000;
    private static final String BLOCKED_TOP_LEVEL = "Android";

    private SharedStorage() {
    }

    static JSONObject list(final File root, final String path) throws IOException {
        return list(root, path, MAX_LIST_ENTRIES);
    }

    static JSONObject list(final File root, final String path, final int maxEntries) throws IOException {
        try {
            return listEntries(root, path, maxEntries);
        } catch (final JSONException e) {
            throw new IOException("Cannot encode directory listing", e);
        }
    }

    private static JSONObject listEntries(final File root, final String path, final int maxEntries) throws IOException, JSONException {
        final File dir = resolve(root, path);
        if (!dir.exists()) {
            throw new IOException("Path does not exist");
        }
        if (!dir.isDirectory()) {
            throw new IOException("Path is not a directory");
        }
        final File[] children = dir.listFiles();
        if (null == children) {
            throw new IOException("Cannot list directory");
        }
        Arrays.sort(children, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        final JSONArray entries = new JSONArray();
        boolean truncated = false;
        for (final File child : children) {
            if (entries.length() >= maxEntries) {
                truncated = true;
                break;
            }
            final JSONObject entry = new JSONObject();
            entry.put("name", child.getName());
            entry.put("isDir", child.isDirectory());
            entry.put("size", child.isFile() ? child.length() : 0L);
            entry.put("updated", child.lastModified() / 1000L);
            entries.put(entry);
        }
        final JSONObject result = new JSONObject();
        result.put("path", dir.getAbsolutePath());
        result.put("entries", entries);
        result.put("truncated", truncated);
        return result;
    }

    static JSONObject read(final File root, final String path, final String offsetArg, final String maxBytesArg) throws IOException {
        try {
            return readChunk(root, path, offsetArg, maxBytesArg);
        } catch (final JSONException e) {
            throw new IOException("Cannot encode file chunk", e);
        }
    }

    private static JSONObject readChunk(final File root, final String path, final String offsetArg, final String maxBytesArg) throws IOException, JSONException {
        final File file = resolve(root, path);
        if (!file.exists()) {
            throw new IOException("File does not exist");
        }
        if (file.isDirectory()) {
            throw new IOException("Path is a directory");
        }
        if (!file.isFile()) {
            throw new IOException("Path is not a regular file");
        }
        final long offset = parseOffset(offsetArg);
        final int maxBytes = parseMaxBytes(maxBytesArg);
        final long size = file.length();
        if (offset > size) {
            throw new IOException("Offset is beyond end of file");
        }
        final int length = (int) Math.min(maxBytes, size - offset);
        final byte[] buffer = new byte[length];
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(offset);
            int total = 0;
            while (total < length) {
                final int read = raf.read(buffer, total, length - total);
                if (read < 0) {
                    break;
                }
                total += read;
            }
            if (total != length) {
                throw new IOException("Unexpected end of file");
            }
        }
        final JSONObject result = new JSONObject();
        result.put("path", file.getAbsolutePath());
        result.put("size", size);
        result.put("offset", offset);
        result.put("length", length);
        result.put("eof", offset + length >= size);
        result.put("base64", Base64.getEncoder().encodeToString(buffer));
        return result;
    }

    static File resolve(final File root, final String path) throws IOException {
        if (null == root) {
            throw new IOException("Shared storage is unavailable");
        }
        final File canonicalRoot = root.getCanonicalFile();
        final String rawPath = null == path ? "" : path;
        if (rawPath.indexOf('\0') >= 0) {
            throw new IOException("Invalid path");
        }
        final String requested = rawPath.trim();
        final File candidate;
        if (requested.isEmpty()) {
            candidate = canonicalRoot;
        } else {
            File target = new File(requested);
            if (!target.isAbsolute()) {
                target = new File(canonicalRoot, requested);
            }
            candidate = target.getCanonicalFile();
        }
        if (!contains(canonicalRoot, candidate)) {
            throw new IOException("Path is outside shared storage");
        }
        final Path relative = canonicalRoot.toPath().relativize(candidate.toPath());
        if (relative.getNameCount() > 0 && BLOCKED_TOP_LEVEL.equalsIgnoreCase(relative.getName(0).toString())) {
            // Android/data、Android/obb 等目录对应用私有且受系统限制，不通过该接口开放
            throw new IOException("Path is not accessible");
        }
        return candidate;
    }

    private static boolean contains(final File root, final File target) {
        if (root.equals(target)) {
            return true;
        }
        return target.getPath().startsWith(root.getPath() + File.separator);
    }

    private static long parseOffset(final String value) throws IOException {
        if (null == value || value.trim().isEmpty()) {
            return 0L;
        }
        try {
            final long offset = Long.parseLong(value.trim());
            if (offset < 0) {
                throw new IOException("Invalid offset");
            }
            return offset;
        } catch (final NumberFormatException e) {
            throw new IOException("Invalid offset");
        }
    }

    private static int parseMaxBytes(final String value) throws IOException {
        if (null == value || value.trim().isEmpty()) {
            return DEFAULT_CHUNK_BYTES;
        }
        try {
            final long maxBytes = Long.parseLong(value.trim());
            if (maxBytes <= 0) {
                throw new IOException("Invalid maxBytes");
            }
            return (int) Math.min(maxBytes, MAX_CHUNK_BYTES);
        } catch (final NumberFormatException e) {
            throw new IOException("Invalid maxBytes");
        }
    }

    static String describeError(final Exception error) {
        final String message = error.getMessage();
        if (null == message || message.trim().isEmpty()) {
            return error.getClass().getSimpleName();
        }
        return message;
    }
}
