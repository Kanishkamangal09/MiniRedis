package com.miniredis.store;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hammers one MemoryStore from many threads. If the store were a plain
 * HashMap, these tests would fail (or hang) most of the time.
 */
class MemoryStoreConcurrencyTest {

    private static final int THREADS = 10;
    private static final int OPS_PER_THREAD = 1_000;

    /**
     * Runs the same task on THREADS threads, all released at the same instant,
     * and waits for every one to finish. Any exception in a worker is rethrown.
     */
    private static void runInParallel(Runnable task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch startGun = new CountDownLatch(1);
        // ^ A latch is a gate. Every worker waits on it; count-down opens it
        //   for all at once. Without this, early threads could finish before
        //   late ones start and the test would barely overlap at all.
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            futures.add(pool.submit(() -> {
                startGun.await();
                task.run();
                return null;
            }));
            // ^ A Future is a handle to a running task; get() waits for it and
            //   rethrows anything it threw, so worker failures fail the test.
        }
        startGun.countDown();
        for (Future<?> f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    void concurrentIncrementsLoseNothing() throws Exception {
        MemoryStore store = new MemoryStore();
        runInParallel(() -> {
            for (int i = 0; i < OPS_PER_THREAD; i++) {
                store.increment("counter");
            }
        });
        assertEquals(String.valueOf(THREADS * OPS_PER_THREAD), store.get("counter"));
        // ^ 10 x 1000 = 10000, exactly. With get()+put() some increments would
        //   be lost and this would read e.g. 9_341.
    }

    @Test
    void concurrentSetsOnDistinctKeysAreAllStored() throws Exception {
        MemoryStore store = new MemoryStore();
        runInParallel(() -> {
            String prefix = Thread.currentThread().getName();
            for (int i = 0; i < OPS_PER_THREAD; i++) {
                store.set(prefix + ":" + i, "v");
            }
        });
        assertEquals(THREADS * OPS_PER_THREAD, store.size());
    }

    @Test
    void concurrentMixedOperationsDoNotThrow() throws Exception {
        MemoryStore store = new MemoryStore();
        runInParallel(() -> {
            for (int i = 0; i < OPS_PER_THREAD; i++) {
                String key = "k" + (i % 50);
                // ^ Only 50 keys, so threads constantly collide on the same ones.
                store.set(key, "v", 5);
                store.get(key);
                store.expire(key, 5);
                store.exists(key);
                store.ttlMillis(key);
                store.purgeExpired();
                store.delete(key);
            }
        });
        // No assertion on values: the point is that nothing crashed and no
        // ConcurrentModificationException or NullPointerException surfaced.
    }
}
