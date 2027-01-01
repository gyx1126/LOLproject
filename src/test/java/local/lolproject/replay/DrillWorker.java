package local.lolproject.replay;

import java.io.IOException;
import java.nio.file.Path;
import local.lolproject.replay.video.VideoFrames;

/** One real consumer JVM. Closing the parent's stdin pipe also stops orphan workers. */
public final class DrillWorker {
    public static void main(String[] args) throws Exception {
        var settings = new RabbitSettings(true, Integer.parseInt(args[0]), args[1], 1, 1);
        try (var pool = MysqlQueue.pool()) {
            var store = new MysqlFrameJobStore(pool, true);
            var decoder = new FfmpegFrameExtractor("", settings) {
                @Override public byte[] extractQueued(Path file, long ms) throws IOException {
                    System.out.println("BEGIN " + ms + " " + System.currentTimeMillis());
                    var png = super.extractQueued(file, ms);
                    System.out.println("END " + ms);
                    return png;
                }
            };
            var files = new ReplayFiles(System.getenv("REPLAY_BENCH_DIR"));
            var jobs = new FrameJobs(store, new VideoFrames(files, decoder), settings);
            jobs.start();
            try { System.in.read(); }
            finally { jobs.stop(); }
        }
    }
}
