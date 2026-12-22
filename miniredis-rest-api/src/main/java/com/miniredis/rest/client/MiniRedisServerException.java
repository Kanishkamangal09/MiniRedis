package com.miniredis.rest.client;

/**
 * MiniRedis answered, but with an error reply (a RESP "-" line), for example
 * "WRONGTYPE Operation against a key holding the wrong kind of value".
 */
public class MiniRedisServerException extends MiniRedisException {

    public MiniRedisServerException(String serverMessage) {
        super(serverMessage);
    }

    /** @return true for WRONGTYPE errors: the key exists but holds another type */
    public boolean isWrongType() {
        return getMessage().startsWith("WRONGTYPE");
    }
}
