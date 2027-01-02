package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Test-only entrypoint. The harness kills this isolated JVM at a committed boundary. */
public class MatchCrashWorker {
    public static void main(String[] args) {
        SpringApplication.run(new Class<?>[]{ReplayApplication.class, MatchCrashWorker.class}, args);
    }

    @Bean @Primary
    MatchRunStore observedStore(CatalogDatabase db, ObjectMapper json) {
        return new MatchRunStore(db, json) {
            private void boundary(String stage) {
                System.out.println("COMMITTED " + stage);
                if (stage.equals(System.getProperty("checkpoint.pause"))) {
                    try { new CountDownLatch(1).await(); }
                    catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
                }
            }

            @Override void plan(Lease lease, List<MatchScanner.Window> windows, MatchScanner.Progress progress) {
                super.plan(lease, windows, progress);
                boundary("plan");
            }

            @Override void commit(Lease lease, int index, MatchScanner.Progress progress,
                                  ReportStore.Snapshot snapshot, UUID report) {
                super.commit(lease, index, progress, snapshot, report);
                boundary("segment" + index);
                if (progress.planned() == index + 1) boundary("summary");
            }
        };
    }
}
