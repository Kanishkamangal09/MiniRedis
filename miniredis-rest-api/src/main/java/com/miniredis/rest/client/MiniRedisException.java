package com.miniredis.rest.client;

/**
 * Base class for everything that can go wrong when talking to MiniRedis.
 * The two subclasses separate "could not talk to it" from "it said no",
 * because the REST layer must answer them differently (503 vs 4xx).
 */
public class MiniRedisException extends RuntimeException {

    public MiniRedisException(String message, Throwable cause) {
        super(message, cause);
    }

    public MiniRedisException(String message) {
        super(message);
    }
}
