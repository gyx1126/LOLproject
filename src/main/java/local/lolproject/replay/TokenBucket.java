package local.lolproject.replay;

import java.util.function.LongSupplier;

/** Fixed memory, no refill thread. Tokens pay for submissions, not execution time. */
final class TokenBucket {
    private final int capacity;
    private final long nanosPerToken;
    private final LongSupplier clock;
    private long last;
    private double tokens;

    TokenBucket(int capacity, long nanosPerToken, LongSupplier clock) {
        if (capacity < 1 || nanosPerToken < 1) throw new IllegalArgumentException();
        this.capacity = capacity;
        this.nanosPerToken = nanosPerToken;
        this.clock = clock;
        tokens = capacity;
        last = clock.getAsLong();
    }

    synchronized boolean take() {
        long now = clock.getAsLong();
        tokens = Math.min(capacity, tokens + (double) (now - last) / nanosPerToken);
        last = now;
        if (tokens < 1) return false;
        tokens--;
        return true;
    }
}
