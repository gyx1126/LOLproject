package local.lolproject.replay;

import java.util.UUID;

/** Never interrupt a later run reusing the same scheduler thread. */
final class ActiveReview {
    private final UUID run;
    private Thread worker = Thread.currentThread();

    ActiveReview(UUID run) { this.run = run; }
    UUID run() { return run; }

    synchronized void interrupt() {
        if (worker != null) worker.interrupt();
    }

    synchronized void detach() { worker = null; }
}
