package com.miniredis.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
    //   and deletes it afterwards. Tests never touch your real data/ folder
    //   and never interfere with each other.

    private Path file() {
        return dir.resolve("test.aof");
    }

    @Test
    void loadOfMissingFileIsEmpty() throws IOException {
        assertEquals(List.of(), AppendOnlyFile.load(file()));
    }

    @Test
    void appendedLinesCanBeLoadedBack() throws IOException {
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.ALWAYS)) {
            aof.append(List.of("SET a 1", "SET b 2"));
            aof.append(List.of("DEL a"));
        }
        assertEquals(List.of("SET a 1", "SET b 2", "DEL a"), AppendOnlyFile.load(file()));
    }

    @Test
    void reopeningAppendsInsteadOfOverwriting() throws IOException {
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO)) {
            aof.append(List.of("SET a 1"));
        }
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO)) {
            aof.append(List.of("SET b 2"));
        }
        assertEquals(List.of("SET a 1", "SET b 2"), AppendOnlyFile.load(file()));
    }

    @Test
    void createsMissingParentFolders() throws IOException {
        Path nested = dir.resolve("a/b/c/test.aof");
        try (AppendOnlyFile aof = AppendOnlyFile.open(nested, FsyncPolicy.NO)) {
            aof.append(List.of("SET a 1"));
        }
        assertTrue(Files.exists(nested));
    }

    @Test
    void incompleteLastLineIsDroppedAndFileRepaired() throws IOException {
        Files.writeString(file(), "SET a 1\nSET b 2\nSET c thr", StandardCharsets.UTF_8);
        // ^ Simulates a crash halfway through writing "SET c three\n".
        assertEquals(List.of("SET a 1", "SET b 2"), AppendOnlyFile.load(file()));
        assertEquals("SET a 1\nSET b 2\n", Files.readString(file()));
        // ^ The fragment is gone from the file itself, not just ignored...
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO)) {
            aof.append(List.of("SET d 4"));
        }
        assertEquals(List.of("SET a 1", "SET b 2", "SET d 4"), AppendOnlyFile.load(file()));
        // ^ ...so the next append starts on a clean line instead of producing
        //   the corrupt line "SET c thrSET d 4".
    }

    @Test
    void fileWithOnlyAFragmentLoadsAsEmpty() throws IOException {
        Files.writeString(file(), "SET a", StandardCharsets.UTF_8);
        assertEquals(List.of(), AppendOnlyFile.load(file()));
        assertEquals(0, Files.size(file()));
    }

    @Test
    void truncationInsideMultiByteCharacterIsRepaired() throws IOException {
        byte[] complete = "SET a 1\n".getBytes(StandardCharsets.UTF_8);
        byte[] partial = "SET b é".getBytes(StandardCharsets.UTF_8);
        // ^ "é" is two bytes in UTF-8. We will cut it in half.
        byte[] damaged = new byte[complete.length + partial.length - 1];
        System.arraycopy(complete, 0, damaged, 0, complete.length);
        System.arraycopy(partial, 0, damaged, complete.length, partial.length - 1);
        Files.write(file(), damaged);
        assertEquals(List.of("SET a 1"), AppendOnlyFile.load(file()));
    }

    @Test
    void rewriteReplacesContentsAndLaterAppendsGoToNewFile() throws IOException {
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO)) {
            aof.append(List.of("INCR n", "INCR n", "INCR n"));
            aof.rewrite(List.of("SET n 3"));
            aof.append(List.of("INCR n"));
            // ^ If rewrite() forgot to reopen the file, this line would go to
            //   the old, replaced file and be lost.
        }
        assertEquals(List.of("SET n 3", "INCR n"), AppendOnlyFile.load(file()));
        assertFalse(Files.exists(dir.resolve("test.aof.rewrite.tmp")));
    }

    @Test
    void appendAfterCloseFails() throws IOException {
        AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.NO);
        aof.close();
        aof.close();
        // ^ Closing twice is allowed...
        assertThrows(IllegalStateException.class, () -> aof.append(List.of("SET a 1")));
        // ^ ...but writing to a closed file is a bug in the caller.
    }

    @Test
    void everySecondPolicyWritesThroughImmediately() throws IOException {
        try (AppendOnlyFile aof = AppendOnlyFile.open(file(), FsyncPolicy.EVERY_SECOND)) {
            aof.append(List.of("SET a 1"));
            assertEquals(List.of("SET a 1"), AppendOnlyFile.load(file()));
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
