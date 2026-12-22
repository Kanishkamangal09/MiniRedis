package com.miniredis.rest.api;

/** The requested key does not exist in MiniRedis. Becomes HTTP 404. */
public class KeyNotFoundException extends RuntimeException {

    public KeyNotFoundException(String key) {
        super("key '" + key + "' does not exist");
    }
}
