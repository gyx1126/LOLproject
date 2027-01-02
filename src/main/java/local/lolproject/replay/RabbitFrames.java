package local.lolproject.replay;

import com.rabbitmq.client.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.LoggerFactory;

/** Owns one connection, one confirm channel and one manual-ack channel per consumer. */
final class RabbitFrames {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(RabbitFrames.class);
    private final MysqlFrameJobStore store;
    private final FrameWorker worker;
    private final RabbitSettings settings;
    private final AtomicBoolean reconnect = new AtomicBoolean();
    private final AtomicBoolean returned = new AtomicBoolean();
    private Connection connection;
    private Channel publisher;
    private long sweep;
    private final RabbitLease lease;

    RabbitFrames(MysqlFrameJobStore store, FrameWorker worker, RabbitSettings settings) {
        this.store = store;
        this.worker = worker;
        this.settings = settings;
        this.lease = new RabbitLease(store, settings.consumers());
    }

    void run() {
        try (lease) {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    connect();
                    while (connection.isOpen() && !reconnect.get()) {
                        if (System.currentTimeMillis() >= sweep) {
                            store.outbox.reconcile();
                            sweep = System.currentTimeMillis() + 2000;
                        }
                        var event = store.outbox.reserve();
                        if (event == null) Thread.sleep(100);
                        else publish(event);
                    }
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception failure) {
                    LOG.warn("RabbitMQ delivery paused: {}", failure.getClass().getSimpleName());
                } finally {
                    if (connection != null) connection.abort(1000);
                }
                Thread.sleep(1500);
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        }
    }

    private void connect() throws Exception {
        var factory = new ConnectionFactory();
        factory.setHost(System.getenv().getOrDefault("REPLAY_RABBIT_HOST", "127.0.0.1"));
        factory.setPort(settings.port());
        factory.setUsername(System.getenv().getOrDefault("REPLAY_RABBIT_USER", "guest"));
        factory.setPassword(System.getenv().getOrDefault("REPLAY_RABBIT_PASSWORD", "guest"));
        factory.setConnectionTimeout(2500);
        factory.setHandshakeTimeout(4000);
        factory.setAutomaticRecoveryEnabled(false);
        reconnect.set(false);
        connection = factory.newConnection("lol-frame-worker");
        publisher = connection.createChannel();
        String queue = settings.queue();
        publisher.exchangeDeclare(queue + ".dlx", "direct", true);
        publisher.queueDeclare(queue + ".dead", true, false, false, null);
        publisher.queueBind(queue + ".dead", queue + ".dlx", "dead");
        publisher.queueDeclare(queue, true, false, false, Map.of(
                "x-dead-letter-exchange", queue + ".dlx", "x-dead-letter-routing-key", "dead"));
        publisher.confirmSelect();
        publisher.addReturnListener(message -> returned.set(true));
        for (int i = 0; i < settings.consumers(); i++) {
            var channel = connection.createChannel();
            channel.basicQos(settings.prefetch());
            channel.addShutdownListener(cause -> reconnect.set(true));
            channel.basicConsume(queue, false, (tag, delivery) -> consume(channel, delivery),
                    tag -> reconnect.set(true));
        }
        LOG.info("RabbitMQ consumers={} prefetch={}", settings.consumers(), settings.prefetch());
    }

    private void publish(FrameOutbox.Event event) throws Exception {
        String queue = settings.queue();
        var properties = new AMQP.BasicProperties.Builder().deliveryMode(2).messageId(event.id().toString()).build();
        returned.set(false);
        publisher.basicPublish(event.dead() ? queue + ".dlx" : "", event.dead() ? "dead" : queue,
                true, properties, event.job().toString().getBytes(StandardCharsets.US_ASCII));
        publisher.waitForConfirmsOrDie(4000);
        if (returned.get()) throw new IOException("Unroutable frame event");
        store.outbox.confirmed(event);
    }

    private void consume(Channel channel, Delivery delivery) throws IOException {
        long tag = delivery.getEnvelope().getDeliveryTag();
        UUID job, event;
        try {
            job = UUID.fromString(new String(delivery.getBody(), StandardCharsets.US_ASCII));
            event = UUID.fromString(delivery.getProperties().getMessageId());
        } catch (IllegalArgumentException | NullPointerException malformed) {
            channel.basicReject(tag, false);
            return;
        }
        try {
            store.claim(job, event).ifPresent(claim -> lease.process(claim, worker));
            // Success, persisted retry/dead letter, stale receipt or duplicate.
            channel.basicAck(tag, false);
        } catch (RuntimeException | IOException failure) {
            reconnect.set(true); // Close the channel to requeue unacknowledged messages.
            LOG.warn("Frame delivery not acknowledged: {}", failure.getClass().getSimpleName());
        }
    }
}
