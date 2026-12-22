package com.miniredis.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A reply from the server, with its TYPE preserved.
 *
 * Until Phase 7, replies were plain strings, so "3" could not be told apart
 * from the integer 3, and a missing value "(nil)" could not be told apart from
 * a stored value that happened to be the text "(nil)". RESP2 sends the type on
 * the wire, so the server must know it. These five types are all of RESP2:
 *
 * <pre>
 *   type           example          on the wire               used for
 *   SimpleString   OK               +OK\r\n                   status replies
 *   ErrorReply     ERR bad thing    -ERR bad thing\r\n        errors
 *   IntegerReply   3                :3\r\n                    counts, lengths, 1/0
 *   BulkString     alice            $5\r\nalice\r\n           stored values
 *                  (nil)            $-1\r\n                   missing value
 *   ArrayReply     [a, b]           *2\r\n$1\r\na\r\n$1\r\nb\r\n   lists of values
 * </pre>
 */
public sealed interface Reply {

    /** A short status text that never contains CR or LF, e.g. OK or PONG. */
    record SimpleString(String value) implements Reply {
    }

    /** An error. The message starts with a code word: "ERR ..." or "WRONGTYPE ...". */
    record ErrorReply(String message) implements Reply {
    }

    /** A whole number. */
    record IntegerReply(long value) implements Reply {
    }

    /**
     * A stored value. Unlike a SimpleString it may contain ANY characters,
     * spaces and newlines included, because its length is sent first.
     * A null value is the "null bulk string": Redis's way of saying "no value".
     */
    record BulkString(String value) implements Reply {
    }

    /** An ordered list of replies (in practice, of bulk strings). */
    record ArrayReply(List<Reply> elements) implements Reply {
    }
    // ^ Records declared inside an interface are automatically public and
    //   static. Grouping them here keeps all five types in one readable place,
    //   and lets callers write Reply.IntegerReply, Reply.BulkString, ...

    // ---------- shortcuts used by the command classes ----------
    // Fields in an interface are automatically public static final constants.

    Reply OK = new SimpleString("OK");
    Reply NIL = new BulkString(null);
    Reply EMPTY_ARRAY = new ArrayReply(List.of());

    static Reply simple(String value) {
        return new SimpleString(value);
    }

    static Reply error(String message) {
        return new ErrorReply(message);
    }

    static Reply integer(long value) {
        return new IntegerReply(value);
    }

    /** true -> :1, false -> :0, how Redis answers yes/no questions. */
    static Reply bool(boolean value) {
        return new IntegerReply(value ? 1 : 0);
    }

    /** A value that may be missing: a bulk string, or the null bulk string. */
    static Reply bulk(String value) {
        return new BulkString(value);
    }

    /** An array of bulk strings, e.g. the result of LRANGE. */
    static Reply bulkArray(List<String> values) {
        List<Reply> elements = new ArrayList<>(values.size());
        for (String v : values) {
            elements.add(new BulkString(v));
        }
        return new ArrayReply(elements);
    }

    /**
     * A one-line, human-readable form, close to what redis-cli prints:
     * OK, 3, alice, (nil), "a b c" for arrays, (empty array).
     *
     * Used by tests and logs only, never sent on the wire. It is lossy (an
     * array element containing a space is ambiguous), so tests about such
     * values compare Reply objects instead.
     */
    default String toDisplayString() {
    // ^ A DEFAULT method: an interface method WITH a body. Every Reply type
    //   gets it for free.
        return switch (this) {
        // ^ Pattern-matching switch over a sealed interface again: the
        //   compiler checks that all five reply types are covered.
            case SimpleString s -> s.value();
            case ErrorReply e -> e.message();
            case IntegerReply i -> String.valueOf(i.value());
            case BulkString b -> b.value() == null ? "(nil)" : b.value();
            case ArrayReply a -> a.elements().isEmpty()
                    ? "(empty array)"
                    : a.elements().stream().map(Reply::toDisplayString).collect(Collectors.joining(" "));
        };
    }
}
