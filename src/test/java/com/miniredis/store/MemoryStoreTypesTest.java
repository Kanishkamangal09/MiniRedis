package com.miniredis.store;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How the store manages value types: type checks, creating and deleting
 * collection keys, and how types interact with expiry.
 */
class MemoryStoreTypesTest {

    private FakeClock clock;
    private MemoryStore store;

    @BeforeEach
    void setUp() {
        clock = new FakeClock(0);
        store = new MemoryStore(clock);
    }

    private int lpush(String key, String... values) {
        return store.modify(key, ListValue.class, ListValue::new, l -> l.pushLeft(List.of(values)));
    }

    private String lpop(String key) {
        return store.modify(key, ListValue.class, ListValue::new, ListValue::popLeft);
    }

    // ---------- TYPE ----------

    @Test
    void typeReportsEachKind() {
        store.set("s", "v");
        lpush("l", "a");
        store.modify("set", SetValue.class, SetValue::new, s -> s.add(List.of("a")));
        store.modify("z", SortedSetValue.class, SortedSetValue::new, z -> z.add("a", 1));
        assertEquals("string", store.type("s"));
        assertEquals("list", store.type("l"));
        assertEquals("set", store.type("set"));
        assertEquals("zset", store.type("z"));
        assertEquals("none", store.type("missing"));
    }

    // ---------- WRONGTYPE ----------

    @Test
    void getOnListThrowsWrongType() {
        lpush("l", "a");
        assertThrows(WrongTypeException.class, () -> store.get("l"));
    }

    @Test
    void incrementOnListThrowsWrongType() {
        lpush("l", "a");
        assertThrows(WrongTypeException.class, () -> store.increment("l"));
    }

    @Test
    void listOperationOnStringThrowsAndLeavesStringIntact() {
        store.set("s", "hello");
        assertThrows(WrongTypeException.class, () -> lpush("s", "a"));
        assertEquals("hello", store.get("s"));
    }

    @Test
    void readWithWrongTypeThrows() {
        store.set("s", "hello");
        assertThrows(WrongTypeException.class,
                () -> store.read("s", SetValue.class, SetValue::new, SetValue::size));
    }

    @Test
    void setOverwritesAnyType() {
        lpush("k", "a");
        store.set("k", "now a string");
        assertEquals("string", store.type("k"));
        assertEquals("now a string", store.get("k"));
    }

    @Test
    void genericOperationsWorkOnAnyType() {
        lpush("l", "a");
        assertTrue(store.exists("l"));
        assertTrue(store.expire("l", 1_000));
        assertEquals(1_000, store.ttlMillis("l"));
        assertTrue(store.delete("l"));
        assertFalse(store.exists("l"));
    }

    // ---------- creating and deleting collection keys ----------

    @Test
    void modifyCreatesMissingKey() {
        assertEquals(2, lpush("l", "a", "b"));
        assertTrue(store.exists("l"));
    }

    @Test
    void removingLastElementDeletesKey() {
        lpush("l", "a");
        assertEquals("a", lpop("l"));
        assertFalse(store.exists("l"));
        assertEquals(0, store.size());
        // ^ Redis rule: an empty collection does not exist.
    }

    @Test
    void popOnMissingKeyDoesNotCreateIt() {
        assertNull(lpop("nothing"));
        assertFalse(store.exists("nothing"));
    }

    @Test
    void readOnMissingKeyUsesEmptyValueAndCreatesNothing() {
        int length = store.read("nothing", ListValue.class, ListValue::new, ListValue::size);
        assertEquals(0, length);
        assertEquals(0, store.size());
    }

    // ---------- interaction with expiry ----------

    @Test
    void modifyingKeepsExistingExpiry() {
        lpush("l", "a");
        store.expire("l", 10_000);
        lpush("l", "b");
        assertEquals(10_000, store.ttlMillis("l"));
    }

    @Test
    void expiredCollectionIsReplacedByFreshOne() {
        lpush("l", "old");
        store.expire("l", 1_000);
        clock.advanceMillis(1_000);
        assertEquals(1, lpush("l", "new"));
        // ^ Length 1, not 2: the expired list is gone, a new one was created...
        assertEquals(MemoryStore.TTL_NO_EXPIRY, store.ttlMillis("l"));
        // ^ ...and the new list does not inherit the old expiry.
    }

    @Test
    void expiredKeyOfAnotherTypeDoesNotCauseWrongType() {
        store.set("k", "string", 1_000);
        clock.advanceMillis(1_000);
        assertEquals(1, lpush("k", "a"));
        // ^ The expired string no longer exists, so using the key as a list is fine.
    }
}
