package com.miniredis.command;

import com.miniredis.store.MemoryStore;
import com.miniredis.store.WrongTypeException;

import java.util.HashMap;
import java.util.Map;

/**
 * Executes client commands against a {@link MemoryStore} and produces the
 * reply text.
 *
 * Design (Phase 6): with 27 commands, one big switch statement became too
 * long. Commands now live in one class per data type:
 * <pre>
 *   GenericCommands     PING DEL EXISTS EXPIRE TTL TYPE DBSIZE
 *   StringCommands      SET GET INCR
 *   ListCommands        LPUSH RPUSH LPOP RPOP LLEN LRANGE
 *   SetCommands         SADD SREM SISMEMBER SMEMBERS SCARD
 *   SortedSetCommands   ZADD ZREM ZRANGE ZRANK ZSCORE ZCARD
 * </pre>
 * Each group hands over a map of "command name to handler". This executor
 * merges them into one lookup table and only does three things: look up the
 * handler, run it, and turn errors into replies.
 *
 * Replies: see {@link Replies}. Errors are "ERR message", or
 * "WRONGTYPE message" when a key holds a different type of value.
 */
public class CommandExecutor {

    private final Map<String, CommandHandler> handlers = new HashMap<>();
    // ^ Filled once in the constructor and never changed again, so many
    //   threads may read it at the same time safely. A HashMap is only unsafe
    //   when someone WRITES to it while others use it.

    /**
     * @param store the storage engine every command operates on, must not be null
     */
    public CommandExecutor(MemoryStore store) {
        if (store == null) {
            throw new IllegalArgumentException("store must not be null");
        }
        register(new GenericCommands(store).handlers());
        register(new StringCommands(store).handlers());
        register(new ListCommands(store).handlers());
        register(new SetCommands(store).handlers());
        register(new SortedSetCommands(store).handlers());
        // ^ Adding a new data type later = write a new group class and add
        //   one line here. Nothing else in this class changes.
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
            // ^ A separate catch block for a separate kind of client mistake.
            //   Anything else (NullPointerException etc.) is a bug in our code
            //   and is deliberately NOT caught here.
        }
    }

    /**
     * Executes an already-parsed command.
     *
     * @throws CommandException if the command is unknown or has wrong arguments
     * @throws WrongTypeException if a key holds the wrong type of value
     */
    public String execute(Command command) {
        CommandHandler handler = handlers.get(command.name());
        // ^ One HashMap lookup, O(1), replaces the old switch statement.
        if (handler == null) {
            throw new CommandException("unknown command '" + command.name() + "'");
        }
        return handler.handle(command);
    }

    private void register(Map<String, CommandHandler> group) {
        for (Map.Entry<String, CommandHandler> e : group.entrySet()) {
            if (handlers.putIfAbsent(e.getKey(), e.getValue()) != null) {
            // ^ putIfAbsent only stores if the name is not taken yet, and
            //   returns the existing handler if it was. Two groups claiming
            //   the same command name is a programming mistake, so fail loudly
            //   at startup instead of silently letting one win.
                throw new IllegalStateException("command registered twice: " + e.getKey());
            }
        }
    }
}
