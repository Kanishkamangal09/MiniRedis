package com.miniredis.command;

import com.miniredis.protocol.Reply;
import com.miniredis.store.FakeClock;
import com.miniredis.store.MemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link CommandExecutor}. These go through the full text path
 * (parse + execute) because that is what the server will do.
 */
class CommandExecutorTest {

    private FakeClock clock;
    private MemoryStore store;
    private CommandExecutor executor;

    @BeforeEach
    void setUp() {
        clock = new FakeClock(0);
        store = new MemoryStore(clock);
        executor = new CommandExecutor(store);
        // ^ We keep a reference to the store so tests can look inside it and
        //   confirm the executor really changed it, not just replied nicely.
    }

    // ---------- happy paths ----------

    @Test
    void pingRepliesPong() {
        assertEquals("PONG", executor.execute("PING"));
    }

    @Test
    void setStoresValueAndRepliesOk() {
        assertEquals("OK", executor.execute("SET name alice"));
        assertEquals("alice", store.get("name"));
    }

    @Test
    void getReturnsStoredValue() {
        executor.execute("SET name alice");
        assertEquals("alice", executor.execute("GET name"));
    }

    @Test
    void getRepliesNilForMissingKey() {
        assertEquals("(nil)", executor.execute("GET nothing"));
    }

    @Test
    void delRepliesOneWhenRemovedAndZeroWhenMissing() {
        executor.execute("SET name alice");
        assertEquals("1", executor.execute("DEL name"));
        assertEquals("0", executor.execute("DEL name"));
        // ^ Second DEL of the same key: nothing left to remove.
    }

    @Test
    void existsRepliesOneOrZero() {
        assertEquals("0", executor.execute("EXISTS name"));
        executor.execute("SET name alice");
        assertEquals("1", executor.execute("EXISTS name"));
    }

    @Test
    void dbsizeRepliesNumberOfKeys() {
        assertEquals("0", executor.execute("DBSIZE"));
        executor.execute("SET a 1");
        executor.execute("SET b 2");
        assertEquals("2", executor.execute("DBSIZE"));
        executor.execute("DEL a");
        assertEquals("1", executor.execute("DBSIZE"));
    }

    @Test
    void dbsizeRejectsArguments() {
        assertTrue(executor.execute("DBSIZE extra").startsWith("ERR"));
    }

    @Test
    void commandNamesAreCaseInsensitive() {
        assertEquals("OK", executor.execute("set name alice"));
        assertEquals("alice", executor.execute("Get name"));
    }

    // ---------- expiration commands ----------

    @Test
    void setWithExExpiresAfterSeconds() {
        assertEquals("OK", executor.execute("SET k v EX 10"));
        clock.advanceMillis(9_000);
        assertEquals("v", executor.execute("GET k"));
        clock.advanceMillis(1_000);
        assertEquals("(nil)", executor.execute("GET k"));
    }

    @Test
    void exKeywordIsCaseInsensitive() {
        assertEquals("OK", executor.execute("SET k v ex 10"));
        assertEquals("10", executor.execute("TTL k"));
    }

    @Test
    void expireAndTtlWorkTogether() {
        executor.execute("SET k v");
        assertEquals("-1", executor.execute("TTL k"));
        assertEquals("1", executor.execute("EXPIRE k 30"));
        assertEquals("30", executor.execute("TTL k"));
        clock.advanceMillis(10_500);
        assertEquals("20", executor.execute("TTL k"));
        // ^ 19.5 s left, rounded UP to 20.
    }

    @Test
    void ttlIsMinusTwoForMissingKey() {
        assertEquals("-2", executor.execute("TTL nothing"));
    }

    @Test
    void expireRepliesZeroForMissingKey() {
        assertEquals("0", executor.execute("EXPIRE nothing 10"));
    }

    @Test
    void badTtlValuesReplyErr() {
        assertTrue(executor.execute("SET k v EX abc").startsWith("ERR"));
        assertTrue(executor.execute("SET k v EX 0").startsWith("ERR"));
        assertTrue(executor.execute("SET k v EX -5").startsWith("ERR"));
        assertTrue(executor.execute("EXPIRE k notanumber").startsWith("ERR"));
        assertTrue(executor.execute("SET k v PX 10").startsWith("ERR"));
        // ^ PX (milliseconds) is a real Redis option we do NOT support.
        assertTrue(executor.execute("SET k v EX").startsWith("ERR"));
    }

    // ---------- PEXPIREAT (Phase 7) ----------

    @Test
    void pexpireatExpiresAtAbsoluteTime() {
        executor.execute("SET k v");
        assertEquals("1", executor.execute("PEXPIREAT k 5000"));
        // ^ The FakeClock in this test starts at 0, so 5000 ms is 5 s from now.
        assertEquals("5", executor.execute("TTL k"));
        assertEquals("0", executor.execute("PEXPIREAT missing 5000"));
        assertTrue(executor.execute("PEXPIREAT k -1").startsWith("ERR"));
    }

    // ---------- Phase 8: typed replies ----------

    @Test
    void echoReturnsItsArgument() {
        assertEquals(Reply.bulk("hello world"), executor.execute(List.of("ECHO", "hello world")));
    }

    @Test
    void repliesKeepTheirType() {
        assertEquals(Reply.OK, executor.execute(List.of("SET", "n", "5")));
        assertEquals(Reply.bulk("5"), executor.execute(List.of("GET", "n")));
        // ^ GET returns the STRING "5" (a bulk string)...
        assertEquals(Reply.integer(6), executor.execute(List.of("INCR", "n")));
        // ^ ...INCR returns the NUMBER 6 (an integer reply). Same text, different types.
        assertEquals(Reply.simple("string"), executor.execute(List.of("TYPE", "n")));
    }

    @Test
    void storedValueThatLooksLikeNilIsStillABulkString() {
        executor.execute(List.of("SET", "k", "(nil)"));
        assertEquals(Reply.bulk("(nil)"), executor.execute(List.of("GET", "k")));
        assertEquals(Reply.NIL, executor.execute(List.of("GET", "missing")));
        // ^ The old text protocol could not tell these apart. RESP can.
    }

    @Test
    void errorsAreErrorReplies() {
        assertEquals(new Reply.ErrorReply("ERR unknown command 'NOPE'"), executor.execute(List.of("nope")));
    }

    // ---------- INCR ----------

    @Test
    void incrStartsAtOneAndCountsUp() {
        assertEquals("1", executor.execute("INCR n"));
        assertEquals("2", executor.execute("INCR n"));
        assertEquals("2", executor.execute("GET n"));
    }

    @Test
    void incrOnExistingNumberContinuesFromIt() {
        executor.execute("SET n 41");
        assertEquals("42", executor.execute("INCR n"));
    }

    @Test
    void incrOnNonIntegerRepliesErr() {
        executor.execute("SET n hello");
        assertTrue(executor.execute("INCR n").startsWith("ERR"));
        assertEquals("hello", executor.execute("GET n"));
        // ^ A failed INCR must not damage the existing value.
    }

    @Test
    void incrKeepsExistingExpiry() {
        executor.execute("SET n 1 EX 10");
        executor.execute("INCR n");
        assertEquals("10", executor.execute("TTL n"));
    }

    // ---------- error paths: must REPLY with ERR, never throw ----------

    @Test
    void unknownCommandRepliesErr() {
        String reply = executor.execute("FLY away");
        assertTrue(reply.startsWith("ERR"), "reply was: " + reply);
        // ^ assertTrue takes an optional third argument: a message shown only
        //   if the assertion fails. Useful when the boolean alone would be
        //   uninformative.
        assertTrue(reply.contains("FLY"));
    }

    @Test
    void wrongArgumentCountRepliesErr() {
        assertTrue(executor.execute("SET onlykey").startsWith("ERR"));
        assertTrue(executor.execute("GET").startsWith("ERR"));
        assertTrue(executor.execute("DEL a b").startsWith("ERR"));
        assertTrue(executor.execute("PING extra").startsWith("ERR"));
    }

    @Test
    void emptyLineRepliesErr() {
        assertTrue(executor.execute("").startsWith("ERR"));
    }

    @Test
    void errorDoesNotChangeStore() {
        executor.execute("SET a b c");
        // ^ Three args: rejected. Nothing should have been stored.
        assertEquals(0, store.size());
    }

    // ---------- construction ----------

    @Test
    void rejectsNullStore() {
        assertThrows(IllegalArgumentException.class, () -> new CommandExecutor(null));
    }
}
