package local.lolproject.replay;

import local.lolproject.replay.video.VideoFrames;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FrameJobRecoveryTests {
    @TempDir
    Path directory;

    @Test
    void recoversTheSameTaskAfterKillingAWorkerAndPersistsExactlyOneResult() throws Exception {
        ReplayFiles replays = new ReplayFiles(directory.toString());
        UUID replayId = UUID.randomUUID();
        Path replay = Files.createFile(replays.path(replayId));
        Path database = directory.resolve("jobs.sqlite3");
        Path started = directory.resolve("processing.txt");
        Path output = directory.resolve("worker.log");
        UUID jobId;

        Process process = new ProcessBuilder(javaExecutable(), "-cp",
                System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                InterruptedWorker.class.getName(), directory.toString(), replayId.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                assertThat(process.isAlive()).as("worker output: %s", Files.readString(output)).isTrue();
                assertThat(started).exists();
                assertThat(Files.readString(started)).hasSize(36);
            });
            jobId = UUID.fromString(Files.readString(started));
            assertThatThrownBy(() -> {
                try (var competingOwner = new SqliteFrameJobStore(database.toString())) {
                    competingOwner.find(jobId);
                }
            }).isInstanceOf(IOException.class).hasMessageContaining("独占");
        } finally {
            process.destroyForcibly();
            assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
        }

        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                var statement = connection.createStatement();
                var row = statement.executeQuery("SELECT state, png FROM frame_jobs")) {
            assertThat(row.next()).isTrue();
            assertThat(row.getString("state")).isEqualTo("RUNNING");
            assertThat(row.getBytes("png")).isNull();
            assertThat(row.next()).isFalse();
        }

        byte[] expected = {4, 8, 15, 16};
        FfmpegFrameExtractor resumedExtractor = mock(FfmpegFrameExtractor.class);
        when(resumedExtractor.extractQueued(replay, 149000)).thenReturn(expected);
        try (var reopened = new SqliteFrameJobStore(database.toString())) {
            assertThat(reopened.find(jobId).orElseThrow().state()).isEqualTo(FrameJob.State.QUEUED);
            FrameJobs resumed = new FrameJobs(reopened, new VideoFrames(replays, resumedExtractor));
            resumed.start();
            try {
                assertThat(resumed.submit(replayId, 149000).id()).isEqualTo(jobId);
                await().atMost(Duration.ofSeconds(5)).untilAsserted(
                        () -> assertThat(resumed.get(jobId).state()).isEqualTo(FrameJob.State.SUCCEEDED));
                assertThat(resumed.result(jobId)).containsExactly(expected);
                var stale = new FrameJobStore.Claim(reopened.find(jobId).orElseThrow(), null);
                assertThat(reopened.complete(stale, new byte[] {99})).isFalse();
                assertThat(resumed.submit(replayId, 149000).id()).isEqualTo(jobId);
                verify(resumedExtractor).extractQueued(replay, 149000);
            } finally {
                resumed.stop();
            }
        }

        try (var reopened = new SqliteFrameJobStore(database.toString())) {
            assertThat(reopened.find(jobId).orElseThrow().state()).isEqualTo(FrameJob.State.SUCCEEDED);
            assertThat(reopened.result(jobId).orElseThrow()).containsExactly(expected);
            assertThat(reopened.claimNext()).isEmpty();
        }
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                var statement = connection.createStatement();
                var row = statement.executeQuery("SELECT count(*), count(png) FROM frame_jobs")) {
            assertThat(row.next()).isTrue();
            assertThat(row.getInt(1)).isEqualTo(1);
            assertThat(row.getInt(2)).isEqualTo(1);
        }
    }

    private String javaExecutable() {
        String name = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", name).toString();
    }

    public static class InterruptedWorker {
        public static void main(String[] args) throws Exception {
            Path directory = Path.of(args[0]);
            UUID replayId = UUID.fromString(args[1]);
            try (var store = new SqliteFrameJobStore(directory.resolve("jobs.sqlite3").toString())) {
                FrameJob task = store.submit(replayId, 149000, 9).orElseThrow();
                ReplayFiles replays = new ReplayFiles(directory.toString());
                FfmpegFrameExtractor stalledExtractor = new FfmpegFrameExtractor("") {
                    @Override
                    public byte[] extractQueued(Path replay, long atMs) throws IOException {
                        Files.writeString(directory.resolve("processing.txt"), task.id().toString());
                        try {
                            new CountDownLatch(1).await();
                            throw new AssertionError("Worker must be terminated before saving the result");
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IOException(interrupted);
                        }
                    }
                };
                FrameJobs worker = new FrameJobs(store, new VideoFrames(replays, stalledExtractor));
                worker.start();
                try {
                    new CountDownLatch(1).await();
                } finally {
                    worker.stop();
                }
            }
        }
    }
}
