package com.miniredis.store;

/**
 * A plain string value, as stored by SET.
 *
 * Immutable: "changing" a string (INCR) means storing a new StringValue.
 * Because it can never change, many threads can read it with no locking.
 *
 * @param value the stored text, never null
 */
public record StringValue(String value) implements RedisValue {
// ^ A record can implement an interface like any class. Records are always
//   "final" (no subclasses), which a sealed interface requires.

    @Override
    public String typeName() {
        return "string";
    }

    @Override
    public boolean isEmpty() {
        return false;
        // ^ Strings are never deleted automatically, unlike empty collections.
    }
}
