package local.lolproject.replay;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import local.lolproject.replay.MatchRunStore.Status;

@Component
class MatchStreams {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(MatchStreams.class);
    private record Key(UUID replay, UUID run) {}
    private final MatchRunStore store;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService clock = Executors.newSingleThreadScheduledExecutor();

    MatchStreams(MatchRunStore store) { this.store = store; }

    @PostConstruct
    void start() { clock.scheduleWithFixedDelay(this::tick, 0, 250, TimeUnit.MILLISECONDS); }

    @PreDestroy
    void stop() {
        clock.shutdownNow();
        clients.forEach(Client::finish);
    }

    synchronized SseEmitter open(UUID replay, UUID run, long after) {
        if (after < 0 || after > 9007199254740000L)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (clients.size() >= 64) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        if (store.find(replay, run) == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Client client = new Client(new Key(replay, run), after);
        clients.add(client);
        log.debug("streams={}", clients.size());
        return client.emitter;
    }

    int size() { return clients.size(); }

    // One read per observed task per tick, including writes from another Worker.
    void tick() {
        Map<Key, List<Client>> groups = new HashMap<>();
        for (Client c : clients) groups.computeIfAbsent(c.key, k -> new ArrayList<>()).add(c);
        groups.forEach((key, group) -> {
            try {
                Status status = store.find(key.replay(), key.run());
                if (status == null) group.forEach(Client::finish);
                else group.forEach(c -> c.offer(status));
            } catch (RuntimeException e) {
                log.warn("Progress read failed for {}", key.run(), e);
                group.forEach(Client::finish);
            }
        });
    }

    private final class Client {
        final Key key;
        final SseEmitter emitter = new SseEmitter(120_000L);
        final AtomicBoolean sending = new AtomicBoolean();
        volatile Status previous;
        volatile long heartbeat;
        long sequence;

        Client(Key key, long after) {
            this.key = key;
            sequence = after;
            emitter.onCompletion(this::remove);
            emitter.onTimeout(this::finish);
            emitter.onError(e -> remove());
        }

        void remove() {
            if (clients.remove(this)) log.debug("streams={}", clients.size());
        }

        void finish() {
            remove();
            emitter.complete();
        }

        // A slow listener skips intermediate snapshots instead of accumulating a queue.
        void offer(Status status) {
            if (!sending.compareAndSet(false, true)) return;
            boolean changed = !status.equals(previous);
            if (!changed && System.nanoTime() - heartbeat < TimeUnit.SECONDS.toNanos(2)) {
                sending.set(false);
                return;
            }
            Thread.startVirtualThread(() -> {
                try {
                    if (!clients.contains(this)) return;
                    if (changed) {
                        emitter.send(SseEmitter.event().id(Long.toString(++sequence)).data(status));
                        previous = status;
                        if (!Set.of("QUEUED", "RUNNING").contains(status.state())) finish();
                    } else emitter.send(SseEmitter.event().name("ping").data("ok"));
                    heartbeat = System.nanoTime();
                } catch (IOException | RuntimeException e) {
                    remove();
                } finally {
                    sending.set(false);
                }
            });
        }
    }
}
