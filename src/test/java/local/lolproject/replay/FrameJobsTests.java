package local.lolproject.replay;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FrameJobsTests {
    private static final byte[] PNG = {1, 2, 3};

    @TempDir
    Path directory;

    @Test
    void sharesDuplicateJobsAndRejectsOverflowWithoutBlockingTheSubmitter() throws Exception {
        UUID replayId = UUID.randomUUID();
        ReplayFiles replays = new ReplayFiles(directory.toString());
        Path replay = Files.createFile(replays.path(replayId));
        FfmpegFrameExtractor extractor = mock(FfmpegFrameExtractor.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        when(extractor.extractQueued(eq(replay), anyLong())).thenReturn(PNG);
        when(extractor.extractQueued(replay, 0)).thenAnswer(call -> {
            entered.countDown();
            if (!finish.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Worker was not released");
            return PNG;
        });

        try (var store = new SqliteFrameJobStore(directory.resolve("jobs.sqlite3").toString())) {
            FrameJobs jobs = new FrameJobs(store, replays, extractor);
            jobs.start();
            try {
                FrameJob first = jobs.submit(replayId, 0);
                assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(jobs.get(first.id()).state()).isEqualTo(FrameJob.State.RUNNING);
                assertThat(jobs.submit(replayId, 0).id()).isEqualTo(first.id());

                FrameJob queued = jobs.submit(replayId, 1);
                for (int second = 2; second <= 8; second++) {
                    jobs.submit(replayId, second);
                }
                assertThat(jobs.get(queued.id()).state()).isEqualTo(FrameJob.State.QUEUED);
                assertThatThrownBy(() -> jobs.submit(replayId, 9))
                        .isInstanceOfSatisfying(ResponseStatusException.class,
                                failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
                assertThat(jobs.submit(replayId, 1).id()).isEqualTo(queued.id());

                finish.countDown();
                await().atMost(Duration.ofSeconds(5)).untilAsserted(
                        () -> assertThat(jobs.get(queued.id()).state()).isEqualTo(FrameJob.State.SUCCEEDED));
                assertThat(jobs.result(first.id())).containsExactly(PNG);
                assertThat(jobs.submit(replayId, 0).id()).isEqualTo(first.id());
                verify(extractor).extractQueued(replay, 0);
            } finally {
                finish.countDown();
                jobs.stop();
            }
        }
    }

    @Test
    void exposesFailuresAndLetsTheSameTimestampBeSubmittedAgain() throws Exception {
        UUID replayId = UUID.randomUUID();
        ReplayFiles replays = new ReplayFiles(directory.toString());
        Path replay = Files.createFile(replays.path(replayId));
        FfmpegFrameExtractor extractor = mock(FfmpegFrameExtractor.class);
        when(extractor.extractQueued(replay, 800))
                .thenThrow(new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "抽帧超时"))
                .thenReturn(PNG);
        try (var store = new SqliteFrameJobStore(directory.resolve("jobs.sqlite3").toString())) {
            FrameJobs jobs = new FrameJobs(store, replays, extractor);
            jobs.start();
            try {
                FrameJob first = jobs.submit(replayId, 800);
                await().atMost(Duration.ofSeconds(5)).untilAsserted(
                        () -> assertThat(jobs.get(first.id()).state()).isEqualTo(FrameJob.State.FAILED));
                assertThat(jobs.get(first.id()).error()).isEqualTo("抽帧超时");

                FrameJob retry = jobs.submit(replayId, 800);
                assertThat(retry.id()).isEqualTo(first.id());
                await().atMost(Duration.ofSeconds(5)).untilAsserted(
                        () -> assertThat(jobs.get(retry.id()).state()).isEqualTo(FrameJob.State.SUCCEEDED));
                assertThat(jobs.get(retry.id()).error()).isNull();
            } finally {
                jobs.stop();
            }
        }
    }
}
