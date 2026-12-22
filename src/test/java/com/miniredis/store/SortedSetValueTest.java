package com.miniredis.store;

import com.miniredis.store.SortedSetValue.ScoredMember;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The sorted set data structure on its own. */
class SortedSetValueTest {

    private List<String> members(SortedSetValue zset) {
        return zset.range(0, -1).stream().map(ScoredMember::member).toList();
        // ^ A STREAM processes a collection step by step: take each
        //   ScoredMember, map it to just its member name, collect into a list.
    }

    @Test
    void membersAreOrderedByScore() {
        SortedSetValue zset = new SortedSetValue();
        zset.add("amy", 120);
        zset.add("bob", 95);
        zset.add("cat", 140);
        assertEquals(List.of("bob", "amy", "cat"), members(zset));
    }

    @Test
    void equalScoresAreOrderedAlphabetically() {
        SortedSetValue zset = new SortedSetValue();
        zset.add("zed", 10);
        zset.add("amy", 10);
        assertEquals(List.of("amy", "zed"), members(zset));
        assertEquals(2, zset.size());
        // ^ Both are kept. Without the tie-break in the comparator, the TreeSet
        //   would see them as equal and keep only one.
    }

    @Test
    void addReturnsTrueOnlyForNewMembers() {
        SortedSetValue zset = new SortedSetValue();
        assertTrue(zset.add("amy", 1));
        assertFalse(zset.add("amy", 2));
    }

    @Test
    void updatingScoreMovesMember() {
        SortedSetValue zset = new SortedSetValue();
        zset.add("amy", 1);
        zset.add("bob", 2);
        zset.add("amy", 3);
        assertEquals(List.of("bob", "amy"), members(zset));
        assertEquals(3.0, zset.score("amy"));
        assertEquals(2, zset.size());
        // ^ Still two members: the old (amy, 1) element was removed from the
        //   tree, not left behind as a stale duplicate.
    }

    @Test
    void removeDeletesFromBothStructures() {
        SortedSetValue zset = new SortedSetValue();
        zset.add("amy", 1);
        assertTrue(zset.remove("amy"));
        assertFalse(zset.remove("amy"));
        assertNull(zset.score("amy"));
        assertTrue(zset.range(0, -1).isEmpty());
        assertTrue(zset.isEmpty());
    }

    @Test
    void rankIsZeroBasedPositionInScoreOrder() {
        SortedSetValue zset = new SortedSetValue();
        zset.add("amy", 120);
        zset.add("bob", 95);
        zset.add("cat", 140);
        assertEquals(0, zset.rank("bob"));
        assertEquals(1, zset.rank("amy"));
        assertEquals(2, zset.rank("cat"));
        assertNull(zset.rank("nobody"));
    }

    @Test
    void rangeIncludesScores() {
        SortedSetValue zset = new SortedSetValue();
        zset.add("amy", 2.5);
        assertEquals(List.of(new ScoredMember("amy", 2.5)), zset.range(0, 0));
    }
}
