package com.miniredis.command;

import com.miniredis.protocol.Reply;
import com.miniredis.store.MemoryStore;
import com.miniredis.store.SortedSetValue;
import com.miniredis.store.SortedSetValue.ScoredMember;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.miniredis.command.CommandSpec.reads;
import static com.miniredis.command.CommandSpec.writes;

/**
 * Commands for sorted sets: ZADD, ZREM, ZRANGE, ZRANK, ZSCORE, ZCARD.
 *
 * Example, a leaderboard:
 * <pre>
 *   ZADD scores 120 amy 95 bob 140 cat
 *   ZRANGE scores 0 -1           ->  bob amy cat      (lowest score first)
 *   ZRANK scores cat             ->  2
 * </pre>
 */
final class SortedSetCommands {

    private final MemoryStore store;

    SortedSetCommands(MemoryStore store) {
        this.store = store;
    }

    Map<String, CommandSpec> commands() {
        return Map.of(
                "ZADD", writes(this::zadd),
                "ZREM", writes(this::zrem),
                "ZRANGE", reads(this::zrange),
                "ZRANK", reads(this::zrank),
                "ZSCORE", reads(this::zscore),
                "ZCARD", reads(this::zcard));
    }

    /** ZADD key score member [score member ...]  ->  how many members were new */
    private Reply zadd(Command command) {
        Args.atLeast(command, 3);
        if ((command.argCount() - 1) % 2 != 0) {
        // ^ After the key, arguments must come in pairs. % is the remainder
        //   operator: an odd count leaves remainder 1.
            throw new CommandException("syntax error, expected: ZADD key score member [score member ...]");
        }
        List<ScoredMember> toAdd = new ArrayList<>();
        for (int i = 1; i < command.argCount(); i += 2) {
            double score = Args.parseScore(command.args().get(i));
            toAdd.add(new ScoredMember(command.args().get(i + 1), score));
        }
        // ^ ALL scores are parsed BEFORE the store is touched. If the third
        //   pair has a bad score, nothing is added at all. Validating
        //   everything first is what makes a multi-part command all-or-nothing.
        int added = store.modify(command.args().get(0), SortedSetValue.class,
                SortedSetValue::new, zset -> {
                    int count = 0;
                    for (ScoredMember m : toAdd) {
                        if (zset.add(m.member(), m.score())) {
                            count++;
                        }
                    }
                    return count;
                });
        // ^ A lambda body can be a whole block in { }, ending with return.
        return Reply.integer(added);
    }

    /** ZREM key member [member ...]  ->  how many members were removed */
    private Reply zrem(Command command) {
        Args.atLeast(command, 2);
        List<String> members = command.args().subList(1, command.argCount());
        int removed = store.modify(command.args().get(0), SortedSetValue.class,
                SortedSetValue::new, zset -> {
                    int count = 0;
                    for (String member : members) {
                        if (zset.remove(member)) {
                            count++;
                        }
                    }
                    return count;
                });
        return Reply.integer(removed);
    }

    /** ZRANGE key start stop [WITHSCORES]  ->  members in score order */
    private Reply zrange(Command command) {
        boolean withScores = command.argCount() == 4
                && command.args().get(3).equalsIgnoreCase("WITHSCORES");
        if (command.argCount() != 3 && !withScores) {
            throw new CommandException("syntax error, expected: ZRANGE key start stop [WITHSCORES]");
        }
        long start = Args.parseLong(command.args().get(1));
        long stop = Args.parseLong(command.args().get(2));
        List<ScoredMember> range = store.read(command.args().get(0), SortedSetValue.class,
                SortedSetValue::new, zset -> zset.range(start, stop));
        List<String> reply = new ArrayList<>();
        for (ScoredMember m : range) {
            reply.add(m.member());
            if (withScores) {
                reply.add(ScoreFormat.format(m.score()));
                // ^ Redis WITHSCORES interleaves: member, score, member, score.
            }
        }
        return Reply.bulkArray(reply);
        // ^ Redis sends scores as bulk STRINGS, not numbers, so a client gets
        //   the exact text. We do the same.
    }

    /** ZRANK key member  ->  0-based position by score, or (nil) */
    private Reply zrank(Command command) {
        Args.exactly(command, 2);
        String member = command.args().get(1);
        Integer rank = store.read(command.args().get(0), SortedSetValue.class,
                SortedSetValue::new, zset -> zset.rank(member));
        return rank == null ? Reply.NIL : Reply.integer(rank);
    }

    /** ZSCORE key member  ->  the score, or (nil) */
    private Reply zscore(Command command) {
        Args.exactly(command, 2);
        String member = command.args().get(1);
        Double score = store.read(command.args().get(0), SortedSetValue.class,
                SortedSetValue::new, zset -> zset.score(member));
        return score == null ? Reply.NIL : Reply.bulk(ScoreFormat.format(score));
    }

    /** ZCARD key  ->  number of members */
    private Reply zcard(Command command) {
        Args.exactly(command, 1);
        int size = store.read(command.args().get(0), SortedSetValue.class,
                SortedSetValue::new, SortedSetValue::size);
        return Reply.integer(size);
    }
}
