package com.miniredis.store;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Active expiration: runs {@link MemoryStore#purgeExpired()} on a fixed
 * interval in a background thread, so expired keys nobody reads are still
 * reclaimed.
 *
 * Kept separate from the server so the server knows nothing about storage
 * internals, and from the store so the store stays a plain data structure
 * with no threads of its own.
 */
public class ExpirationSweeper {

    private final MemoryStore store;
    private final long intervalMillis;
    private ScheduledExecutorService scheduler;

    public ExpirationSweeper(MemoryStore store, long intervalMillis) {
        if (store == null) {
            throw new IllegalArgumentException("store must not be null");
        }
        if (intervalMillis <= 0) {
            throw new IllegalArgumentException("interval must be positive");
        }
        this.store = store;
        this.intervalMillis = intervalMillis;
    }

    /** Starts sweeping. Calling it twice is an error. */
    public void start() {
        if (scheduler != null) {
            throw new IllegalStateException("sweeper already started");
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "miniredis-sweeper");
            t.setDaemon(true);
            // ^ A DAEMON thread does not keep the JVM alive. If everything
            //   else has finished, the program may exit even though this
            //   thread is still scheduled. Right for housekeeping work.
            return t;
        });
        // ^ A ScheduledExecutorService is a thread pool that can run tasks
        //   later or repeatedly. The lambda is a ThreadFactory: it lets us name
        //   the thread (visible in thread dumps) and mark it daemon.
        scheduler.scheduleAtFixedRate(this::sweep, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
        // ^ Run sweep() after an initial delay, then every interval.
    }

    /** Stops sweeping. Safe to call more than once. */
    public void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    /** One sweep, callable directly (tests, or a future MANUAL command). */
    public int sweep() {
        try {
            return store.purgeExpired();
        } catch (RuntimeException e) {
            // If a scheduled task throws, the scheduler silently cancels all
            // future runs. Never let that happen for a cleanup job.
            System.err.println("expiration sweep failed: " + e);
            return 0;
        }
    }
}
