package com.miniredis.persistence;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The append-only file (AOF): a log of every write command, one per line.
 *
 * <pre>
 *   SET name alice
 *   RPUSH jobs email resize
 *   PEXPIREAT session 1766412345000
 *   INCR visits
 * </pre>
 *
 * Replaying the lines in order rebuilds the exact same data. This class only
 * handles the FILE: appending, reading back, crash repair and atomic rewrite.
 * It knows nothing about what the commands mean.
 *
 * Why "append-only"? Appending to the end of a file is the cheapest and safest
 * write there is. Existing bytes are never modified, so a crash can only ever
 * damage the very last line, and {@link #load} repairs exactly that case.
 */
public final class AppendOnlyFile implements Closeable {
// ^ Closeable means "has a close() method", which lets it be used in
//   try-with-resources like sockets and streams.

    private final Path path;
    private final FsyncPolicy policy;
    private FileChannel channel;
    private BufferedWriter writer;
    private ScheduledExecutorService fsyncTimer;
    private boolean closed;

    private AppendOnlyFile(Path path, FsyncPolicy policy) throws IOException {
        this.path = path;
        this.policy = policy;
        openWriter();
        if (policy == FsyncPolicy.EVERY_SECOND) {
            fsyncTimer = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "miniredis-aof-fsync");
                t.setDaemon(true);
                return t;
            });
            fsyncTimer.scheduleAtFixedRate(this::fsyncQuietly, 1, 1, TimeUnit.SECONDS);
        }
    }

    /**
     * Opens the file for appending, creating it and its folder if needed.
     * Call {@link #load} FIRST if you want the existing contents.
     */
    public static AppendOnlyFile open(Path path, FsyncPolicy policy) throws IOException {
    // ^ A static "factory method" instead of a public constructor. It reads
    //   well at the call site (AppendOnlyFile.open(...)) and lets the
    //   constructor stay private.
        if (path == null || policy == null) {
            throw new IllegalArgumentException("path and policy must not be null");
        }
        return new AppendOnlyFile(path, policy);
    }

    /**
     * Reads every complete line of an existing file. A missing file means an
     * empty database.
     *
     * CRASH REPAIR: if the process died in the middle of writing a line, the
     * file ends with a partial line and no newline, e.g. "SET name ali". That
     * line must not be replayed: it would store the wrong value. So it is
     * dropped, and the file is cut back to the last complete line so the next
     * append starts on a clean line instead of being glued onto the fragment.
     *
     * @return the complete lines, in order
     */
    public static List<String> load(Path path) throws IOException {
        if (!Files.exists(path)) {
            return List.of();
        }
        byte[] bytes = Files.readAllBytes(path);
        int end = bytes.length;
        while (end > 0 && bytes[end - 1] != '\n') {
            end--;
        }
        // ^ Walk backwards from the end to just after the last newline.
        //   We search BYTES, not characters, on purpose: a crash can cut a
        //   multi-byte UTF-8 character in half, and decoding that would fail.
        //   The newline byte (10) never appears inside a multi-byte UTF-8
        //   character, so searching for it in raw bytes is always safe.
        if (end < bytes.length) {
            System.err.println("warning: " + path + " ends with an incomplete line ("
                    + (bytes.length - end) + " bytes), probably from a crash; dropping it");
            try (FileChannel ch = FileChannel.open(path, StandardOpenOption.WRITE)) {
                ch.truncate(end);
                // ^ truncate(n) cuts the file down to exactly n bytes.
            }
        }
        if (end == 0) {
            return List.of();
        }
        String text = new String(bytes, 0, end, StandardCharsets.UTF_8);
        return List.of(text.substring(0, text.length() - 1).split("\n", -1));
        // ^ Strip the final newline, then split. The -1 keeps empty strings,
        //   so a blank line in the file becomes an empty entry that replay
        //   reports as corrupt instead of silently skipping it.
    }

    /**
     * Appends lines, then makes them durable according to the fsync policy.
     *
     * @throws PersistenceException if the write fails (disk full, ...)
     */
    public synchronized void append(List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        ensureOpen();
        try {
            for (String line : lines) {
                writer.write(line);
                writer.write('\n');
            }
            writer.flush();
            // ^ flush() hands the bytes to the OS. From here on they survive
            //   a crash of OUR process. (Not yet a power loss: see FsyncPolicy.)
            if (policy == FsyncPolicy.ALWAYS) {
                channel.force(false);
                // ^ fsync: wait until the bytes are physically on disk. The
                //   false means "file contents only, not metadata like the
                //   modification time", which is a bit faster.
            }
        } catch (IOException e) {
            throw new PersistenceException("could not write to append-only file", e);
        }
    }

    /**
     * Atomically replaces the whole file with new contents. Used to compact
     * the log: 1000 lines of "INCR visits" become one line "SET visits 1000".
     *
     * Safe against crashes at ANY moment, thanks to write-then-rename:
     * <ol>
     *   <li>Write everything to a temporary file next to the real one.</li>
     *   <li>fsync the temporary file.</li>
     *   <li>Rename it over the real file. A rename within one folder is
     *       ATOMIC: anyone looking sees either the complete old file or the
     *       complete new file, never a half-written mix.</li>
     * </ol>
     * A crash during step 1 or 2 leaves the old file untouched.
     */
    public synchronized void rewrite(List<String> lines) {
        ensureOpen();
        Path tmp = path.resolveSibling(path.getFileName() + ".rewrite.tmp");
        // ^ resolveSibling: same folder, different file name. It must be the
        //   same folder (same disk) for the rename to be atomic.
        try {
            try (FileChannel tmpChannel = FileChannel.open(tmp, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                 BufferedWriter tmpWriter = new BufferedWriter(
                         Channels.newWriter(tmpChannel, StandardCharsets.UTF_8))) {
                for (String line : lines) {
                    tmpWriter.write(line);
                    tmpWriter.write('\n');
                }
                tmpWriter.flush();
                tmpChannel.force(false);
            }
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            writer.close();
            openWriter();
            // ^ Why reopen? Our open channel points at the OLD file's data on
            //   disk, not at the name. After the rename, the name refers to
            //   the new file, while our channel would still write into the
            //   old, now-nameless one, and those writes would be lost. Opening
            //   again attaches us to the new file.
        } catch (IOException e) {
            throw new PersistenceException("could not rewrite append-only file", e);
        }
    }

    /** Flushes, fsyncs and closes the file. Safe to call more than once. */
    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        if (fsyncTimer != null) {
            fsyncTimer.shutdownNow();
        }
        writer.flush();
        channel.force(false);
        writer.close();
        // ^ Closing the writer also closes the channel underneath it.
    }

    public Path path() {
        return path;
    }

    // ---------- internals ----------

    private void openWriter() throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
            // ^ Creates the "data/" folder (and any parents) if missing.
            //   Does nothing if it already exists.
        }
        channel = FileChannel.open(path, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND);
        // ^ APPEND: every write goes to the END of the file, never over
        //   existing bytes. CREATE: make the file if it does not exist.
        writer = new BufferedWriter(Channels.newWriter(channel, StandardCharsets.UTF_8));
        // ^ We open a FileChannel (not just a FileWriter) because only a
        //   channel offers force(), Java's fsync.
    }

    private synchronized void fsyncQuietly() {
    // ^ Runs once per second on the timer thread under EVERY_SECOND.
    //   synchronized so it never overlaps with append() or rewrite().
        if (closed) {
            return;
        }
        try {
            channel.force(false);
        } catch (IOException e) {
            System.err.println("warning: background fsync failed: " + e.getMessage());
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("append-only file is closed");
        }
    }
}
