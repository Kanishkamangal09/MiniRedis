package com.miniredis.command;

import com.miniredis.store.MemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TYPE and WRONGTYPE: how the commands react to keys of different types. */
class TypeCommandsTest {

    private CommandExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new CommandExecutor(new MemoryStore());
    }

    private String run(String line) {
        return executor.execute(line);
    }

    @Test
    void typeReportsEachKind() {
        run("SET s v");
        run("LPUSH l a");
        run("SADD st a");
        run("ZADD z 1 a");
        assertEquals("string", run("TYPE s"));
        assertEquals("list", run("TYPE l"));
        assertEquals("set", run("TYPE st"));
        assertEquals("zset", run("TYPE z"));
        assertEquals("none", run("TYPE missing"));
    }

    @Test
    void wrongTypeRepliesWithWrongTypeError() {
        run("SET s v");
        run("LPUSH l a");
        assertEquals("WRONGTYPE Operation against a key holding the wrong kind of value",
                run("LPUSH s x"));
        assertTrue(run("GET l").startsWith("WRONGTYPE"));
        assertTrue(run("INCR l").startsWith("WRONGTYPE"));
        assertTrue(run("SADD l x").startsWith("WRONGTYPE"));
        assertTrue(run("ZRANGE s 0 -1").startsWith("WRONGTYPE"));
    }

    @Test
    void wrongTypeLeavesValueUnchanged() {
        run("SET s v");
        run("LPUSH s x");
        assertEquals("v", run("GET s"));
    }

    @Test
    void connectionKeepsWorkingAfterWrongType() {
        run("SET s v");
        run("LPUSH s x");
        assertEquals("PONG", run("PING"));
    }
}
