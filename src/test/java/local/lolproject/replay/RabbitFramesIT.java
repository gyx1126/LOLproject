package local.lolproject.replay;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.ConnectionFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import local.lolproject.replay.video.VideoFrames;
import org.junit.jupiter.api.Test;
import static local.lolproject.replay.MysqlQueue.*;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

/** Requires a dedicated local RabbitMQ and an empty MySQL schema ending in _test. */
class RabbitFramesIT {
    @Test void durableDelivery() throws Exception {
        int port = Integer.getInteger("rabbitPort", 5672);
        String queue = "test." + UUID.randomUUID();
        var settings = new RabbitSettings(true, port, queue, 2, 1);
        var factory = new ConnectionFactory();
        factory.setHost("127.0.0.1");
        factory.setPort(port);
        factory.setUsername(System.getenv().getOrDefault("REPLAY_RABBIT_USER", "guest"));
        factory.setPassword(System.getenv().getOrDefault("REPLAY_RABBIT_PASSWORD", "guest"));
        try (var pool = pool(); var connection = factory.newConnection(); var ch = connection.createChannel()) {
            try (var c = pool.getConnection(); var s = c.createStatement(); var r = s.executeQuery(
                    "SELECT DATABASE(),COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()")) {
                assertTrue(r.next() && r.getString(1).endsWith("_test"));
                assertEquals(0, r.getLong(2));
            }
            initialize(pool);
            var store = new MysqlFrameJobStore(pool, true);
            var video = UUID.randomUUID();
            // An outbox insert error must roll back the task, not leave an invisible row.
            transaction(pool, c -> update(c, """
                    CREATE TRIGGER reject_test_event BEFORE INSERT ON frame_outbox
                    FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='outbox fault'
                    """));
            try {
                assertThrows(IllegalStateException.class, () -> store.submit(video, 0, 9));
                assertEquals(0, store.status(9).queued());
            } finally {
                transaction(pool, c -> update(c, "DROP TRIGGER reject_test_event"));
            }
            var decoded = new AtomicInteger();
            var failures = new AtomicInteger();
            var frames = new VideoFrames(id -> Path.of("unused"), new VideoFrames.Decoder() {
                public byte[] extract(Path p, long at) { throw new AssertionError(); }
                public byte[] extractQueued(Path p, long at) throws IOException {
                    if (at == 2 && failures.incrementAndGet() <= 3) throw new IOException("temporary");
                    if (at == 5) {
                        try { Thread.sleep(17000); }
                        catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IOException(e);
                        }
                    }
                    decoded.incrementAndGet();
                    return new byte[]{7};
                }
            });
            var jobs = new FrameJobs(store, frames, settings);
            // No publisher running. Simulate its death between reservation and confirm.
            var first = jobs.submit(video, 1);
            var reserved = store.outbox.reserve();
            assertEquals(first.id(), reserved.job());
            assertTrue(store.claim(first.id(), UUID.randomUUID()).isEmpty());
            assertNull(store.outbox.reserve());
            assertEquals(first.id(), jobs.submit(video, 1).id());
            transaction(pool, c -> update(c, "UPDATE frame_outbox SET due=0"));
            var poison = jobs.submit(video, 2);
            var legacy = new MysqlFrameJobStore(pool).submit(video, 3, 9).orElseThrow();
            var abandoned = jobs.submit(video, 4);
            transaction(pool, c -> update(c, "UPDATE frame_outbox SET due=0 WHERE active_job=?", abandoned.id()));
            var stale = store.claim(abandoned.id(), transaction(pool, c -> {
                try (var s = bind(c, "SELECT event_id FROM frame_outbox WHERE active_job=?", abandoned.id());
                     var r = s.executeQuery()) {
                    r.next();
                    return UUID.fromString(r.getString(1));
                }
            })).orElseThrow();
            transaction(pool, c -> update(c, "UPDATE frame_jobs SET lease_until=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?",
                    abandoned.id()));
            assertFalse(store.renew(stale));
            var wait = await().atMost(Duration.ofSeconds(20));
            jobs.start();
            try {
                wait.until(() -> store.result(first.id()).isPresent() && store.result(legacy.id()).isPresent()
                        && store.result(abandoned.id()).isPresent());
                assertFalse(store.renew(stale));
                assertFalse(store.complete(stale, new byte[]{99}));
                assertArrayEquals(new byte[]{7}, jobs.result(abandoned.id()));
                var props = new AMQP.BasicProperties.Builder().messageId(reserved.id().toString()).build();
                ch.basicPublish("", queue, props, first.id().toString().getBytes(StandardCharsets.US_ASCII));
                ch.basicPublish("", queue, props, new byte[]{1});
                wait.until(() -> store.find(poison.id()).orElseThrow().state() == FrameJob.State.FAILED
                        && ch.messageCount(queue + ".dead") == 2);
                assertEquals(3, failures.get());
                assertEquals(3, decoded.get());
                assertEquals(3, jobs.status().deadLetters().getFirst().attempts());
                var one = ch.basicGet(queue + ".dead", true).getBody();
                var two = ch.basicGet(queue + ".dead", true).getBody();
                assertEquals(poison.id().toString(), new String(one.length == 36 ? one : two, StandardCharsets.US_ASCII));
                assertEquals(poison.id(), jobs.submit(video, 2).id());
                wait.until(() -> store.result(poison.id()).isPresent());
                assertEquals(4, decoded.get());
                var slow = jobs.submit(video, 5);
                await().atMost(Duration.ofSeconds(30)).until(() -> store.result(slow.id()).isPresent());
                assertEquals(5, decoded.get());
                assertArrayEquals(new byte[]{7}, jobs.result(first.id()));
                wait.until(() -> transaction(pool, c -> {
                    try (var s = c.createStatement(); var r = s.executeQuery("SELECT COUNT(*) FROM frame_outbox")) {
                        r.next();
                        return r.getInt(1) == 0;
                    }
                }));
            } finally { jobs.stop(); }
            wait.until(() -> ch.consumerCount(queue) == 0);
            assertEquals(0, ch.messageCount(queue));
            ch.queueDelete(queue);
            ch.queueDelete(queue + ".dead");
            ch.exchangeDelete(queue + ".dlx");
        }
    }
}
