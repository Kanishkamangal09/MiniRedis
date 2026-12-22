package com.miniredis.command;

import com.miniredis.store.MemoryStore;

import java.util.Map;

import static com.miniredis.command.CommandSpec.reads;
import static com.miniredis.command.CommandSpec.writes;

/**
 * Commands that work on a key regardless of what type of value it holds:
 * PING, DEL, EXISTS, EXPIRE, PEXPIREAT, TTL, TYPE, DBSIZE.
 */
final class GenericCommands {

    private final MemoryStore store;

    GenericCommands(MemoryStore store) {
        this.store = store;
    }

    /** @return command name -> how to run it, and whether it changes data */
    Map<String, CommandSpec> commands() {
        return Map.of(
                "PING", reads(this::ping),
                "DEL", writes(this::del),
                "EXISTS", reads(this::exists),
                "EXPIRE", writes(this::expire),
                "PEXPIREAT", writes(this::pexpireat),
                "TTL", reads(this::ttl),
                "TYPE", reads(this::type),
                "DBSIZE", reads(this::dbsize));
        // ^ Map.of(k1, v1, k2, v2, ...) builds a small IMMUTABLE map.
        //   "this::ping" is a method reference: it turns our private ping
        //   method into a CommandHandler object without calling it. The
        //   executor will call it later, when a PING arrives.
        //   reads(...) / writes(...) wrap it in a CommandSpec that also
        //   records whether the command changes data (Phase 7).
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

    /**
     * PEXPIREAT key unix-time-milliseconds  ->  1 if the key existed, else 0.
     * Expiry at an absolute moment. Clients rarely use it directly; the
     * append-only file records every expiry this way (see MemoryStore.expireAt).
     */
    private String pexpireat(Command command) {
        Args.exactly(command, 2);
        long at = Args.parseLong(command.args().get(1));
        if (at < 0) {
            throw new CommandException("invalid expire time, must be >= 0");
        }
        return Replies.bool(store.expireAt(command.args().get(0), at));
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
