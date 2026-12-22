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
 * <pre>
 *   history in the log                  after rewriting
 *   INCR visits   (x 1000 lines)        SET visits 1000
 *   RPUSH q a / RPUSH q b / LPOP q      RPUSH q b
 * </pre>
 */
final class SnapshotSerializer {

    private SnapshotSerializer() {
    }

    static List<String> toCommands(List<KeySnapshot> snapshot) {
        List<String> lines = new ArrayList<>();
        for (KeySnapshot s : snapshot) {
            String key = s.key();
            lines.add(switch (s.value()) {
            // ^ A PATTERN-MATCHING SWITCH (Java 21). Each case checks the
            //   value's class AND gives it a typed name in one go:
            //   "case ListValue list" means "if it is a ListValue, call it
            //   list". No casts needed.
            //   There is no "default" branch, and the compiler accepts that
            //   because RedisValue is SEALED: it knows these four cases cover
            //   every possibility. If we ever add a fifth value type, this
            //   switch stops compiling until we handle it. That is the payoff
            //   of the sealed interface from Phase 6.
                case StringValue str -> "SET " + key + " " + str.value();
                case ListValue list -> "RPUSH " + key + " " + String.join(" ", list.range(0, -1));
                case SetValue set -> "SADD " + key + " " + String.join(" ", set.members());
                case SortedSetValue zset -> zaddLine(key, zset);
            });
            // Empty collections never exist (Phase 6 rule), so none of these
            // lines can end up with a missing argument.
            if (s.hasExpiry()) {
                lines.add("PEXPIREAT " + key + " " + s.expiresAtMillis());
            }
        }
        return lines;
    }

    private static String zaddLine(String key, SortedSetValue zset) {
        StringBuilder line = new StringBuilder("ZADD ").append(key);
        // ^ StringBuilder builds a string piece by piece without creating a
        //   new String object for every "+". Worth it inside loops.
        for (ScoredMember m : zset.range(0, -1)) {
            line.append(' ').append(Replies.score(m.score())).append(' ').append(m.member());
            // ^ Replies.score prints doubles in a form Double.parseDouble reads
            //   back EXACTLY (Java's double-to-text conversion is designed to
            //   round-trip), so scores survive a rewrite bit for bit.
        }
        return line.toString();
    }
}
