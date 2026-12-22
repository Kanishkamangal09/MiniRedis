package com.miniredis.persistence;

import java.io.IOException;

/**
 * Thrown when the append-only file cannot be read or written.
 *
 * Wraps the checked {@link IOException} in an unchecked exception so it can
 * travel through command handlers (which cannot declare checked exceptions)
 * up to the executor, which turns it into an error reply.
 */
public class PersistenceException extends RuntimeException {

    public PersistenceException(String message, IOException cause) {
        super(message + ": " + cause.getMessage(), cause);
        // ^ Keeping the original exception as the "cause" preserves its stack
        //   trace. When this is printed you see both: our explanation and
        //   the low-level reason (disk full, permission denied, ...).
    }
}
