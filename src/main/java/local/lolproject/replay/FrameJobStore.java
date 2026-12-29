package local.lolproject.replay;

import java.util.Optional;
import java.util.UUID;

interface FrameJobStore {
    record Claim(FrameJob job, UUID token) {}
    Optional<FrameJob> submit(UUID replayId, long atMs, int pendingLimit);

    Optional<FrameJob> find(UUID id);

    Optional<Claim> claimNext();

    boolean complete(Claim claim, byte[] png);

    default void fail(Claim claim, String message) { reject(claim, message, false); }

    void reject(Claim claim, String message, boolean transientError);

    FrameDelivery.Status status(int capacity);

    Optional<byte[]> result(UUID id);
}
