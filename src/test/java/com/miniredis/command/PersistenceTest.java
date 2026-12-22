package com.miniredis.command;

import com.miniredis.persistence.AppendOnlyFile;
import com.miniredis.persistence.FsyncPolicy;
import com.miniredis.protocol.Reply;
import com.miniredis.store.FakeClock;
import com.miniredis.store.MemoryStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Persistence end to end at the executor level: run commands with an
 * append-only file, "restart" (fresh store, load + replay the file), and
 * check the data came back exactly.
 */
class PersistenceTest {

    @TempDir
    Path dir;

    private Path file;
    private FakeClock clock;
    private AppendOnlyFile aof;
    private CommandExecutor executor;

    @BeforeEach
    void setUp() throws IOException {
        file = dir.resolve("appendonly.aof");
        clock = new FakeClock(1_000_000);
        aof = AppendOnlyFile.open(file, FsyncPolicy.NO);
        executor = new CommandExecutor(new MemoryStore(clock), aof);
    }

    /**
     * Simulates a server restart: close the file, build a brand-new empty
     * store, and replay the file into it, exactly as Main does at startup.
     */
    private CommandExecutor restart() throws IOException {
        aof.close();
        CommandExecutor fresh = new CommandExecutor(new MemoryStore(clock));
        fresh.replay(AppendOnlyFile.load(file));
        return fresh;
    }

    /**
     * The commands in the file, each joined into one readable line. Fine for
     * assertions as long as the test values contain no spaces.
     */
    private List<String> fileLines() throws IOException {
        return AppendOnlyFile.load(file).stream().map(words -> String.join(" ", words)).toList();
    }

    // ---------- what gets logged ----------

    @Test
    void writesAreLoggedReadsAreNot() throws IOException {
        executor.execute("SET a 1");
        executor.execute("GET a");
        executor.execute("EXISTS a");
        executor.execute("INCR a");
        assertEquals(List.of("SET a 1", "INCR a"), fileLines());
    }

    @Test
    void failedCommandsAreNotLogged() throws IOException {
        executor.execute("SET s hello");
        executor.execute("INCR s");            // ERR: not an integer
        executor.execute("LPUSH s x");         // WRONGTYPE
        executor.execute("SET onlykey");       // ERR: wrong argument count
        assertEquals(List.of("SET s hello"), fileLines());
    }

    @Test
    void logIsNormalisedToUpperCaseAndSingleSpaces() throws IOException {
        executor.execute("  set   name    alice ");
        assertEquals(List.of("SET name alice"), fileLines());
    }

    @Test
    void relativeExpiryIsLoggedAsAbsoluteTime() throws IOException {
        executor.execute("SET session token EX 10");
        executor.execute("SET other x");
        executor.execute("EXPIRE other 60");
        assertEquals(List.of(
                "SET session token", "PEXPIREAT session 1010000",
                "SET other x", "PEXPIREAT other 1060000"), fileLines());
        // ^ The clock started at 1_000_000 ms; +10 s and +60 s.
    }

    @Test
    void expireOnMissingKeyLogsNothing() throws IOException {
        executor.execute("EXPIRE nothing 10");
        assertEquals(List.of(), fileLines());
    }

    // ---------- restart round trips ----------

    @Test
    void everyDataTypeSurvivesRestart() throws IOException {
        executor.execute("SET name alice");
        executor.execute("INCR visits");
        executor.execute("INCR visits");
        executor.execute("RPUSH jobs a b c");
        executor.execute("LPOP jobs");
        executor.execute("SADD tags red blue");
        executor.execute("ZADD board 2.5 amy 10 bob");
        executor.execute("DEL nothing");

        CommandExecutor after = restart();
        assertEquals("alice", after.execute("GET name"));
        assertEquals("2", after.execute("GET visits"));
        assertEquals("b c", after.execute("LRANGE jobs 0 -1"));
        assertEquals(Set.of("red", "blue"), Set.of(after.execute("SMEMBERS tags").split(" ")));
        assertEquals("amy 2.5 bob 10", after.execute("ZRANGE board 0 -1 WITHSCORES"));
        assertEquals("5", after.execute("DBSIZE"));
    }

    @Test
    void expiryKeepsCountingAcrossRestart() throws IOException {
        executor.execute("SET session token EX 10");
        clock.advanceMillis(4_000);
        CommandExecutor after = restart();
        assertEquals("6", after.execute("TTL session"));
        // ^ 6 s left, not a fresh 10: this is why the log stores absolute time.
        clock.advanceMillis(6_000);
        assertEquals("(nil)", after.execute("GET session"));
    }

    @Test
    void keyThatExpiredWhileServerWasDownIsGone() throws IOException {
        executor.execute("SET session token EX 10");
        clock.advanceMillis(60_000);
        CommandExecutor after = restart();
        assertEquals("0", after.execute("EXISTS session"));
    }

    // ---------- compaction ----------

    @Test
    void rewriteCompactsTheLog() throws IOException {
        for (int i = 0; i < 100; i++) {
            executor.execute("INCR counter");
        }
        executor.execute("RPUSH q a b c");
        executor.execute("LPOP q");
        executor.execute("SET gone x");
        executor.execute("DEL gone");
        assertEquals(104, fileLines().size());
        // ^ 100 INCR + RPUSH + LPOP + SET + DEL = 104 lines of history.

        assertEquals("OK", executor.execute("REWRITEAOF"));
        assertEquals(Set.of("SET counter 100", "RPUSH q b c"), Set.copyOf(fileLines()));
        // ^ 104 lines of history became 2 lines of state. (A Set, because the
        //   rewrite walks a hash map and the key order is not defined.)

        CommandExecutor after = restart();
        assertEquals("100", after.execute("GET counter"));
        assertEquals("b c", after.execute("LRANGE q 0 -1"));
    }

    @Test
    void rewritePreservesEveryTypeAndExpiry() throws IOException {
        executor.execute("SET s v EX 30");
        executor.execute("RPUSH l x y");
        executor.execute("SADD st m");
        executor.execute("ZADD z -inf low 0.1 tiny 1e20 huge");
        executor.rewriteAppendOnlyFile();
        executor.execute("SET after rewrite");
        // ^ Writes after a rewrite must still be appended to the new file.

        CommandExecutor after = restart();
        assertEquals("v", after.execute("GET s"));
        assertEquals("30", after.execute("TTL s"));
        assertEquals("x y", after.execute("LRANGE l 0 -1"));
        assertEquals("1", after.execute("SISMEMBER st m"));
        assertEquals("low -inf tiny 0.1 huge 1.0E20", after.execute("ZRANGE z 0 -1 WITHSCORES"));
        assertEquals("rewrite", after.execute("GET after"));
    }

    @Test
    void rewriteCommandRejectsArguments() {
        assertTrue(executor.execute("REWRITEAOF now").startsWith("ERR"));
    }

    @Test
    void rewriteCommandIsUnknownWithoutPersistence() {
        CommandExecutor memoryOnly = new CommandExecutor(new MemoryStore());
        assertTrue(memoryOnly.execute("REWRITEAOF").startsWith("ERR unknown command"));
    }

    // ---------- corrupt files ----------

    @Test
    void replayFailsLoudlyOnACorruptLine() throws IOException {
        aof.close();
        Files.writeString(file, "SET a 1\nNOTACOMMAND x\nSET b 2\n");
        // ^ Written in the old plain-text format on purpose: it still loads.
        CommandExecutor fresh = new CommandExecutor(new MemoryStore());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> fresh.replay(AppendOnlyFile.load(file)));
        assertTrue(e.getMessage().contains("command 2"), e.getMessage());
        // ^ The error names the exact line, so a human can inspect the file.
    }

    // ---------- Phase 8: RESP-encoded file ----------

    @Test
    void valuesWithSpacesAndNewlinesSurviveRestartAndRewrite() throws IOException {
        executor.execute(List.of("SET", "note", "line one\nline two"));
        executor.execute(List.of("RPUSH", "l", "a b", "c"));
        executor.execute(List.of("ZADD", "z", "1", "first place"));
        CommandExecutor once = restart();
        assertEquals(Reply.bulk("line one\nline two"), once.execute(List.of("GET", "note")));

        aof = AppendOnlyFile.open(file, FsyncPolicy.NO);
        executor = new CommandExecutor(new MemoryStore(clock), aof);
        executor.replay(AppendOnlyFile.load(file));
        executor.rewriteAppendOnlyFile();
        CommandExecutor twice = restart();
        assertEquals(Reply.bulk("line one\nline two"), twice.execute(List.of("GET", "note")));
        assertEquals(Reply.bulkArray(List.of("a b", "c")), twice.execute(List.of("LRANGE", "l", "0", "-1")));
        assertEquals(Reply.bulkArray(List.of("first place")), twice.execute(List.of("ZRANGE", "z", "0", "-1")));
    }

    @Test
    void phase7TextFileIsLoadedAndConvertedToResp() throws IOException {
        aof.close();
        Files.writeString(file, "SET name alice\nRPUSH jobs a b\n");
        // ^ A file exactly as Phase 7 wrote it.
        aof = AppendOnlyFile.open(file, FsyncPolicy.NO);
        executor = new CommandExecutor(new MemoryStore(clock), aof);
        executor.replay(AppendOnlyFile.load(file));
        executor.rewriteAppendOnlyFile();
        assertTrue(Files.readString(file).startsWith("*"), "file should now be RESP");
        CommandExecutor after = restart();
        assertEquals("alice", after.execute("GET name"));
        assertEquals("a b", after.execute("LRANGE jobs 0 -1"));
    }
}
