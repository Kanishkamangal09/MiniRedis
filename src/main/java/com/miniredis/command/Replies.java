package com.miniredis.command;

import java.util.List;

/**
 * Turns results into reply text for our simple line protocol.
 *
 * Every reply is ONE line. This class is the only place that knows that.
 * In Phase 8 the RESP2 protocol needs typed replies (integer vs string vs
 * array); having all formatting here means Phase 8 changes this class
 * instead of every command.
 */
final class Replies {

    static final String OK = "OK";
    static final String NIL = "(nil)";
    static final String EMPTY_ARRAY = "(empty array)";
    // ^ The same text redis-cli prints, so output looks familiar.

    private Replies() {
    }

    static String integer(long value) {
        return String.valueOf(value);
    }

    /** true -> "1", false -> "0", how Redis reports yes/no answers. */
    static String bool(boolean value) {
        return value ? "1" : "0";
    }

    /** A string that may be missing: the value itself, or (nil). */
    static String bulk(String value) {
        return value == null ? NIL : value;
    }

    /**
     * Several values on one line, separated by spaces.
     *
     * This is unambiguous only because our parser splits on whitespace, so no
     * stored value can contain a space. A limitation of the text protocol,
     * fixed by RESP2 in Phase 8.
     */
    static String array(List<String> values) {
        return values.isEmpty() ? EMPTY_ARRAY : String.join(" ", values);
        // ^ String.join(" ", [a, b, c]) gives "a b c".
    }

    /**
     * Formats a sorted-set score the way Redis does: 10.0 as "10",
     * 2.5 as "2.5", infinity as "inf".
     */
    static String score(double value) {
        if (Double.isInfinite(value)) {
            return value > 0 ? "inf" : "-inf";
        }
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return String.valueOf((long) value);
            // ^ Math.rint rounds to the nearest whole number. If that changes
            //   nothing, the score is whole, so print it without ".0". The size
            //   limit avoids overflowing a long on huge numbers.
        }
        return String.valueOf(value);
    }
}
