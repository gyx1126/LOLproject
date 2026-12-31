package local.lolproject.replay;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayInputStream;
import local.lolproject.replay.video.VideoUpload;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReplayLibraryTests {
    @TempDir Path root;

    private ReplayLibrary library(ReplayFiles files, ReplayCatalog catalog) {
        var probe = mock(VideoMetadata.class);
        when(probe.inspect(any())).thenReturn(new VideoMetadata.Info(9100, 1280, 720));
        return new ReplayLibrary(files, catalog, probe);
    }

    @Test void keepsOldCopiesAndTaskIdsAcrossRestart() throws Exception {
        var files = new ReplayFiles(root.toString());
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        Files.write(files.path(first), new byte[]{9});
        Files.write(files.path(second), new byte[]{9});
        Path other = Files.write(root.resolve("other.mp4"), new byte[]{1});
        String db = root.resolve("jobs.sqlite3").toString();
        UUID id;
        try (var store = new SqliteFrameJobStore(db)) {
            id = store.submit(first, 10, 9).orElseThrow().id();
            store.complete(store.claimNext().orElseThrow(), new byte[]{8});
            store.submit(first, 20, 9);
            store.fail(store.claimNext().orElseThrow(), "failed");
            var catalog = new ReplayCatalog(store, files);
            library(files, catalog).backfill();
            assertEquals(2, catalog.page(1, 1).total());
        }
        try (var store = new SqliteFrameJobStore(db)) {
            var catalog = new ReplayCatalog(store, files);
            var library = library(files, catalog);
            library.backfill();
            var copy = library.store(() -> new ByteArrayInputStream(new byte[]{9}), "same.mp4");
            assertTrue(copy.duplicate());
            var page = catalog.page(1, 5);
            assertEquals(2, page.total());
            assertTrue(page.items().stream().anyMatch(v -> v.id().equals(first) && v.failed()==1 && v.succeeded()==1));
            assertArrayEquals(new byte[]{8}, store.result(id).orElseThrow());
            assertEquals(id, catalog.jobs(first, 1, 1).items().getFirst().id());
            assertEquals(20, catalog.jobs(first, 2, 1).items().getFirst().atMs());
            assertTrue(Files.exists(other));
            assertTrue(Files.exists(files.path(second)));
        }
    }

    @Test void concurrentImportsSameNameDifferentBytesAndRestoration() throws Exception {
        var files = new ReplayFiles(root.toString());
        try (var store = new SqliteFrameJobStore(root.resolve("jobs.db").toString());
             var executor = Executors.newFixedThreadPool(2)) {
            var catalog = new ReplayCatalog(store, files);
            var library = library(files, catalog);
            VideoUpload.Content upload = () -> new ByteArrayInputStream(new byte[]{3});
            var a = executor.submit(() -> library.store(upload, "a.mp4"));
            var b = executor.submit(() -> library.store(upload, "b.mp4"));
            assertEquals(a.get().id(), b.get().id());
            assertNotEquals(a.get().duplicate(), b.get().duplicate());
            assertEquals(1, catalog.page(1, 1).total());
            var other = library.store(() -> new ByteArrayInputStream(new byte[]{4}), "a.mp4");
            assertFalse(other.duplicate());
            assertNotEquals(catalog.page(1, 1).items(), catalog.page(2, 1).items());
            assertTrue(catalog.page(3, 1).items().isEmpty());
            Files.delete(files.path(a.get().id()));
            assertEquals(a.get().id(), library.store(upload, "restored.mp4").id());
            assertArrayEquals(new byte[]{3}, Files.readAllBytes(files.path(a.get().id())));
            try (var paths = Files.list(root)) {
                assertFalse(paths.anyMatch(path -> path.toString().endsWith(".part")));
            }
        }
    }
}
