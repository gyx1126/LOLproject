package local.lolproject.replay;

import java.util.Optional;
import java.util.UUID;

interface FrameJobStore {
    Optional<FrameJob> submit(UUID replayId, long atMs, int pendingLimit);

    Optional<FrameJob> find(UUID id);

    Optional<FrameJob> claimNext();

    boolean complete(UUID id, byte[] png);

    void fail(UUID id, String message);

    Optional<byte[]> result(UUID id);
}
