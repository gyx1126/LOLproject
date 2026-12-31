package local.lolproject.replay;

import java.io.IOException;
import local.lolproject.replay.video.VideoFrames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.ResponseStatusException;

/** Processes one leased task. No polling, scheduling or HTTP endpoints. */
final class FrameWorker {
    private static final Logger log = LoggerFactory.getLogger(FrameWorker.class);
    private static final String FAILED_MESSAGE = "抽帧失败，请重试。";
    private final FrameJobStore store;
    private final VideoFrames frames;

    FrameWorker(FrameJobStore store, VideoFrames frames) {
        this.store = store;
        this.frames = frames;
    }

    void process(FrameJobStore.Claim claim) {
        FrameJob job = claim.job();
        byte[] png;
        try {
            png = frames.execute(job.replayId(), job.atMs());
        } catch (ResponseStatusException failure) {
            fail(claim, failure.getReason() == null ? FAILED_MESSAGE : failure.getReason(),
                    failure.getStatusCode().is5xxServerError() || failure.getStatusCode().value() == 429);
            return;
        } catch (IOException | RuntimeException failure) {
            log.warn("Frame job {} failed at {} ms", job.id(), job.atMs(), failure);
            fail(claim, FAILED_MESSAGE, failure instanceof IOException);
            return;
        }
        if (!Thread.currentThread().isInterrupted()) {
            store.complete(claim, png);
        }
    }

    private void fail(FrameJobStore.Claim claim, String message, boolean transientError) {
        if (!Thread.currentThread().isInterrupted()) {
            store.reject(claim, message, transientError);
        }
    }

}
