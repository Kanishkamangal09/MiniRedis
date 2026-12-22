package com.miniredis.store;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * A Redis sorted set: unique members, each with a numeric score, kept in
 * order of score. The classic use is a leaderboard.
 *
 * Ordering: by score ascending; members with EQUAL scores are ordered
 * alphabetically, exactly like Redis.
 *
 * Two structures, each answering a different question fast:
 * <pre>
 *   scores   HashMap  member -> score     "what is amy's score?"   O(1)
 *   ordered  TreeSet  (score, member)     "who is in 3rd place?"   in order
 * </pre>
 * Every change updates both, so they always agree.
 *
 * Complexity:
 * <pre>
 *   add / remove   O(log n)   TreeSet is a red-black tree (self-balancing)
 *   score          O(1)
 *   range          O(stop)    walk the tree in order
 *   rank           O(n)       see the note on rank()
 * </pre>
 */
public final class SortedSetValue implements RedisValue {

    /**
     * One member with its score, as returned by range().
     */
    public record ScoredMember(String member, double score) {
    }

    private static final Comparator<ScoredMember> ORDER =
            Comparator.comparingDouble(ScoredMember::score)
                    .thenComparing(ScoredMember::member);
    // ^ A COMPARATOR tells a sorted collection how to order elements. This one
    //   is built in two steps: compare by score; if the scores are equal,
    //   compare by member name. "ScoredMember::score" is a method reference
    //   meaning "call score() on each element".
    //   The tie-break matters: TreeSet treats two elements that compare as
    //   EQUAL as the same element, so without it, two players with score 10
    //   could not both be in the set.

    private final Map<String, Double> scores = new HashMap<>();
    private final TreeSet<ScoredMember> ordered = new TreeSet<>(ORDER);
    // ^ A TreeSet keeps its elements sorted at all times, using the comparator.
    //   Iterating it always goes from smallest to largest.

    /**
     * Adds a member or updates its score.
     *
     * @return true if the member is new, false if only its score changed
     */
    public synchronized boolean add(String member, double score) {
        Double oldScore = scores.put(member, score);
        // ^ Double (capital D) is the object version of double, so it can be
        //   null. Map.put returns the previous score, or null if the member
        //   is new.
        if (oldScore != null) {
            ordered.remove(new ScoredMember(member, oldScore));
            // ^ The tree is sorted by score, so a member whose score changes
            //   must be taken out and re-inserted at its new position. We find
            //   the old element by rebuilding it from the old score.
        }
        ordered.add(new ScoredMember(member, score));
        return oldScore == null;
    }

    /** @return true if the member was present and removed */
    public synchronized boolean remove(String member) {
        Double oldScore = scores.remove(member);
        if (oldScore == null) {
            return false;
        }
        ordered.remove(new ScoredMember(member, oldScore));
        return true;
    }

    /** @return the member's score, or null if it is not in the set */
    public synchronized Double score(String member) {
        return scores.get(member);
    }

    /**
     * @return the member's 0-based position in score order, or null if absent
     */
    public synchronized Integer rank(String member) {
        Double score = scores.get(member);
        if (score == null) {
            return null;
        }
        return ordered.headSet(new ScoredMember(member, score)).size();
        // ^ headSet(x) is every element strictly smaller than x, and the
        //   number of elements before you IS your rank.
        //
        //   Honest complexity note: in Java's TreeSet, size() on a headSet
        //   COUNTS the elements one by one, so this is O(n). Real Redis gets
        //   O(log n) because its skip list stores, at each link, how many
        //   elements that link jumps over. A TreeSet does not track subtree
        //   sizes. Fine for an educational project, and a good interview
        //   talking point.
    }

    /**
     * @return a copy of the members between start and stop in score order,
     *         using Redis index rules (see {@link IndexRange})
     */
    public synchronized List<ScoredMember> range(long start, long stop) {
        return IndexRange.resolve(start, stop, ordered.size()).slice(ordered);
    }

    public synchronized int size() {
        return scores.size();
    }

    @Override
    public String typeName() {
        return "zset";
        // ^ Redis calls sorted sets "zset" internally, which is also why every
        //   sorted-set command starts with Z.
    }

    @Override
    public synchronized boolean isEmpty() {
        return scores.isEmpty();
    }
}
