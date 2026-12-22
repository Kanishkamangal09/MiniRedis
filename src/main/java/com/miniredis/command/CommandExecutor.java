package com.miniredis.command;
import com.miniredis.store.MemoryStore;
public class CommandExecutor {
    private final MemoryStore store;
    // ^ The executor does not CREATE the store, it is GIVEN one. This is called
    //   dependency injection (the simple, manual kind). Benefits:
    //     - tests can hand in a fresh store and inspect it afterwards
    //     - the server will create ONE store and share it with every client
    //   If the executor did "new MemoryStore()" itself, neither would be possible.

    /**
     * @param store the storage engine this executor operates on, must not be null
     */
    public CommandExecutor(MemoryStore store) {
        if (store == null) {
            throw new IllegalArgumentException("store must not be null");
        }
        this.store = store;
    }

    /**
     * Parses and executes one raw line of client input.
     *
     * Never throws for bad client input: errors become "ERR ..." replies so the
     * connection stays alive. This is the single entry point the server will call.
     *
     * @param line raw text from the client
     * @return the reply text (without a trailing newline)
     */
    public String execute(String line) {
        try {
            Command command = CommandParser.parse(line);
            return execute(command);
        } catch (CommandException e) {
        // ^ try/catch: if ANY line inside the try block throws a
        //   CommandException, execution jumps here with the exception in "e".
        //   We catch ONLY CommandException on purpose. A NullPointerException
        //   or similar would mean a bug in our code, and we want that to be
        //   loud, not quietly converted to a client error.
            return "ERR " + e.getMessage();
        }
    }

    /**
     * Executes an already-parsed command.
     *
     * @param command the command
     * @return the reply text
     * @throws CommandException if the command is unknown or has wrong arguments
     */
    public String execute(Command command) {
        return switch (command.name()) {
        // ^ A SWITCH EXPRESSION (Java 14+). It compares command.name() against
        //   each "case" label and the whole switch EVALUATES to a value, which
        //   we return. Unlike the old switch statement there is no fall-through
        //   and no "break" needed: each arrow -> gives exactly one result.
            case "PING" -> ping(command);
            case "SET" -> set(command);
            case "GET" -> get(command);
            case "DEL" -> del(command);
            case "EXISTS" -> exists(command);
            case "DBSIZE" -> dbsize(command);
            case "EXPIRE" -> expire(command);
            case "TTL" -> ttl(command);
            case "INCR" -> incr(command);
            default -> throw new CommandException(
                    "unknown command '" + command.name() + "'");
        };
    }

    // ---------- one private method per command ----------
    // Each one does three things: check argument count, call the store,
    // format the reply. Keeping them separate keeps execute(Command) readable
    // and means adding a command later is "add a case, add a method".

    private String ping(Command command) {
        requireArgs(command, 0);
        return "PONG";
    }

    private String set(Command command) {
        // Two accepted shapes: "SET key value" and "SET key value EX seconds".
        if (command.argCount() == 2) {
            store.set(command.args().get(0), command.args().get(1));
            return "OK";
        }
        if (command.argCount() == 4 && command.args().get(2).equalsIgnoreCase("EX")) {
            long seconds = parsePositiveLong(command.args().get(3));
            store.set(command.args().get(0), command.args().get(1), seconds * 1000);
            // ^ The client speaks seconds (like Redis); the store speaks
            //   milliseconds. The conversion lives here, at the boundary,
            //   so the store never has to know about the command syntax.
            return "OK";
        }
        throw new CommandException("syntax error, expected: SET key value [EX seconds]");
    }

    private String incr(Command command) {
        requireArgs(command, 1);
        try {
            return String.valueOf(store.increment(command.args().get(0)));
        } catch (IllegalArgumentException e) {
            throw new CommandException(e.getMessage());
            // ^ The store reports "not an integer" as IllegalArgumentException
            //   (it knows nothing about client replies). We translate it into
            //   a CommandException so it becomes a normal ERR reply.
        }
    }

    private String expire(Command command) {
        requireArgs(command, 2);
        long seconds = parsePositiveLong(command.args().get(1));
        return store.expire(command.args().get(0), seconds * 1000) ? "1" : "0";
    }

    private String ttl(Command command) {
        requireArgs(command, 1);
        long millis = store.ttlMillis(command.args().get(0));
        if (millis < 0) {
            return String.valueOf(millis);
            // ^ -1 and -2 are special markers, pass them through unchanged.
        }
        return String.valueOf((millis + 999) / 1000);
        // ^ Round UP to whole seconds: 1 ms left is reported as 1, not 0.
        //   Integer division truncates, so we add 999 first. Reporting 0 for
        //   a key that still exists would confuse clients.
    }

    private String get(Command command) {
        requireArgs(command, 1);
        String value = store.get(command.args().get(0));
        return value == null ? "(nil)" : value;
    }

    private String del(Command command) {
        requireArgs(command, 1);
        boolean removed = store.delete(command.args().get(0));
        return removed ? "1" : "0";
    }

    private String exists(Command command) {
        requireArgs(command, 1);
        return store.exists(command.args().get(0)) ? "1" : "0";
    }

    private String dbsize(Command command) {
        requireArgs(command, 0);
        return String.valueOf(store.size());
        // ^ store.size() is an int; the reply must be a String.
        //   String.valueOf(42) gives "42". ("" + store.size() also works but
        //   valueOf states the intent: convert this number to text.)
    }

    /**
     * Parses a client-supplied integer that must be > 0 (a TTL in seconds).
     */
    private static long parsePositiveLong(String text) {
        long value;
        try {
            value = Long.parseLong(text);
        } catch (NumberFormatException e) {
        // ^ parseLong throws this on anything that is not a whole number.
        //   We translate it into OUR exception type so the client gets a tidy
        //   "ERR ..." reply instead of a Java class name.
            throw new CommandException("value is not an integer or out of range");
        }
        if (value <= 0) {
            throw new CommandException("invalid expire time, must be > 0");
        }
        return value;
    }

    /**
     * Fails with a CommandException unless the command has exactly
     * {@code expected} arguments. Shared by every command so the error
     * message is consistent.
     */
    private static void requireArgs(Command command, int expected) {
        if (command.argCount() != expected) {
            throw new CommandException(
                    "wrong number of arguments for '" + command.name()
                    + "' (expected " + expected + ", got " + command.argCount() + ")");
        }
    }
}
