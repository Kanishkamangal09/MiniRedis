package com.miniredis.command;

import com.miniredis.store.MemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SetCommandsTest {

    private CommandExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new CommandExecutor(new MemoryStore());
    }

    private String run(String line) {
        return executor.execute(line);
    }

    @Test
    void saddCountsOnlyNewMembers() {
        assertEquals("2", run("SADD colors red blue"));
        assertEquals("1", run("SADD colors blue green"));
        assertEquals("3", run("SCARD colors"));
    }

    @Test
    void sismemberRepliesOneOrZero() {
        run("SADD colors red");
        assertEquals("1", run("SISMEMBER colors red"));
        assertEquals("0", run("SISMEMBER colors pink"));
        assertEquals("0", run("SISMEMBER nothing red"));
    }

    @Test
    void smembersReturnsAllMembersInAnyOrder() {
        run("SADD colors red blue green");
        Set<String> members = Set.of(run("SMEMBERS colors").split(" "));
        // ^ Sets have no order, so compare as a Set, not as a string.
        assertEquals(Set.of("red", "blue", "green"), members);
    }

    @Test
    void sremCountsRemovedAndDeletesEmptySet() {
        run("SADD colors red blue");
        assertEquals("1", run("SREM colors red pink"));
        assertEquals("1", run("SREM colors blue"));
        assertEquals("0", run("EXISTS colors"));
    }

    @Test
    void smembersOnMissingKeyIsEmptyArray() {
        assertEquals("(empty array)", run("SMEMBERS nothing"));
    }

    @Test
    void badArgumentsReplyErr() {
        assertTrue(run("SADD colors").startsWith("ERR"));
        assertTrue(run("SISMEMBER colors").startsWith("ERR"));
    }
}
