package com.miniredis.persistence;

import com.miniredis.protocol.ProtocolException;
import com.miniredis.protocol.RespEncoder;
import com.miniredis.protocol.RespReader;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The append-only file (AOF): a log of every write command.
 *
 * Format (Phase 8): each command is stored RESP-encoded, exactly as redis-cli
 * would send it over the network. Real Redis AOF files use the same format.
 * <pre>
 *   *3\r\n$3\r\nSET\r\n$4\r\nname\r\n$11\r\nalice smith\r\n
 * </pre>
 * Because every value carries its length, values may contain spaces and
 * newlines. The Phase 7 format (one plain-text command per line) is still
 * READ, because RespReader accepts inline commands; the startup rewrite then
 * converts such a file to RESP.
 *
 * Replaying the commands in order rebuilds the exact same data. This class
 * only handles the FILE: appending, reading back, crash repair and atomic
 * rewrite. It knows nothing about what the commands mean.
 *
 * Why "append-only"? Appending to the end of a file is the cheapest and safest
 * write there is. Existing bytes are never modified, so a crash can only ever
 * damage the very last command, and {@link #load} repairs exactly that case.
 */
public final class AppendOnlyFile implements Closeable {
// ^ Closeable means "has a close() method", which lets it be used in
//   try-with-resources like sockets and streams.

    private final Path path;
    private final FsyncPolicy policy;
    private FileChannel channel;
    private OutputStream out;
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
     * Reads every complete command of an existing file. A missing file means
     * an empty database.
     *
     * CRASH REPAIR: if the process died in the middle of writing a command,
     * the file ends with a fragment, e.g. "*3\r\n$3\r\nSET\r\n$4\r\nna". That
     * fragment must not be replayed. So it is dropped, and the file is cut
     * back to the end of the last complete command so the next append starts
     * cleanly instead of being glued onto the fragment.
     *
     * A file that is damaged anywhere ELSE (not just cut short) is a real
     * corruption, and loading fails rather than guess.
     *
     * @return the commands, each as a list of words, in order
     * @throws IOException if the file is corrupt or cannot be read
     */
    public static List<List<String>> load(Path path) throws IOException {
        if (!Files.exists(path)) {
            return List.of();
        }
        byte[] bytes = Files.readAllBytes(path);
        ByteArrayInputStream in = new ByteArrayInputStream(bytes);
        RespReader reader = new RespReader(in);
        List<List<String>> commands = new ArrayList<>();
        int validEnd = 0;
        // ^ Byte position just after the last COMPLETE command.
        while (true) {
            List<String> words;
            try {
                words = reader.readCommand();
            } catch (EOFException e) {
                // The file ends in the middle of a command: a torn write.
                System.err.println("warning: " + path + " ends with an incomplete command ("
                        + (bytes.length - validEnd) + " bytes), probably from a crash; dropping it");
                try (FileChannel ch = FileChannel.open(path, StandardOpenOption.WRITE)) {
                    ch.truncate(validEnd);
                    // ^ truncate(n) cuts the file down to exactly n bytes.
                }
                break;
            } catch (ProtocolException e) {
                throw new IOException(path + " is corrupt at byte " + validEnd + ": " + e.getMessage()
                        + ". Inspect or move the file away to start with an empty database.");
            }
            if (words == null) {
                break;
                // ^ Clean end of file, exactly between two commands.
            }
            commands.add(words);
            validEnd = bytes.length - in.available();
            // ^ ByteArrayInputStream.available() is exactly the number of
            //   unread bytes, so this is our current position in the file.
        }
        return commands;
    }

    /**
     * Appends commands, then makes them durable according to the fsync policy.
     *
     * @param commands each command as a list of words, e.g. [SET, name, alice]
     * @throws PersistenceException if the write fails (disk full, ...)
     */
    public synchronized void append(List<List<String>> commands) {
        if (commands.isEmpty()) {
            return;
        }
        ensureOpen();
        try {
            for (List<String> words : commands) {
                out.write(RespEncoder.encodeCommand(words));
            }
            out.flush();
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
     * the log: 1000 "INCR visits" commands become one "SET visits 1000".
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
    public synchronized void rewrite(List<List<String>> commands) {
        ensureOpen();
        Path tmp = path.resolveSibling(path.getFileName() + ".rewrite.tmp");
        // ^ resolveSibling: same folder, different file name. It must be the
        //   same folder (same disk) for the rename to be atomic.
        try {
            try (FileChannel tmpChannel = FileChannel.open(tmp, StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                 OutputStream tmpOut = new BufferedOutputStream(Channels.newOutputStream(tmpChannel))) {
                for (List<String> words : commands) {
                    tmpOut.write(RespEncoder.encodeCommand(words));
                }
                tmpOut.flush();
                tmpChannel.force(false);
            }
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            out.close();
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
        out.flush();
        channel.force(false);
        out.close();
        // ^ Closing the stream also closes the channel underneath it.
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
        out = new BufferedOutputStream(Channels.newOutputStream(channel));
        // ^ We open a FileChannel (not just a FileOutputStream) because the
        //   channel offers force(), Java's fsync. A byte stream, not a
        //   character Writer, because RESP is defined in bytes.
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
