package com.miniredis.command;

import com.miniredis.store.MemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListCommandsTest {

    private CommandExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new CommandExecutor(new MemoryStore());
    }

    private String run(String line) {
        return executor.execute(line);
    }

    @Test
    void lpushRepliesNewLengthAndPrepends() {
        assertEquals("3", run("LPUSH l a b c"));
        assertEquals("c b a", run("LRANGE l 0 -1"));
    }

    @Test
    void rpushAppends() {
        run("RPUSH l a b");
        assertEquals("3", run("RPUSH l c"));
        assertEquals("a b c", run("LRANGE l 0 -1"));
    }

    @Test
    void rpushAndLpopBehaveAsAQueue() {
        run("RPUSH jobs first second");
        assertEquals("first", run("LPOP jobs"));
        assertEquals("second", run("LPOP jobs"));
        assertEquals("(nil)", run("LPOP jobs"));
    }

    @Test
    void rpopTakesFromTheTail() {
        run("RPUSH l a b c");
        assertEquals("c", run("RPOP l"));
    }

    @Test
    void llenCountsAndIsZeroForMissingKey() {
        assertEquals("0", run("LLEN l"));
        run("RPUSH l a b");
        assertEquals("2", run("LLEN l"));
    }

    @Test
    void lrangeOnMissingKeyIsEmptyArray() {
        assertEquals("(empty array)", run("LRANGE nothing 0 -1"));
    }

    @Test
    void poppingLastElementDeletesKey() {
        run("RPUSH l a");
        run("LPOP l");
        assertEquals("0", run("EXISTS l"));
        assertEquals("none", run("TYPE l"));
    }

    @Test
    void badArgumentsReplyErr() {
        assertTrue(run("LPUSH l").startsWith("ERR"));
        assertTrue(run("LPOP").startsWith("ERR"));
        assertTrue(run("LRANGE l 0").startsWith("ERR"));
        assertTrue(run("LRANGE l zero -1").startsWith("ERR"));
    }
}
