package com.miniredis.command;

import com.miniredis.persistence.AppendOnlyFile;
import com.miniredis.persistence.PersistenceException;
import com.miniredis.protocol.Reply;
import com.miniredis.store.MemoryStore;
import com.miniredis.store.WrongTypeException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Executes client commands against a {@link MemoryStore} and produces typed
 * {@link Reply} objects. Knows nothing about bytes or sockets: the server turns
 * replies into RESP2 with RespEncoder.
 *
 * Commands live in one class per data type:
 * <pre>
 *   GenericCommands     PING ECHO DEL EXISTS EXPIRE PEXPIREAT TTL TYPE DBSIZE
 *   StringCommands      SET GET INCR
 *   ListCommands        LPUSH RPUSH LPOP RPOP LLEN LRANGE
 *   SetCommands         SADD SREM SISMEMBER SMEMBERS SCARD
 *   SortedSetCommands   ZADD ZREM ZRANGE ZRANK ZSCORE ZCARD
 *   (this class)        REWRITEAOF, only when persistence is enabled
 * </pre>
 *
 * Persistence (Phase 7): when given an {@link AppendOnlyFile}, every
 * successful write command is appended to it, and {@link #replay} rebuilds the
 * data from it on startup.
 *
 * Errors become {@link Reply.ErrorReply}: "ERR message", or "WRONGTYPE message"
 * when a key holds a different type of value.
 */
public class CommandExecutor {

    private final Map<String, CommandSpec> commands = new HashMap<>();
    // ^ Filled once in the constructor and never changed again, so many
    //   threads may read it at the same time safely.
    private final MemoryStore store;
    private final AppendOnlyFile aof;
    // ^ null when persistence is disabled.
    private final Object writeLock = new Object();
    // ^ A plain Object used purely as a LOCK. See run() for why.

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
     * Executes one command given as words, e.g. [SET, name, alice], exactly
     * as they arrive from a RESP array. This is what the server calls.
     *
     * Never throws for bad client input: errors become ErrorReply, so the
     * connection stays alive.
     */
    public Reply execute(List<String> words) {
        try {
            return run(CommandParser.fromWords(words));
        } catch (CommandException e) {
            return Reply.error("ERR " + e.getMessage());
        } catch (WrongTypeException e) {
            return Reply.error("WRONGTYPE " + e.getMessage());
        } catch (PersistenceException e) {
            System.err.println("ERROR: " + e.getMessage());
            return Reply.error("ERR " + e.getMessage()
                    + " (the change was applied in memory but may not survive a restart)");
            // ^ Honest reply: the store already changed, but the log write
            //   failed (disk full?). Pretending all is well would hide data loss.
        }
    }

    /**
     * Convenience for tests and typed input: parses a line like
     * {@code SET greeting "hello world"}, executes it, and returns the reply
     * in human-readable form (see {@link Reply#toDisplayString()}).
     */
    public String execute(String line) {
        Command command;
        try {
            command = CommandParser.parse(line);
        } catch (CommandException e) {
            return "ERR " + e.getMessage();
        }
        List<String> words = new ArrayList<>();
        words.add(command.name());
        words.addAll(command.args());
        return execute(words).toDisplayString();
    }

    /**
     * Rebuilds the store by executing every command of a saved log, in order.
     * Nothing is logged while replaying (the commands are already in the file).
     *
     * @return how many commands were replayed
     * @throws IllegalStateException if a command cannot be executed, naming it
     */
    public int replay(List<List<String>> log) {
        int replayed = 0;
        for (int i = 0; i < log.size(); i++) {
            List<String> words = log.get(i);
            if (words.isEmpty()) {
                continue;
                // ^ A blank line in an old (Phase 7, text) file: nothing to do.
            }
            try {
                Command command = CommandParser.fromWords(words);
                lookup(command).handler().handle(command);
                replayed++;
            } catch (CommandException | WrongTypeException e) {
            // ^ MULTI-CATCH: one block for two exception types.
                throw new IllegalStateException("append-only file command " + (i + 1)
                        + " cannot be replayed (" + e.getMessage() + "): " + String.join(" ", words));
                // ^ Refuse to start rather than skip the command. Skipping
                //   would start the server with silently wrong data, which is
                //   worse than not starting.
            }
        }
        return replayed;
    }

    /**
     * Compacts the append-only file to the shortest set of commands that
     * recreates the current data. Holds the write lock, so no write can slip
     * in between "take snapshot" and "replace file" and be lost.
     *
     * @return number of commands in the new file
     * @throws IllegalStateException if persistence is disabled
     */
    public int rewriteAppendOnlyFile() {
        if (aof == null) {
            throw new IllegalStateException("persistence is disabled");
        }
        synchronized (writeLock) {
            List<List<String>> snapshot = SnapshotSerializer.toCommands(store.snapshot());
            aof.rewrite(snapshot);
            return snapshot.size();
        }
    }

    // ---------- internals ----------

    /**
     * Runs a command, recording it in the append-only file if it is a write
     * and persistence is enabled.
     *
     * @throws CommandException   for bad arguments or an unknown command
     * @throws WrongTypeException if a key holds the wrong type of value
     */
    private Reply run(Command command) {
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
        //   command on a single thread for exactly this kind of reason.
            Reply reply = spec.handler().handle(command);
            // ^ If the handler throws (bad arguments, WRONGTYPE), we never
            //   reach the next line, so failed commands are never logged.
            aof.append(logEntriesFor(command, reply));
            return reply;
        }
    }

    private Reply rewriteAofCommand(Command command) {
        Args.exactly(command, 0);
        rewriteAppendOnlyFile();
        return Reply.OK;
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
    private List<List<String>> logEntriesFor(Command command, Reply reply) {
        String key = command.args().get(0);
        // ^ Every write command has the key as its first argument, and the
        //   handler already verified the argument count, so this is safe.
        if (command.name().equals("SET") && command.argCount() == 4) {
            return List.of(List.of("SET", key, command.args().get(1)), absoluteExpiry(key));
        }
        if (command.name().equals("EXPIRE")) {
            return reply.equals(Reply.integer(1)) ? List.of(absoluteExpiry(key)) : List.of();
            // ^ Records compare by content, so this is true exactly when the
            //   reply was :1. A :0 means the key did not exist: log nothing.
        }
        List<String> words = new ArrayList<>();
        words.add(command.name());
        words.addAll(command.args());
        return List.of(words);
    }

    private List<String> absoluteExpiry(String key) {
        long at = store.expiresAt(key);
        if (at < 0) {
            return List.of("DEL", key);
            // ^ Practically unreachable (the key expired in the microseconds
            //   since the command ran), but if it happens, the honest log
            //   entry is "this key is gone".
        }
        return List.of("PEXPIREAT", key, String.valueOf(at));
    }

    private void register(Map<String, CommandSpec> group) {
        for (Map.Entry<String, CommandSpec> e : group.entrySet()) {
            if (commands.putIfAbsent(e.getKey(), e.getValue()) != null) {
                throw new IllegalStateException("command registered twice: " + e.getKey());
            }
        }
    }
}
