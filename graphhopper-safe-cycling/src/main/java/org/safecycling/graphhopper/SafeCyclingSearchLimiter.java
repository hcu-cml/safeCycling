package org.safecycling.graphhopper;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bounds the number of concurrently running GraphHopper searches. Every flexible (non-CH) search on the
 * Germany graph allocates its own shortest-path tree, so unbounded parallel long searches can exhaust the heap.
 * A request waits at most {@code busyWaitMillis} for its permits and is then rejected with {@code busy}.
 */
public final class SafeCyclingSearchLimiter {
    private final Semaphore semaphore;
    private final int maxPermits;
    private final long busyWaitMillis;

    public SafeCyclingSearchLimiter(int maxPermits, long busyWaitMillis) {
        if (maxPermits < 1) {
            throw new IllegalArgumentException("maxPermits must be >= 1");
        }
        this.semaphore = new Semaphore(maxPermits, true);
        this.maxPermits = maxPermits;
        this.busyWaitMillis = busyWaitMillis;
    }

    public int maxPermits() {
        return maxPermits;
    }

    public int availablePermits() {
        return semaphore.availablePermits();
    }

    /** Acquires {@code min(requested, maxPermits)} permits or throws a {@code busy} API error. */
    public Permit acquire(int requested) {
        int permits = Math.max(1, Math.min(requested, maxPermits));
        boolean acquired;
        try {
            acquired = semaphore.tryAcquire(permits, busyWaitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            acquired = false;
        }
        if (!acquired) {
            throw new SafeCyclingApiException(
                    SafeCyclingApiException.Code.BUSY,
                    "The routing server is busy. Please try again in a moment."
            );
        }
        return new Permit(permits);
    }

    public final class Permit implements AutoCloseable {
        private final int permits;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private Permit(int permits) {
            this.permits = permits;
        }

        public int permits() {
            return permits;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                semaphore.release(permits);
            }
        }
    }
}
