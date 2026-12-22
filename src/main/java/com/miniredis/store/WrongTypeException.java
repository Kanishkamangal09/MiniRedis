package com.miniredis.store;

/**
 * Thrown when a command uses a key that holds a different type of value,
 * for example LPUSH on a key that holds a string.
 *
 * Redis replies to this with a special "WRONGTYPE" error rather than "ERR",
 * so it gets its own exception class that the executor can recognise.
 */
public class WrongTypeException extends RuntimeException {

    public WrongTypeException() {
        super("Operation against a key holding the wrong kind of value");
        // ^ Same wording as real Redis, so the error looks familiar.
    }
}
