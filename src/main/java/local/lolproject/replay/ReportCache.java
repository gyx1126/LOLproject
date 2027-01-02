package local.lolproject.replay;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.*;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.params.SetParams;

final class ReportCache implements AutoCloseable {
    private static final String UNLOCK = """
            if redis.call('get',KEYS[1]) == ARGV[1] then
              return redis.call('del',KEYS[1])
            end
            return 0
            """;
    private final ObjectMapper json;
    private final JedisPooled redis;
    private volatile long retryAt = System.nanoTime();
    final LongAdder hits = new LongAdder();
    final LongAdder loads = new LongAdder();

    ReportCache(ObjectMapper json, int port, String password) {
        this.json = json;
        var config = DefaultJedisClientConfig.builder().connectionTimeoutMillis(150).socketTimeoutMillis(200);
        if (!password.isEmpty()) config.password(password);
        var pool = new org.apache.commons.pool2.impl.GenericObjectPoolConfig<Connection>();
        pool.setMaxWait(java.time.Duration.ofMillis(100));
        redis = new JedisPooled(pool, new HostAndPort(System.getenv().getOrDefault("REPLAY_REDIS_HOST", "127.0.0.1"), port), config.build());
    }

    boolean bypassed() { return System.nanoTime() - retryAt < 0; }

    private void pause() {
        if (!bypassed()) LoggerFactory.getLogger(ReportCache.class).warn("报告缓存不可用，暂时直查数据库");
        retryAt = System.nanoTime() + 3_000_000_000L;
    }

    static int ttl(Object result) {
        boolean empty = result == null || result instanceof ReportStore.Page p && p.items().isEmpty();
        return empty ? ThreadLocalRandom.current().nextInt(10, 21)
                     : ThreadLocalRandom.current().nextInt(120, 181);
    }

    String key(String version, List<?> params) throws JsonProcessingException {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(params));
            return "lol:reports:v1:" + version + ":" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    <T> T read(String version, List<?> params, Class<T> type, Supplier<T> source) {
        String token = UUID.randomUUID().toString();
        String lock = null;
        try {
            String key = key(version, params);
            long end = System.nanoTime() + 400_000_000L;
            while (true) {
                String value = redis.get(key);
                if (value != null) {
                    T result = json.readValue(value, type);
                    hits.increment();
                    return result;
                }
                if (lock != null) break; // Recheck after acquisition to close the miss/lock race.
                if (System.nanoTime() - end >= 0) return source.get();
                if ("OK".equals(redis.set(key + ":lock", token, SetParams.setParams().nx().px(3000)))) {
                    lock = key + ":lock";
                } else {
                    Thread.sleep(ThreadLocalRandom.current().nextInt(8, 20));
                }
            }
            loads.increment();
            T result = source.get();
            try {
                redis.setex(key, ttl(result), json.writeValueAsString(result));
            } catch (JedisException | JsonProcessingException failure) {
                pause(); // Return the loaded value even if publication failed.
            }
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return source.get();
        } catch (JedisException | JsonProcessingException failure) {
            pause();
            return source.get();
        } finally {
            if (lock != null) {
                try { redis.eval(UNLOCK, List.of(lock), List.of(token)); }
                catch (JedisException failure) { pause(); }
            }
        }
    }

    public void close() { redis.close(); }
}
