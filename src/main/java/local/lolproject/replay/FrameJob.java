package local.lolproject.replay;

import java.util.UUID;

record FrameJob(UUID id, UUID replayId, long atMs, State state, String error) {
    enum State {
        QUEUED, RUNNING, SUCCEEDED, FAILED
    }
}
