package com.miniredis.command;

import com.miniredis.protocol.Reply;
import com.miniredis.store.MemoryStore;

import java.util.Map;

import static com.miniredis.command.CommandSpec.reads;
import static com.miniredis.command.CommandSpec.writes;

/**
 * Commands for string values: SET, GET, INCR.
 */
final class StringCommands {

    private final MemoryStore store;

    StringCommands(MemoryStore store) {
        this.store = store;
    }

    Map<String, CommandSpec> commands() {
        return Map.of(
                "SET", writes(this::set),
                "GET", reads(this::get),
                "INCR", writes(this::incr));
    }

    private Reply set(Command command) {
        // Two accepted shapes: "SET key value" and "SET key value EX seconds".
        String key = command.argCount() > 0 ? command.args().get(0) : null;
        if (command.argCount() == 2) {
            store.set(key, command.args().get(1));
            return Reply.OK;
        }
        if (command.argCount() == 4 && command.args().get(2).equalsIgnoreCase("EX")) {
            long seconds = Args.parsePositiveLong(command.args().get(3));
            store.set(key, command.args().get(1), seconds * 1000);
            // ^ Seconds on the wire, milliseconds in the store. The conversion
            //   lives at the boundary.
            return Reply.OK;
        }
        throw new CommandException("syntax error, expected: SET key value [EX seconds]");
    }

    private Reply get(Command command) {
        Args.exactly(command, 1);
        return Reply.bulk(store.get(command.args().get(0)));
    }

    private Reply incr(Command command) {
        Args.exactly(command, 1);
        try {
            return Reply.integer(store.increment(command.args().get(0)));
        } catch (IllegalArgumentException e) {
            throw new CommandException(e.getMessage());
            // ^ The store reports "not an integer" as IllegalArgumentException.
            //   We translate it into a CommandException so it becomes ERR.
        }
    }
}
