package org.b3log.siyuan;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;

public final class SharedStorageTest {
    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    private File root;
    private File download;

    @Before
    public void setUp() throws Exception {
        root = temporaryFolder.newFolder("shared");
        download = new File(root, "Download");
        assertTrue(download.mkdirs());
    }

    @Test
    public void listsRelativePathsSortedWithMetadata() throws Exception {
        write(new File(download, "b.txt"), "hello");
        assertTrue(new File(download, "a").mkdirs());

        final JSONObject result = SharedStorage.list(root, "Download");
        assertEquals(download.getCanonicalPath(), result.getString("path"));
        assertFalse(result.getBoolean("truncated"));
        final JSONArray entries = result.getJSONArray("entries");
        assertEquals(2, entries.length());
        assertEquals("a", entries.getJSONObject(0).getString("name"));
        assertTrue(entries.getJSONObject(0).getBoolean("isDir"));
        assertEquals("b.txt", entries.getJSONObject(1).getString("name"));
        assertFalse(entries.getJSONObject(1).getBoolean("isDir"));
        assertEquals(5L, entries.getJSONObject(1).getLong("size"));
    }

    @Test
    public void listsTheRootWhenPathIsEmpty() throws Exception {
        final JSONObject result = SharedStorage.list(root, "");
        assertEquals(root.getCanonicalPath(), result.getString("path"));
        assertEquals(1, result.getJSONArray("entries").length());
    }

    @Test
    public void listsAbsolutePathsInsideSharedStorage() throws Exception {
        write(new File(download, "a.txt"), "a");
        final JSONObject result = SharedStorage.list(root, download.getAbsolutePath());
        assertEquals(1, result.getJSONArray("entries").length());
    }

    @Test
    public void capsLargeDirectoryListings() throws Exception {
        for (int i = 0; i < 5; i++) {
            write(new File(download, String.format("f%04d.txt", i)), "");
        }
        final JSONObject result = SharedStorage.list(root, "Download", 3);
        assertEquals(3, result.getJSONArray("entries").length());
        assertTrue(result.getBoolean("truncated"));
    }

    @Test
    public void rejectsParentTraversalAndPathsOutsideSharedStorage() throws Exception {
        final File outside = temporaryFolder.newFolder("outside");
        final File outsideFile = new File(outside, "secret.txt");
        write(outsideFile, "secret");

        expectFailure(() -> SharedStorage.list(root, "../outside"));
        expectFailure(() -> SharedStorage.read(root, outsideFile.getAbsolutePath(), "", ""));
        expectFailure(() -> SharedStorage.read(root, "../outside/secret.txt", "", ""));
    }

    @Test
    public void rejectsAndroidPrivateDirectories() throws Exception {
        final File androidDir = new File(root, "Android");
        assertTrue(new File(androidDir, "data").mkdirs());
        write(new File(new File(androidDir, "data"), "secret.txt"), "secret");

        expectFailure(() -> SharedStorage.list(root, "Android"));
        expectFailure(() -> SharedStorage.read(root, "Android/data/secret.txt", "", ""));
        expectFailure(() -> SharedStorage.read(root, "android/data/secret.txt", "", ""));
    }

    @Test
    public void readsChunksWithOffsetAndEof() throws Exception {
        write(new File(download, "data.txt"), "0123456789");

        final JSONObject first = SharedStorage.read(root, "Download/data.txt", "", "4");
        assertEquals(10L, first.getLong("size"));
        assertEquals(0L, first.getLong("offset"));
        assertEquals(4, first.getInt("length"));
        assertFalse(first.getBoolean("eof"));
        assertEquals("MDEyMw==", first.getString("base64"));

        final JSONObject last = SharedStorage.read(root, "Download/data.txt", "8", "4");
        assertEquals(2, last.getInt("length"));
        assertTrue(last.getBoolean("eof"));
        assertEquals("ODk=", last.getString("base64"));

        final JSONObject empty = SharedStorage.read(root, "Download/data.txt", "10", "4");
        assertEquals(0, empty.getInt("length"));
        assertTrue(empty.getBoolean("eof"));
        assertEquals("", empty.getString("base64"));

        final JSONObject all = SharedStorage.read(root, "Download/data.txt", null, null);
        assertEquals(10, all.getInt("length"));
        assertTrue(all.getBoolean("eof"));
    }

    @Test
    public void rejectsInvalidReadRequests() throws Exception {
        write(new File(download, "data.txt"), "0123456789");

        expectFailure(() -> SharedStorage.read(root, "Download/data.txt", "-1", "4"));
        expectFailure(() -> SharedStorage.read(root, "Download/data.txt", "11", "4"));
        expectFailure(() -> SharedStorage.read(root, "Download/data.txt", "0", "0"));
        expectFailure(() -> SharedStorage.read(root, "Download/data.txt", "abc", "4"));
        expectFailure(() -> SharedStorage.read(root, "Download/data.txt", "0", "abc"));
        expectFailure(() -> SharedStorage.read(root, "Download", "", "4"));
        expectFailure(() -> SharedStorage.read(root, "Download/missing.txt", "", "4"));
        expectFailure(() -> SharedStorage.list(root, "Download/missing"));
        expectFailure(() -> SharedStorage.read(root, "Download/data.txt" + '\0', "", "4"));
    }

    @Test
    public void createsDirectoriesIdempotentlyAndRejectsFiles() throws Exception {
        final JSONObject result = SharedStorage.mkdir(root, "Download/new/nested");
        assertTrue(new File(download, "new/nested").isDirectory());
        assertEquals(new File(download, "new/nested").getCanonicalPath(), result.getString("path"));
        SharedStorage.mkdir(root, "Download/new/nested");

        write(new File(download, "file.txt"), "x");
        expectFailure(() -> SharedStorage.mkdir(root, "Download/file.txt"));
        expectFailure(() -> SharedStorage.mkdir(root, "../outside"));
    }

    @Test
    public void writesTruncatesAndSetsMtimeAcrossChunks() throws Exception {
        write(new File(download, "data.txt"), "old-content-longer");

        final String first = Base64.getEncoder().encodeToString("hello ".getBytes(StandardCharsets.UTF_8));
        final String second = Base64.getEncoder().encodeToString("world".getBytes(StandardCharsets.UTF_8));
        final JSONObject part1 = SharedStorage.write(root, "Download/data.txt", "0", first, "11", "");
        assertEquals(6, part1.getInt("written"));
        assertEquals(6L, part1.getLong("size"));
        assertFalse(part1.getBoolean("eof"));

        final long mtime = 1700000000000L;
        final JSONObject part2 = SharedStorage.write(root, "Download/data.txt", "6", second, "11", String.valueOf(mtime));
        assertEquals(5, part2.getInt("written"));
        assertEquals(11L, part2.getLong("size"));
        assertTrue(part2.getBoolean("eof"));
        assertEquals(mtime, new File(download, "data.txt").lastModified());

        final JSONObject read = SharedStorage.read(root, "Download/data.txt", "0", "");
        assertEquals("hello world", new String(Base64.getDecoder().decode(read.getString("base64")), StandardCharsets.UTF_8));

        final JSONObject created = SharedStorage.write(root, "Download/sub/empty.txt", "0", "", "0", "");
        assertEquals(0L, created.getLong("size"));
        assertTrue(new File(download, "sub/empty.txt").isFile());
    }

    @Test
    public void rejectsInvalidWriteRequests() throws Exception {
        write(new File(download, "x"), "x");
        assertTrue(new File(download, "folder").mkdirs());

        expectFailure(() -> SharedStorage.write(root, "Download/folder", "0", "", "", ""));
        expectFailure(() -> SharedStorage.write(root, "Download/x", "0", "!!!not-base64", "", ""));
        expectFailure(() -> SharedStorage.write(root, "Download/x", "0", "YQ==", "0", ""));
        expectFailure(() -> SharedStorage.write(root, "Download/x", "-1", "YQ==", "", ""));
        expectFailure(() -> SharedStorage.write(root, "Download/x", "0", "YQ==", "abc", ""));
        expectFailure(() -> SharedStorage.write(root, "Download/x", "0", "YQ==", "", "abc"));
        expectFailure(() -> SharedStorage.write(root, "../outside/evil.txt", "0", "YQ==", "", ""));
        expectFailure(() -> SharedStorage.write(root, "Android/data/evil.txt", "0", "YQ==", "", ""));
    }

    @Test
    public void removesFilesAndDirectoriesRecursively() throws Exception {
        assertTrue(new File(download, "tree/child").mkdirs());
        write(new File(download, "tree/child/a.txt"), "a");
        write(new File(download, "file.txt"), "b");

        assertTrue(SharedStorage.remove(root, "Download/tree").getBoolean("removed"));
        assertFalse(new File(download, "tree").exists());
        assertFalse(SharedStorage.remove(root, "Download/missing.txt").getBoolean("removed"));
        assertTrue(SharedStorage.remove(root, "Download/file.txt").getBoolean("removed"));

        expectFailure(() -> SharedStorage.remove(root, ""));
        expectFailure(() -> SharedStorage.remove(root, "../outside"));
    }

    @Test
    public void renamesEntriesAndAppliesMtime() throws Exception {
        write(new File(download, "a.txt"), "hello");
        final long mtime = 1700000001000L;
        final JSONObject moved = SharedStorage.rename(root, "Download/a.txt", "Download/sub/b.txt", String.valueOf(mtime));
        assertEquals(new File(download, "sub/b.txt").getCanonicalPath(), moved.getString("path"));
        assertFalse(new File(download, "a.txt").exists());
        assertEquals("hello", new String(Files.readAllBytes(new File(download, "sub/b.txt").toPath()), StandardCharsets.UTF_8));
        assertEquals(mtime, new File(download, "sub/b.txt").lastModified());

        write(new File(download, "c.txt"), "c");
        expectFailure(() -> SharedStorage.rename(root, "Download/c.txt", "Download/sub/b.txt", ""));
        expectFailure(() -> SharedStorage.rename(root, "Download/missing.txt", "Download/x.txt", ""));
        expectFailure(() -> SharedStorage.rename(root, "", "Download/x.txt", ""));
        expectFailure(() -> SharedStorage.rename(root, "Download/c.txt", "../outside/x.txt", ""));
    }

    @Test
    public void statsExistingAndMissingEntries() throws Exception {
        write(new File(download, "a.txt"), "12345");
        final JSONObject file = SharedStorage.stat(root, "Download/a.txt");
        assertTrue(file.getBoolean("exists"));
        assertFalse(file.getBoolean("isDir"));
        assertEquals(5L, file.getLong("size"));
        assertTrue(file.getLong("updated") > 0);

        final JSONObject dir = SharedStorage.stat(root, "Download");
        assertTrue(dir.getBoolean("exists"));
        assertTrue(dir.getBoolean("isDir"));

        final JSONObject missing = SharedStorage.stat(root, "Download/missing");
        assertFalse(missing.getBoolean("exists"));
        expectFailure(() -> SharedStorage.stat(root, "../outside"));
    }

    private static void write(final File file, final String content) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private interface Operation {
        void run() throws Exception;
    }

    private static void expectFailure(final Operation operation) {
        try {
            operation.run();
            fail("expected the operation to fail");
        } catch (final Exception expected) {
            // expected
        }
    }
}
