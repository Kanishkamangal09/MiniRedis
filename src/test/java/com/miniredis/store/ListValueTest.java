package com.miniredis.store;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The list data structure on its own: no store, no commands. */
class ListValueTest {

    private ListValue listOf(String... items) {
    // ^ "String..." is VARARGS: callers may pass any number of Strings,
    //   and inside the method "items" is a String[] array.
        ListValue list = new ListValue();
        list.pushRight(List.of(items));
        return list;
    }

    @Test
    void pushLeftInsertsEachValueAtTheHead() {
        ListValue list = new ListValue();
        assertEquals(3, list.pushLeft(List.of("a", "b", "c")));
        assertEquals(List.of("c", "b", "a"), list.range(0, -1));
        // ^ a goes in first, then b in front of it, then c in front of both.
    }

    @Test
    void pushRightAppendsInOrder() {
        assertEquals(List.of("a", "b", "c"), listOf("a", "b", "c").range(0, -1));
    }

    @Test
    void popsTakeFromTheCorrectEnd() {
        ListValue list = listOf("a", "b", "c");
        assertEquals("a", list.popLeft());
        assertEquals("c", list.popRight());
        assertEquals(List.of("b"), list.range(0, -1));
    }

    @Test
    void popOnEmptyListReturnsNull() {
        ListValue list = new ListValue();
        assertNull(list.popLeft());
        assertNull(list.popRight());
        assertTrue(list.isEmpty());
    }

    @Test
    void rangeWithPositiveIndexesIsInclusive() {
        assertEquals(List.of("b", "c"), listOf("a", "b", "c", "d").range(1, 2));
    }

    @Test
    void rangeWithNegativeIndexesCountsFromTheEnd() {
        ListValue list = listOf("a", "b", "c", "d");
        assertEquals(List.of("c", "d"), list.range(-2, -1));
        assertEquals(List.of("d"), list.range(-1, -1));
    }

    @Test
    void rangeClampsOutOfBoundsIndexes() {
        ListValue list = listOf("a", "b", "c");
        assertEquals(List.of("a", "b", "c"), list.range(-100, 100));
    }

    @Test
    void rangeReturnsEmptyWhenStartIsAfterStop() {
        ListValue list = listOf("a", "b", "c");
        assertTrue(list.range(2, 1).isEmpty());
        assertTrue(list.range(5, 10).isEmpty());
    }

    @Test
    void rangeOnEmptyListIsEmpty() {
        assertTrue(new ListValue().range(0, -1).isEmpty());
    }
}
