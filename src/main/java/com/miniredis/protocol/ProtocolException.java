package com.miniredis.protocol;

/**
 * The bytes received do not follow the RESP2 protocol, for example an array
 * element that does not start with '$', or a negative length.
 *
 * A protocol error means we no longer know where the next command starts, so
 * the server replies with an error and closes the connection, as Redis does.
 */
public class ProtocolException extends RuntimeException {

    public ProtocolException(String message) {
        super(message);
    }
}
