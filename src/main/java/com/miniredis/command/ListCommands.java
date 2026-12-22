package com.miniredis.command;

import com.miniredis.store.ListValue;
import com.miniredis.protocol.Reply;
import com.miniredis.store.MemoryStore;

import java.util.List;
import java.util.Map;

import static com.miniredis.command.CommandSpec.reads;
import static com.miniredis.command.CommandSpec.writes;

/**
 * Commands for lists: LPUSH, RPUSH, LPOP, RPOP, LLEN, LRANGE.
 *
 * A list works as a queue (RPUSH + LPOP: first in, first out) or as a stack
 * (LPUSH + LPOP: last in, first out). Job queues are a classic Redis use.
 */
final class ListCommands {

    private final MemoryStore store;

    ListCommands(MemoryStore store) {
        this.store = store;
    }

    Map<String, CommandSpec> commands() {
        return Map.of(
                "LPUSH", writes(this::lpush),
                "RPUSH", writes(this::rpush),
                "LPOP", writes(this::lpop),
                "RPOP", writes(this::rpop),
                "LLEN", reads(this::llen),
                "LRANGE", reads(this::lrange));
    }

    /** LPUSH key value [value ...]  ->  new length of the list */
    private Reply lpush(Command command) {
        Args.atLeast(command, 2);
        String key = command.args().get(0);
        List<String> values = command.args().subList(1, command.argCount());
        // ^ Everything after the key is a value to push.
        int length = store.modify(key, ListValue.class, ListValue::new,
                list -> list.pushLeft(values));
        // ^ Why store the result in a variable instead of passing it straight
        //   to Reply.integer(...)? Java infers the generic result type R from
        //   where the value goes. Passed directly into integer(long), R would
        //   have to be Long, but pushLeft returns an int (boxed: Integer), and
        //   Integer is not a Long. The compiler rejects it with "inference
        //   variable R has incompatible bounds". Assigning to an int first
        //   makes R = Integer, and int then widens to long automatically.
        // ^ Read this as: "for the ListValue at key (create an empty one with
        //   ListValue::new if missing), run pushLeft(values) and give me what
        //   it returns". The store handles the type check, locking, and
        //   creating the key. This method only knows about lists.
        return Reply.integer(length);
    }

    /** RPUSH key value [value ...]  ->  new length of the list */
    private Reply rpush(Command command) {
        Args.atLeast(command, 2);
        List<String> values = command.args().subList(1, command.argCount());
        int length = store.modify(command.args().get(0), ListValue.class,
                ListValue::new, list -> list.pushRight(values));
        return Reply.integer(length);
    }

    /** LPOP key  ->  removed head element, or (nil) */
    private Reply lpop(Command command) {
        Args.exactly(command, 1);
        return Reply.bulk(store.modify(command.args().get(0), ListValue.class,
                ListValue::new, ListValue::popLeft));
        // ^ ListValue::popLeft is a method reference standing for
        //   "list -> list.popLeft()". Same thing, shorter.
    }

    /** RPOP key  ->  removed tail element, or (nil) */
    private Reply rpop(Command command) {
        Args.exactly(command, 1);
        return Reply.bulk(store.modify(command.args().get(0), ListValue.class,
                ListValue::new, ListValue::popRight));
    }

    /** LLEN key  ->  length, 0 if the key does not exist */
    private Reply llen(Command command) {
        Args.exactly(command, 1);
        int length = store.read(command.args().get(0), ListValue.class,
                ListValue::new, ListValue::size);
        // ^ read(), not modify(): LLEN changes nothing.
        return Reply.integer(length);
    }

    /** LRANGE key start stop  ->  elements in that range (inclusive) */
    private Reply lrange(Command command) {
        Args.exactly(command, 3);
        long start = Args.parseLong(command.args().get(1));
        long stop = Args.parseLong(command.args().get(2));
        // ^ Parse BEFORE touching the store, so a bad number changes nothing.
        return Reply.bulkArray(store.read(command.args().get(0), ListValue.class,
                ListValue::new, list -> list.range(start, stop)));
    }
}
