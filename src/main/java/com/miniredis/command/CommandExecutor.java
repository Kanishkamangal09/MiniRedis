package com.miniredis.command;

import com.miniredis.persistence.AppendOnlyFile;
import com.miniredis.persistence.PersistenceException;
import com.miniredis.store.MemoryStore;
import com.miniredis.store.WrongTypeException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Executes client commands against a {@link MemoryStore} and produces the
 * reply text.
 *
 * Commands live in one class per data type:
 * <pre>
 *   GenericCommands     PING DEL EXISTS EXPIRE PEXPIREAT TTL TYPE DBSIZE
 *   StringCommands      SET GET INCR
 *   ListCommands        LPUSH RPUSH LPOP RPOP LLEN LRANGE
 *   SetCommands         SADD SREM SISMEMBER SMEMBERS SCARD
 *   SortedSetCommands   ZADD ZREM ZRANGE ZRANK ZSCORE ZCARD
 *   (this class)        REWRITEAOF, only when persistence is enabled
 * </pre>
 * Each group hands over a map of "command name to CommandSpec". This executor
 * merges them into one lookup table.
 *
 * Persistence (Phase 7): when given an {@link AppendOnlyFile}, every
 * successful write command is appended to it, and {@link #replay} rebuilds the
 * data from it on startup.
 *
 * Replies: see {@link Replies}. Errors are "ERR message", or
 * "WRONGTYPE message" when a key holds a different type of value.
 */
public class CommandExecutor {

    private final Map<String, CommandSpec> commands = new HashMap<>();
    // ^ Filled once in the constructor and never changed again, so many
    //   threads may read it at the same time safely.
    private final MemoryStore store;
    private final AppendOnlyFile aof;
    // ^ null when persistence is disabled.
    private final Object writeLock = new Object();
    // ^ A plain Object used purely as a LOCK. See execute(Command) for why.

    /** An executor without persistence: data lives in memory only. */
    public CommandExecutor(MemoryStore store) {
        this(store, null);
    }

    /**
     * @param store the storage engine every command operates on, must not be null
     * @param aof   where to record write commands, or null for no persistence
     */
    public CommandExecutor(MemoryStore store, AppendOnlyFile aof) {
        if (store == null) {
            throw new IllegalArgumentException("store must not be null");
        }
        this.store = store;
        this.aof = aof;
        register(new GenericCommands(store).commands());
        register(new StringCommands(store).commands());
        register(new ListCommands(store).commands());
        register(new SetCommands(store).commands());
        register(new SortedSetCommands(store).commands());
        if (aof != null) {
            register(Map.of("REWRITEAOF", CommandSpec.reads(this::rewriteAofCommand)));
            // ^ Marked "reads" so it is not itself written to the log: it
            //   does not change data, only how the file stores it.
        }
    }

    /**
     * Parses and executes one raw line of client input. Never throws for bad
     * client input: errors become replies, so the connection stays alive.
     *
     * @param line raw text from the client
     * @return the reply text (without a trailing newline)
     */
    public String execute(String line) {
        try {
            return execute(CommandParser.parse(line));
        } catch (CommandException e) {
            return "ERR " + e.getMessage();
        } catch (WrongTypeException e) {
            return "WRONGTYPE " + e.getMessage();
        } catch (PersistenceException e) {
            System.err.println("ERROR: " + e.getMessage());
            return "ERR " + e.getMessage() + " (the change was applied in memory but may not survive a restart)";
            // ^ Honest reply: the store already changed, but the log write
            //   failed (disk full?). Pretending all is well would hide data loss.
        }
    }

    /**
     * Executes an already-parsed command, recording it in the append-only file
     * if it is a write and persistence is enabled.
     */
    public String execute(Command command) {
        CommandSpec spec = lookup(command);
        if (!spec.writes() || aof == null) {
            return spec.handler().handle(command);
        }
        synchronized (writeLock) {
        // ^ A synchronized BLOCK: only one thread at a time may be inside ANY
        //   block that locks this same object. All writes take this lock, so
        //   writes now run one after another. Reads skip it entirely and stay
        //   fully parallel.
        //
        //   WHY: the log must list writes in the SAME order the store applied
        //   them. Without the lock:
        //     thread A: store.set(k, "1")
        //     thread B: store.set(k, "2")        memory now holds "2"
        //     thread B: log "SET k 2"
        //     thread A: log "SET k 1"            replay would end with "1"
        //   After a restart the data would silently differ from what clients
        //   saw. Holding one lock across "apply + log" makes the pair atomic.
        //
        //   COST: writes no longer run in parallel. Real Redis executes every
        //   command on a single thread for exactly this kind of reason, so
        //   we are in good company.
            String reply = spec.handler().handle(command);
            // ^ If the handler throws (bad arguments, WRONGTYPE), we never
            //   reach the next line, so failed commands are never logged.
            aof.append(logLinesFor(command, reply));
            return reply;
        }
    }

    /**
     * Rebuilds the store by executing every line of a saved log, in order.
     * Nothing is logged while replaying (the lines are already in the file).
     *
     * @return how many lines were replayed
     * @throws IllegalStateException if a line cannot be executed, naming the line
     */
    public int replay(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            try {
                Command command = CommandParser.parse(line);
                lookup(command).handler().handle(command);
            } catch (CommandException | WrongTypeException e) {
            // ^ MULTI-CATCH: one block for two exception types.
                throw new IllegalStateException("append-only file line " + (i + 1)
                        + " cannot be replayed (" + e.getMessage() + "): " + line);
                // ^ Refuse to start rather than skip the line. Skipping would
                //   start the server with silently wrong data, which is worse
                //   than not starting. The message says exactly where to look.
            }
        }
        return lines.size();
    }

    /**
     * Compacts the append-only file to the shortest set of commands that
     * recreates the current data. Holds the write lock, so no write can slip
     * in between "take snapshot" and "replace file" and be lost.
     *
     * @return number of lines in the new file
     * @throws IllegalStateException if persistence is disabled
     */
    public int rewriteAppendOnlyFile() {
        if (aof == null) {
            throw new IllegalStateException("persistence is disabled");
        }
        synchronized (writeLock) {
            List<String> lines = SnapshotSerializer.toCommands(store.snapshot());
            aof.rewrite(lines);
            return lines.size();
        }
    }

    // ---------- internals ----------

    private String rewriteAofCommand(Command command) {
        Args.exactly(command, 0);
        rewriteAppendOnlyFile();
        return Replies.OK;
    }

    private CommandSpec lookup(Command command) {
        CommandSpec spec = commands.get(command.name());
        if (spec == null) {
            throw new CommandException("unknown command '" + command.name() + "'");
        }
        return spec;
    }

    /**
     * What to write to the log for a successful write command. Usually the
     * command itself, except that RELATIVE expiry is converted to ABSOLUTE:
     * "SET k v EX 10" replayed tomorrow must not give k 10 fresh seconds.
     */
    private List<String> logLinesFor(Command command, String reply) {
        String key = command.args().get(0);
        // ^ Every write command has the key as its first argument, and the
        //   handler already verified the argument count, so this is safe.
        if (command.name().equals("SET") && command.argCount() == 4) {
            return List.of("SET " + key + " " + command.args().get(1), absoluteExpiryLine(key));
        }
        if (command.name().equals("EXPIRE")) {
            return reply.equals("1") ? List.of(absoluteExpiryLine(key)) : List.of();
            // ^ "0" means the key did not exist: nothing changed, log nothing.
        }
        return List.of(command.name() + " " + String.join(" ", command.args()));
        // ^ Re-built from the parsed command, so the log always has one space
        //   between words and an upper-case name, whatever the client typed.
    }

    private String absoluteExpiryLine(String key) {
        long at = store.expiresAt(key);
        if (at < 0) {
            return "DEL " + key;
            // ^ Practically unreachable (the key expired in the microseconds
            //   since the command ran), but if it happens, the honest log
            //   entry is "this key is gone".
        }
        return "PEXPIREAT " + key + " " + at;
    }

    private void register(Map<String, CommandSpec> group) {
        for (Map.Entry<String, CommandSpec> e : group.entrySet()) {
            if (commands.putIfAbsent(e.getKey(), e.getValue()) != null) {
                throw new IllegalStateException("command registered twice: " + e.getKey());
            }
        }
    }
}
