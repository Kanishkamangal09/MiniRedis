package com.miniredis.command;

import com.miniredis.persistence.AppendOnlyFile;
import com.miniredis.persistence.FsyncPolicy;
import com.miniredis.store.MemoryStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Many threads write at once. Afterwards, replaying the log must produce
 * EXACTLY the same data as the live store. That only holds if the log lists
 * writes in the same order the store applied them.
 */
class PersistenceConcurrencyTest {

    @TempDir
    Path dir;

    @Test
    void replayedStateMatchesLiveStateAfterConcurrentWrites() throws Exception {
        Path file = dir.resolve("appendonly.aof");
        AppendOnlyFile aof = AppendOnlyFile.open(file, FsyncPolicy.NO);
        CommandExecutor live = new CommandExecutor(new MemoryStore(), aof);

        int threads = 8;
        int opsPerThread = 500;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGun = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int id = t;
            futures.add(pool.submit(() -> {
                startGun.await();
                for (int i = 0; i < opsPerThread; i++) {
                    live.execute("SET last t" + id + "-" + i);
                    // ^ Last writer wins: replay must agree on WHO was last.
                    live.execute("RPUSH order t" + id + "-" + i);
                    // ^ The exact interleaving of all threads, recorded in a list.
                    live.execute("INCR counter");
                }
                return null;
            }));
        }
        startGun.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        aof.close();

        CommandExecutor replayed = new CommandExecutor(new MemoryStore());
        replayed.replay(AppendOnlyFile.load(file));

        assertEquals(live.execute("GET last"), replayed.execute("GET last"));
        assertEquals(live.execute("GET counter"), replayed.execute("GET counter"));
        assertEquals(live.execute("LRANGE order 0 -1"), replayed.execute("LRANGE order 0 -1"),
                "list order after replay differs from the live list");
        assertEquals(String.valueOf(threads * opsPerThread), replayed.execute("GET counter"));
    }
}
