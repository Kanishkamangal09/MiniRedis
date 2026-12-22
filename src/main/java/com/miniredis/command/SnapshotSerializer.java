package com.miniredis.command;

import com.miniredis.store.KeySnapshot;
import com.miniredis.store.ListValue;
import com.miniredis.store.SetValue;
import com.miniredis.store.SortedSetValue;
import com.miniredis.store.SortedSetValue.ScoredMember;
import com.miniredis.store.StringValue;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns the current contents of the store into the SHORTEST list of commands
 * that rebuilds it. Used to compact the append-only file.
 *
 * Each command is a list of words, not one joined string: since Phase 8 the
 * file is RESP-encoded, so a value may safely contain spaces or newlines.
 *
 * <pre>
 *   history in the log                  after rewriting
 *   INCR visits   (x 1000 lines)        SET visits 1000
 *   RPUSH q a / RPUSH q b / LPOP q      RPUSH q b
 * </pre>
 */
final class SnapshotSerializer {

    private SnapshotSerializer() {
    }

    static List<List<String>> toCommands(List<KeySnapshot> snapshot) {
        List<List<String>> commands = new ArrayList<>();
        for (KeySnapshot s : snapshot) {
            String key = s.key();
            commands.add(switch (s.value()) {
            // ^ A PATTERN-MATCHING SWITCH (Java 21). Each case checks the
            //   value's class AND gives it a typed name in one go:
            //   "case ListValue list" means "if it is a ListValue, call it
            //   list". No casts needed.
            //   There is no "default" branch, and the compiler accepts that
            //   because RedisValue is SEALED: it knows these four cases cover
            //   every possibility. If we ever add a fifth value type, this
            //   switch stops compiling until we handle it. That is the payoff
            //   of the sealed interface from Phase 6.
                case StringValue str -> List.of("SET", key, str.value());
                case ListValue list -> command("RPUSH", key, list.range(0, -1));
                case SetValue set -> command("SADD", key, set.members());
                case SortedSetValue zset -> zaddCommand(key, zset);
            });
            // Empty collections never exist (Phase 6 rule), so none of these
            // lines can end up with a missing argument.
            if (s.hasExpiry()) {
                commands.add(List.of("PEXPIREAT", key, String.valueOf(s.expiresAtMillis())));
            }
        }
        return commands;
    }

    /** [name, key, values...] */
    private static List<String> command(String name, String key, List<String> values) {
        List<String> words = new ArrayList<>(values.size() + 2);
        words.add(name);
        words.add(key);
        words.addAll(values);
        return words;
    }

    private static List<String> zaddCommand(String key, SortedSetValue zset) {
        List<String> words = new ArrayList<>(List.of("ZADD", key));
        for (ScoredMember m : zset.range(0, -1)) {
            words.add(ScoreFormat.format(m.score()));
            // ^ ScoreFormat prints doubles in a form Double.parseDouble reads
            //   back EXACTLY (Java's double-to-text conversion is designed to
            //   round-trip), so scores survive a rewrite bit for bit.
            words.add(m.member());
        }
        return words;
    }
}
