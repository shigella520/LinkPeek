package io.github.shigella520.linkpeek.server.service;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Sliding one-minute window over upstream fetches started by content reads. Each permit is the start time
 * of one fetch; a limit of 0 or less disables the limiter.
 */
final class ColdFetchRateLimiter {
    private static final long WINDOW_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final int limit;
    private final LongSupplier nanoTime;
    private final ArrayDeque<Long> starts = new ArrayDeque<>();

    ColdFetchRateLimiter(int limit) {
        this(limit, System::nanoTime);
    }

    ColdFetchRateLimiter(int limit, LongSupplier nanoTime) {
        this.limit = limit;
        this.nanoTime = nanoTime;
    }

    synchronized boolean tryAcquire() {
        if (limit <= 0) {
            return true;
        }
        long now = nanoTime.getAsLong();
        while (!starts.isEmpty() && now - starts.peekFirst() >= WINDOW_NANOS) {
            starts.pollFirst();
        }
        if (starts.size() >= limit) {
            return false;
        }
        starts.addLast(now);
        return true;
    }
}
