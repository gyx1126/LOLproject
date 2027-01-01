package local.lolproject.replay;

import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;

/** Renew only during active RabbitMQ processing. A hung decoder cannot renew indefinitely. */
final class RabbitLease implements AutoCloseable {
    static final int SECONDS = 15;
    private final ScheduledThreadPoolExecutor timer;
    private final MysqlFrameJobStore store;

    RabbitLease(MysqlFrameJobStore store, int consumers) {
        this.store = store;
        timer = new ScheduledThreadPoolExecutor(consumers,
                Thread.ofPlatform().daemon().name("frame-lease-", 0).factory());
        timer.setRemoveOnCancelPolicy(true);
    }

    void process(FrameJobStore.Claim claim, FrameWorker worker) {
        long start = System.nanoTime();
        var renewal = timer.scheduleWithFixedDelay(() -> {
            if (System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(75)) return;
            try {
                store.renew(claim);
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger(RabbitLease.class).warn("Lease renewal failed for {}", claim.job().id(), failure);
            }
        }, 5, 5, TimeUnit.SECONDS);
        try {
            worker.process(claim);
        } finally {
            renewal.cancel(false);
        }
    }

    @Override public void close() {
        timer.shutdown();
    }
}
