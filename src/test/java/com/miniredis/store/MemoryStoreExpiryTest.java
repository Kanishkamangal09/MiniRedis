package com.miniredis.store;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Expiration tests for {@link MemoryStore}, driven by a {@link FakeClock}.
 * Not a single Thread.sleep in this file.
 */
class MemoryStoreExpiryTest {

    private FakeClock clock;
    private MemoryStore store;

    @BeforeEach
    void setUp() {
        clock = new FakeClock(1_000_000);
        // ^ Any starting value works; 1_000_000 is just "some time". The
        //   underscores are legal in Java number literals and only aid reading.
        store = new MemoryStore(clock);
    }

    // ---------- set with ttl ----------

    @Test
    void valueIsVisibleBeforeExpiry() {
        store.set("k", "v", 10_000);
        clock.advanceMillis(9_999);
        assertEquals("v", store.get("k"));
        assertTrue(store.exists("k"));
    }

    @Test
    void valueDisappearsExactlyAtExpiry() {
        store.set("k", "v", 10_000);
        clock.advanceMillis(10_000);
        assertNull(store.get("k"));
        assertFalse(store.exists("k"));
    }

    @Test
    void lazyExpirationRemovesKeyOnRead() {
        store.set("k", "v", 10_000);
        clock.advanceMillis(20_000);
        assertEquals(1, store.size());
        // ^ Nobody has touched the key since it expired, so it is still in the map.
        store.get("k");
        assertEquals(0, store.size());
        // ^ The read noticed the expiry and removed it.
    }

    @Test
    void plainSetRemovesExistingExpiry() {
        store.set("k", "v", 10_000);
        store.set("k", "v2");
        clock.advanceMillis(1_000_000);
        assertEquals("v2", store.get("k"));
        assertEquals(MemoryStore.TTL_NO_EXPIRY, store.ttlMillis("k"));
    }

    @Test
    void setWithTtlRejectsNonPositiveTtl() {
        assertThrows(IllegalArgumentException.class, () -> store.set("k", "v", 0));
        assertThrows(IllegalArgumentException.class, () -> store.set("k", "v", -5));
    }

    // ---------- expire ----------

    @Test
    void expireAddsExpiryToExistingKey() {
        store.set("k", "v");
        assertTrue(store.expire("k", 5_000));
        clock.advanceMillis(5_000);
        assertNull(store.get("k"));
    }

    @Test
    void expireReturnsFalseForMissingKey() {
        assertFalse(store.expire("nope", 5_000));
    }

    @Test
    void expireReturnsFalseForAlreadyExpiredKey() {
        store.set("k", "v", 1_000);
        clock.advanceMillis(1_000);
        assertFalse(store.expire("k", 5_000));
    }

    @Test
    void expireReplacesExistingExpiry() {
        store.set("k", "v", 1_000);
        store.expire("k", 60_000);
        clock.advanceMillis(30_000);
        assertEquals("v", store.get("k"));
    }

    // ---------- ttl ----------

    @Test
    void ttlCountsDown() {
        store.set("k", "v", 10_000);
        assertEquals(10_000, store.ttlMillis("k"));
        clock.advanceMillis(4_000);
        assertEquals(6_000, store.ttlMillis("k"));
    }

    @Test
    void ttlIsMinusOneForKeyWithoutExpiry() {
        store.set("k", "v");
        assertEquals(-1, store.ttlMillis("k"));
    }

    @Test
    void ttlIsMinusTwoForMissingOrExpiredKey() {
        assertEquals(-2, store.ttlMillis("missing"));
        store.set("k", "v", 1_000);
        clock.advanceMillis(1_000);
        assertEquals(-2, store.ttlMillis("k"));
    }

    // ---------- active expiration ----------

    @Test
    void purgeExpiredRemovesOnlyExpiredKeys() {
        store.set("short", "1", 1_000);
        store.set("long", "2", 100_000);
        store.set("forever", "3");
        clock.advanceMillis(1_000);
        assertEquals(1, store.purgeExpired());
        assertEquals(2, store.size());
        assertEquals("2", store.get("long"));
        assertEquals("3", store.get("forever"));
    }

    @Test
    void purgeOnEmptyStoreRemovesNothing() {
        assertEquals(0, store.purgeExpired());
    }

    // ---------- absolute expiry (Phase 7) ----------

    @Test
    void expireAtSetsAbsoluteExpiry() {
        store.set("k", "v");
        assertTrue(store.expireAt("k", 1_005_000));
        assertEquals(1_005_000, store.expiresAt("k"));
        assertEquals(5_000, store.ttlMillis("k"));
    }

    @Test
    void expireAtInThePastDeletesKey() {
        store.set("k", "v");
        assertTrue(store.expireAt("k", 1));
        assertFalse(store.exists("k"));
    }

    @Test
    void expireAtOnMissingKeyReturnsFalse() {
        assertFalse(store.expireAt("nope", 2_000_000));
    }

    @Test
    void expiresAtReportsSpecialValues() {
        assertEquals(MemoryStore.TTL_NO_KEY, store.expiresAt("missing"));
        store.set("k", "v");
        assertEquals(MemoryStore.TTL_NO_EXPIRY, store.expiresAt("k"));
    }

    @Test
    void snapshotSkipsExpiredKeys() {
        store.set("live", "1");
        store.set("dying", "2", 1_000);
        clock.advanceMillis(1_000);
        assertEquals(1, store.snapshot().size());
        assertEquals("live", store.snapshot().get(0).key());
    }

    @Test
    void rejectsNullClock() {
        assertThrows(IllegalArgumentException.class, () -> new MemoryStore(null));
    }
}
