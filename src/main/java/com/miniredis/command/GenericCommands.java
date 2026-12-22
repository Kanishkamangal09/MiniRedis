package com.miniredis.command;

import com.miniredis.store.MemoryStore;

import java.util.Map;

/**
 * Commands that work on a key regardless of what type of value it holds:
 * PING, DEL, EXISTS, EXPIRE, TTL, TYPE, DBSIZE.
 */
final class GenericCommands {

    private final MemoryStore store;

    GenericCommands(MemoryStore store) {
        this.store = store;
    }

    /** @return command name -> the method that runs it */
    Map<String, CommandHandler> handlers() {
        return Map.of(
                "PING", this::ping,
                "DEL", this::del,
                "EXISTS", this::exists,
                "EXPIRE", this::expire,
                "TTL", this::ttl,
                "TYPE", this::type,
                "DBSIZE", this::dbsize);
        // ^ Map.of(k1, v1, k2, v2, ...) builds a small IMMUTABLE map.
        //   "this::ping" is a method reference: it turns our private ping
        //   method into a CommandHandler object without calling it. The
        //   executor will call it later, when a PING arrives.
    }

    private String ping(Command command) {
        Args.exactly(command, 0);
        return "PONG";
    }

    private String del(Command command) {
        Args.exactly(command, 1);
        return Replies.bool(store.delete(command.args().get(0)));
    }

    private String exists(Command command) {
        Args.exactly(command, 1);
        return Replies.bool(store.exists(command.args().get(0)));
    }

    private String expire(Command command) {
        Args.exactly(command, 2);
        long seconds = Args.parsePositiveLong(command.args().get(1));
        return Replies.bool(store.expire(command.args().get(0), seconds * 1000));
    }

    private String ttl(Command command) {
        Args.exactly(command, 1);
        long millis = store.ttlMillis(command.args().get(0));
        if (millis < 0) {
            return Replies.integer(millis);
            // ^ -1 and -2 are special markers, pass them through unchanged.
        }
        return Replies.integer((millis + 999) / 1000);
        // ^ Round UP to whole seconds: 1 ms left is reported as 1, not 0.
    }

    private String type(Command command) {
        Args.exactly(command, 1);
        return store.type(command.args().get(0));
    }

    private String dbsize(Command command) {
        Args.exactly(command, 0);
        return Replies.integer(store.size());
    }
}
