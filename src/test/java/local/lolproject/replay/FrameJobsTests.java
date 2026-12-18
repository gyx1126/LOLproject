package local.lolproject.replay;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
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
    private static final Path REPLAY = Path.of("test-replay.mp4");
    private static final byte[] PNG = {1, 2, 3};

    @Test
    void sharesDuplicateJobsAndRejectsOverflowWithoutBlockingTheSubmitter() throws Exception {
        FfmpegFrameExtractor extractor = mock(FfmpegFrameExtractor.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        when(extractor.extractQueued(eq(REPLAY), anyLong())).thenReturn(PNG);
        when(extractor.extractQueued(REPLAY, 0)).thenAnswer(call -> {
            entered.countDown();
            if (!finish.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Worker was not released");
            return PNG;
        });

        FrameJobs jobs = new FrameJobs(extractor);
        try {
            FrameJobs.Job first = jobs.submit(REPLAY, 0);
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(jobs.get(first.id()).state()).isEqualTo(FrameJobs.State.RUNNING);
            assertThat(jobs.submit(REPLAY, 0).id()).isEqualTo(first.id());

            FrameJobs.Job queued = jobs.submit(REPLAY, 1);
            for (int second = 2; second <= 8; second++) {
                jobs.submit(REPLAY, second);
            }
            assertThat(jobs.get(queued.id()).state()).isEqualTo(FrameJobs.State.QUEUED);
            assertThatThrownBy(() -> jobs.submit(REPLAY, 9))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
            assertThat(jobs.submit(REPLAY, 1).id()).isEqualTo(queued.id());

            finish.countDown();
            await().atMost(Duration.ofSeconds(5)).untilAsserted(
                    () -> assertThat(jobs.get(queued.id()).state()).isEqualTo(FrameJobs.State.SUCCEEDED));
            assertThat(jobs.get(first.id()).png()).containsExactly(PNG);
            assertThat(jobs.submit(REPLAY, 0).id()).isEqualTo(first.id());
            verify(extractor).extractQueued(REPLAY, 0);
        } finally {
            finish.countDown();
            jobs.stop();
        }
    }

    @Test
    void exposesFailuresAndLetsTheSameTimestampBeSubmittedAgain() throws Exception {
        FfmpegFrameExtractor extractor = mock(FfmpegFrameExtractor.class);
        when(extractor.extractQueued(REPLAY, 800))
                .thenThrow(new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "抽帧超时"))
                .thenReturn(PNG);
        FrameJobs jobs = new FrameJobs(extractor);
        try {
            FrameJobs.Job first = jobs.submit(REPLAY, 800);
            await().atMost(Duration.ofSeconds(5)).untilAsserted(
                    () -> assertThat(jobs.get(first.id()).state()).isEqualTo(FrameJobs.State.FAILED));
            assertThat(jobs.get(first.id()).error()).isEqualTo("抽帧超时");

            FrameJobs.Job retry = jobs.submit(REPLAY, 800);
            assertThat(retry.id()).isNotEqualTo(first.id());
            await().atMost(Duration.ofSeconds(5)).untilAsserted(
                    () -> assertThat(jobs.get(retry.id()).state()).isEqualTo(FrameJobs.State.SUCCEEDED));
        } finally {
            jobs.stop();
        }
    }
}
