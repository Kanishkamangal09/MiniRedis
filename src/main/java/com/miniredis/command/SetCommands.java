package com.miniredis.command;

import com.miniredis.store.MemoryStore;
import com.miniredis.store.SetValue;

import java.util.List;
import java.util.Map;

import static com.miniredis.command.CommandSpec.reads;
import static com.miniredis.command.CommandSpec.writes;

/**
 * Commands for sets: SADD, SREM, SISMEMBER, SMEMBERS, SCARD.
 *
 * A set answers "is X in here?" in O(1), e.g. "has this user already voted?".
 */
final class SetCommands {

    private final MemoryStore store;

    SetCommands(MemoryStore store) {
        this.store = store;
    }

    Map<String, CommandSpec> commands() {
        return Map.of(
                "SADD", writes(this::sadd),
                "SREM", writes(this::srem),
                "SISMEMBER", reads(this::sismember),
                "SMEMBERS", reads(this::smembers),
                "SCARD", reads(this::scard));
    }

    /** SADD key member [member ...]  ->  how many members were new */
    private String sadd(Command command) {
        Args.atLeast(command, 2);
        List<String> members = command.args().subList(1, command.argCount());
        int added = store.modify(command.args().get(0), SetValue.class,
                SetValue::new, set -> set.add(members));
        return Replies.integer(added);
    }

    /** SREM key member [member ...]  ->  how many members were removed */
    private String srem(Command command) {
        Args.atLeast(command, 2);
        List<String> members = command.args().subList(1, command.argCount());
        int removed = store.modify(command.args().get(0), SetValue.class,
                SetValue::new, set -> set.remove(members));
        return Replies.integer(removed);
    }

    /** SISMEMBER key member  ->  1 or 0 */
    private String sismember(Command command) {
        Args.exactly(command, 2);
        String member = command.args().get(1);
        return Replies.bool(store.read(command.args().get(0), SetValue.class,
                SetValue::new, set -> set.contains(member)));
    }

    /** SMEMBERS key  ->  all members, in no particular order */
    private String smembers(Command command) {
        Args.exactly(command, 1);
        return Replies.array(store.read(command.args().get(0), SetValue.class,
                SetValue::new, SetValue::members));
    }

    /** SCARD key  ->  number of members ("cardinality") */
    private String scard(Command command) {
        Args.exactly(command, 1);
        int size = store.read(command.args().get(0), SetValue.class,
                SetValue::new, SetValue::size);
        return Replies.integer(size);
    }
}
