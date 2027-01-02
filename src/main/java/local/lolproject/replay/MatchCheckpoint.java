package local.lolproject.replay;

import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import static local.lolproject.replay.MatchScanner.Progress;

/** Only the current window's report is staged. Publication and cursor advancement share a transaction. */
final class MatchCheckpoint implements Consumer<Progress>, ReviewWorkflow.Writer {
    final MatchRunStore store;
    final MatchRunStore.Lease lease;
    private ReportStore.Snapshot pending;
    private UUID report;

    MatchCheckpoint(MatchRunStore store, MatchRunStore.Lease lease) {
        this.store = store;
        this.lease = lease;
    }

    public void accept(Progress p) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        if (p.sampled() < p.total() && p.total() > 121 && p.sampled() % 20 != 0) return;
        store.save(lease, "RUNNING", p, "");
    }

    public UUID save(UUID replay, ReportStore.Snapshot snapshot) {
        if (!lease.input().replayId().equals(replay) || pending != null) throw new IllegalStateException();
        pending = snapshot;
        report = UUID.randomUUID();
        return report;
    }

    void commit(int index, Progress progress) {
        store.commit(lease, index, progress, pending, report);
        pending = null;
        report = null;
    }
}
