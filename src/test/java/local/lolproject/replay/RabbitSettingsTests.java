package local.lolproject.replay;

import local.lolproject.replay.video.VideoFrames;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class RabbitSettingsTests {
    @Test
    void rejectsUnboundedPrefetchAndExcessDecoders() {
        assertThrows(IllegalArgumentException.class, () -> new RabbitSettings(true, 5672, "jobs", 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new RabbitSettings(true, 5672, "jobs", 5, 1));
        assertThrows(IllegalArgumentException.class, () -> new RabbitSettings(true, 5672, "amq.jobs", 1, 1));
    }

    @Test
    void requiresTransactionalMysqlOutboxBeforeOpeningConnection() {
        var store = mock(FrameJobStore.class);
        var frames = mock(VideoFrames.class);
        var settings = new RabbitSettings(true, 5672, "jobs", 1, 1);
        assertThrows(IllegalArgumentException.class, () -> new FrameJobs(store, frames, settings));
    }
}
