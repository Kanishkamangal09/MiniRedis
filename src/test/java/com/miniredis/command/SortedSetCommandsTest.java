package com.miniredis.command;

import com.miniredis.store.MemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SortedSetCommandsTest {

    private CommandExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new CommandExecutor(new MemoryStore());
    }

    private String run(String line) {
        return executor.execute(line);
    }

    @Test
    void zaddAndZrangeOrderByScore() {
        assertEquals("3", run("ZADD scores 120 amy 95 bob 140 cat"));
        assertEquals("bob amy cat", run("ZRANGE scores 0 -1"));
    }

    @Test
    void zaddUpdatingScoreCountsZero() {
        run("ZADD scores 1 amy");
        assertEquals("0", run("ZADD scores 50 amy"));
        assertEquals("50", run("ZSCORE scores amy"));
    }

    @Test
    void zrangeWithScoresInterleaves() {
        run("ZADD scores 2.5 amy 10 bob");
        assertEquals("amy 2.5 bob 10", run("ZRANGE scores 0 -1 WITHSCORES"));
    }

    @Test
    void zrankAndZscore() {
        run("ZADD scores 120 amy 95 bob");
        assertEquals("0", run("ZRANK scores bob"));
        assertEquals("1", run("ZRANK scores amy"));
        assertEquals("(nil)", run("ZRANK scores nobody"));
        assertEquals("(nil)", run("ZSCORE scores nobody"));
    }

    @Test
    void zremAndZcard() {
        run("ZADD scores 1 a 2 b 3 c");
        assertEquals("2", run("ZREM scores a c x"));
        assertEquals("1", run("ZCARD scores"));
    }

    @Test
    void infinityScoresAreAccepted() {
        run("ZADD s -inf low +inf high 0 mid");
        assertEquals("low -inf mid 0 high inf", run("ZRANGE s 0 -1 WITHSCORES"));
    }

    @Test
    void badScoreAddsNothingAtAll() {
        assertTrue(run("ZADD scores 1 amy notanumber bob").startsWith("ERR"));
        assertEquals("0", run("ZCARD scores"));
        // ^ amy's score was valid, but because bob's was not, NOTHING was
        //   added. All arguments are validated before the store is touched.
    }

    @Test
    void badArgumentsReplyErr() {
        assertTrue(run("ZADD scores 1").startsWith("ERR"));
        assertTrue(run("ZADD scores 1 amy 2").startsWith("ERR"));
        assertTrue(run("ZADD scores NaN amy").startsWith("ERR"));
        assertTrue(run("ZRANGE scores 0 -1 BADOPTION").startsWith("ERR"));
    }
}
