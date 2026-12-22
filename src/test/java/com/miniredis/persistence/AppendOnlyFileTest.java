package com.miniredis.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The file mechanics on their own: no store, no commands. */
class AppendOnlyFileTest {

    @TempDir
    Path dir;
    // ^ JUnit creates a fresh empty folder for each test, puts its path here,
    //   and deletes it afterwards. Tests never touch your real data/ folder.

    private Path file() {
        return dir.resolve("test.aof");
    }

    /** "SET a 1" -> [SET, a, 1]. Only for test values without spaces. */
    private static List<String> cmd(String line) {
        return Arrays.asList(line.split(" "));
    }

    private static List<List<String>> cmds(String... lines) {
        return Arrays.stream(lines).map(AppendOnlyFileTest::cmd).toList();
    }

    @Test
    void loadOfMissingFileIsEmpty() throws IOException {
        assertEquals(List.of(), AppendOnlyFile.load(file()));
    }

    @Test
    void appendedCommandsCanBeLoadedBack() throws IOException {
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.ALWAYS)) {
            aof.append(cmds("SET a 1", "SET b 2"));
            aof.append(cmds("DEL a"));
        }
        assertEquals(cmds("SET a 1", "SET b 2", "DEL a"), AppendOnlyFile.load(file()));
    }

    @Test
    void fileIsRespEncoded() throws IOException {
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO)) {
            aof.append(List.of(List.of("SET", "k", "a b")));
        }
        assertEquals("*3\r\n$3\r\nSET\r\n$1\r\nk\r\n$3\r\na b\r\n", Files.readString(file()));
        // ^ The same bytes redis-cli would send over the network.
    }

    @Test
    void valuesWithNewlinesRoundTrip() throws IOException {
        List<String> command = List.of("SET", "k", "line1\nline2\r\n");
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO)) {
            aof.append(List.of(command));
        }
        assertEquals(List.of(command), AppendOnlyFile.load(file()));
    }

    @Test
    void reopeningAppendsInsteadOfOverwriting() throws IOException {
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO)) {
            aof.append(cmds("SET a 1"));
        }
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO)) {
            aof.append(cmds("SET b 2"));
        }
        assertEquals(cmds("SET a 1", "SET b 2"), AppendOnlyFile.load(file()));
    }

    @Test
    void createsMissingParentFolders() throws IOException {
        Path nested = dir.resolve("a/b/c/test.aof");
        try (AppendOnlyFile aof = AppendOnlyFile.open(nested, FsyncPolicy.NO)) {
            aof.append(cmds("SET a 1"));
        }
        assertTrue(Files.exists(nested));
    }

    @Test
    void tornLastCommandIsDroppedAndFileRepaired() throws IOException {
        String complete = "*3\r\n$3\r\nSET\r\n$1\r\na\r\n$1\r\n1\r\n";
        Files.writeString(file(), complete + "*3\r\n$3\r\nSET\r\n$1\r\nb\r\n$5\r\nhal", StandardCharsets.UTF_8);
        // ^ Simulates a crash halfway through writing the second command.
        assertEquals(cmds("SET a 1"), AppendOnlyFile.load(file()));
        assertEquals(complete, Files.readString(file()));
        // ^ The fragment is gone from the file itself, not just ignored...
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO)) {
            aof.append(cmds("SET d 4"));
        }
        assertEquals(cmds("SET a 1", "SET d 4"), AppendOnlyFile.load(file()));
        // ^ ...so the next append starts cleanly.
    }

    @Test
    void tornInsideMultiByteCharacterIsRepaired() throws IOException {
        byte[] complete = "*1\r\n$4\r\nPING\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] partial = "*2\r\n$4\r\nECHO\r\n$2\r\né".getBytes(StandardCharsets.UTF_8);
        // ^ "é" is two bytes. We cut the file between them.
        byte[] damaged = new byte[complete.length + partial.length - 1];
        System.arraycopy(complete, 0, damaged, 0, complete.length);
        System.arraycopy(partial, 0, damaged, complete.length, partial.length - 1);
        Files.write(file(), damaged);
        assertEquals(cmds("PING"), AppendOnlyFile.load(file()));
        assertEquals(complete.length, Files.size(file()));
    }

    @Test
    void corruptionInTheMiddleFailsLoudly() throws IOException {
        Files.writeString(file(), "*1\r\n$4\r\nPING\r\n*1\r\n:9\r\n*1\r\n$4\r\nPING\r\n");
        // ^ The middle command has an integer where a bulk string must be.
        //   That is not a torn write; something damaged the file.
        IOException e = assertThrows(IOException.class, () -> AppendOnlyFile.load(file()));
        assertTrue(e.getMessage().contains("corrupt at byte 14"), e.getMessage());
    }

    @Test
    void phase7PlainTextFormatStillLoads() throws IOException {
        Files.writeString(file(), "SET a 1\nRPUSH l x y\n");
        assertEquals(cmds("SET a 1", "RPUSH l x y"), AppendOnlyFile.load(file()));
    }

    @Test
    void rewriteReplacesContentsAndLaterAppendsGoToNewFile() throws IOException {
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO)) {
            aof.append(cmds("INCR n", "INCR n", "INCR n"));
            aof.rewrite(cmds("SET n 3"));
            aof.append(cmds("INCR n"));
            // ^ If rewrite() forgot to reopen the file, this command would go
            //   to the old, replaced file and be lost.
        }
        assertEquals(cmds("SET n 3", "INCR n"), AppendOnlyFile.load(file()));
        assertFalse(Files.exists(dir.resolve("test.aof.rewrite.tmp")));
    }

    @Test
    void appendAfterCloseFails() throws IOException {
        AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO);
        aof.close();
        aof.close();
        // ^ Closing twice is allowed...
        assertThrows(IllegalStateException.class, () -> aof.append(cmds("SET a 1")));
        // ^ ...but writing to a closed file is a bug in the caller.
    }

    @Test
    void everySecondPolicyWritesThroughImmediately() throws IOException {
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.EVERY_SECOND)) {
            aof.append(cmds("SET a 1"));
            assertEquals(cmds("SET a 1"), AppendOnlyFile.load(file()));
            // ^ Already readable before close(): every append is flushed to
            //   the OS at once. Only the fsync to disk waits for the timer.
        }
    }

    @Test
    void fsyncPolicyParsesRedisSpellings() {
        assertEquals(FsyncPolicy.ALWAYS, FsyncPolicy.parse("always"));
        assertEquals(FsyncPolicy.EVERY_SECOND, FsyncPolicy.parse("EverySec"));
        assertEquals(FsyncPolicy.NO, FsyncPolicy.parse("no"));
        assertThrows(IllegalArgumentException.class, () -> FsyncPolicy.parse("sometimes"));
    }
}
