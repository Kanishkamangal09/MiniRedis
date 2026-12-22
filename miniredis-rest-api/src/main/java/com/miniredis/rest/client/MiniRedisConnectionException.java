package com.miniredis.rest.client;

/**
 * MiniRedis could not be reached, or the connection broke mid-request:
 * server down, wrong host/port, network failure, timeout.
 */
public class MiniRedisConnectionException extends MiniRedisException {

    public MiniRedisConnectionException(String message, Throwable cause) {
        super(message, cause);
    }

    public MiniRedisConnectionException(String message) {
        super(message);
    }
}
