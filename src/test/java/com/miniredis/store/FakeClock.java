package com.miniredis.store;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * A clock for tests that only moves when we tell it to.
 *
 * With this, "wait 10 seconds" becomes clock.advanceMillis(10_000): the test
 * runs in microseconds and is 100% deterministic. Tests that call
 * Thread.sleep are slow and randomly fail on busy machines; this avoids both.
 */
public class FakeClock extends Clock {
// ^ Clock is abstract: it declares methods without bodies and forces
//   subclasses to supply them. The three below are the required ones.

    private long nowMillis;

    public FakeClock(long startMillis) {
        this.nowMillis = startMillis;
    }

    /** Moves time forward. */
    public void advanceMillis(long millis) {
        nowMillis += millis;
    }

    @Override
    public long millis() {
    // ^ The only method MemoryStore actually calls. Overriding it directly
    //   keeps the fake simple.
        return nowMillis;
    }

    @Override
    public Instant instant() {
        return Instant.ofEpochMilli(nowMillis);
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
        // ^ We never care about time zones; milliseconds since epoch are
        //   zone-independent.
    }
}
