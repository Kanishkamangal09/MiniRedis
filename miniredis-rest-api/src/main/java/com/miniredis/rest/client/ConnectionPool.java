package com.miniredis.rest.client;

import java.time.Duration;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * A small pool of reusable connections to MiniRedis.
 *
 * WHY a pool: opening a TCP connection costs a network round trip (the TCP
 * "handshake"). Doing that for every HTTP request would roughly double the
 * latency of each one. Instead, connections are opened once and lent out:
 * <pre>
 *   web request A: borrow -> SET -> give back
 *   web request B: borrow (gets the same socket A used) -> GET -> give back
 * </pre>
 * WHY a size limit: without one, a traffic spike would open thousands of
 * sockets to MiniRedis. With {@code maxSize}, extra requests wait (up to
 * {@code borrowTimeout}) for a connection to come back.
 *
 * Connections are created LAZILY, on first use. So the web app starts even
 * when MiniRedis is down, and its health endpoint can report the problem.
 */
final class ConnectionPool implements AutoCloseable {

    private final Supplier<RespConnection> factory;
    private final LinkedBlockingDeque<RespConnection> idle = new LinkedBlockingDeque<>();
    // ^ Connections not currently lent out. A thread-safe double-ended queue:
    //   we take from and return to the FRONT, so the most recently used
    //   connection is reused first (it is the one most likely still healthy).
    private final Semaphore permits;
    // ^ A SEMAPHORE is a counter of "tickets". acquire() takes one and waits if
    //   none are left; release() gives one back. With maxSize tickets, at most
    //   maxSize connections can be lent out at the same time.
    private final Duration borrowTimeout;
    private volatile boolean closed;
    // ^ "volatile" guarantees that when one thread sets closed = true, every
    //   other thread sees the new value immediately rather than a stale
    //   cached copy.

    ConnectionPool(Supplier<RespConnection> factory, int maxSize, Duration borrowTimeout) {
        if (maxSize < 1) {
            throw new IllegalArgumentException("pool size must be at least 1");
        }
        this.factory = factory;
        this.permits = new Semaphore(maxSize, true);
        // ^ "true" = fair: waiting threads get tickets in arrival order.
        this.borrowTimeout = borrowTimeout;
    }

    /**
     * Lends out a connection. Every borrow MUST be matched by a giveBack,
     * which callers guarantee with try/finally.
     */
    RespConnection borrow() {
        if (closed) {
            throw new MiniRedisConnectionException("connection pool is closed");
        }
        try {
            if (!permits.tryAcquire(borrowTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new MiniRedisConnectionException(
                        "all MiniRedis connections are busy (waited " + borrowTimeout.toMillis() + " ms)");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MiniRedisConnectionException("interrupted while waiting for a connection", e);
        }
        RespConnection connection = idle.pollFirst();
        if (connection != null) {
            return connection;
        }
        try {
            return factory.get();
            // ^ No idle connection: open a new one. We hold a ticket, so the
            //   total never exceeds maxSize.
        } catch (RuntimeException e) {
            permits.release();
            // ^ Opening failed, so hand the ticket back, or the pool would
            //   slowly "leak" tickets until nobody could borrow at all.
            throw e;
        }
    }

    /** Returns a connection. Broken connections are closed instead of reused. */
    void giveBack(RespConnection connection) {
        if (connection.isBroken() || closed) {
            connection.close();
        } else {
            idle.offerFirst(connection);
        }
        permits.release();
    }

    /** Throws away all idle connections, e.g. after detecting a server restart. */
    void clearIdle() {
        RespConnection c;
        while ((c = idle.pollFirst()) != null) {
            c.close();
        }
    }

    int idleCount() {
        return idle.size();
    }

    @Override
    public void close() {
        closed = true;
        clearIdle();
    }
}
