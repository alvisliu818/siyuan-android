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
