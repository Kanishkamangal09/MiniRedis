package com.miniredis.store;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExpirationSweeperTest {

    @Test
    void sweepRemovesExpiredKeys() {
        FakeClock clock = new FakeClock(0);
        MemoryStore store = new MemoryStore(clock);
        ExpirationSweeper sweeper = new ExpirationSweeper(store, 1_000);
        store.set("a", "1", 10);
        store.set("b", "2");
        clock.advanceMillis(10);
        assertEquals(1, sweeper.sweep());
        assertEquals(1, store.size());
    }

    @Test
    void scheduledSweepRunsInBackground() throws InterruptedException {
        FakeClock clock = new FakeClock(0);
        MemoryStore store = new MemoryStore(clock);
        ExpirationSweeper sweeper = new ExpirationSweeper(store, 10);
        // ^ 10 ms interval: short enough to observe, but this test still
        //   touches real time, so it is the one place we have to wait.
        store.set("a", "1", 1);
        clock.advanceMillis(1);
        sweeper.start();
        try {
            long deadline = System.currentTimeMillis() + 2_000;
            while (store.size() > 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(5);
                // ^ Poll with a deadline instead of a fixed sleep: finishes as
                //   soon as the sweeper has run, and fails clearly if it never does.
            }
            assertEquals(0, store.size());
        } finally {
            sweeper.stop();
        }
    }

    @Test
    void rejectsBadArguments() {
        MemoryStore store = new MemoryStore();
        assertThrows(IllegalArgumentException.class, () -> new ExpirationSweeper(null, 1));
        assertThrows(IllegalArgumentException.class, () -> new ExpirationSweeper(store, 0));
    }
}
