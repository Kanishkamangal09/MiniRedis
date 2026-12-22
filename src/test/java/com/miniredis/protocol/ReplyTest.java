package com.miniredis.protocol;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The human-readable display form used by tests and logs. */
class ReplyTest {

    @Test
    void displayStrings() {
        assertEquals("OK", Reply.OK.toDisplayString());
        assertEquals("ERR x", Reply.error("ERR x").toDisplayString());
        assertEquals("1", Reply.bool(true).toDisplayString());
        assertEquals("0", Reply.bool(false).toDisplayString());
        assertEquals("(nil)", Reply.NIL.toDisplayString());
        assertEquals("a b", Reply.bulkArray(List.of("a", "b")).toDisplayString());
        assertEquals("(empty array)", Reply.EMPTY_ARRAY.toDisplayString());
    }

    @Test
    void repliesCompareByContent() {
        assertEquals(Reply.bulk("x"), new Reply.BulkString("x"));
        assertEquals(Reply.integer(5), new Reply.IntegerReply(5));
        // ^ Records give equals() for free, which is what makes typed replies
        //   easy to assert in tests.
    }
}
