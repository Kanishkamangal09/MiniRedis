package com.miniredis.rest.client;

import com.miniredis.command.CommandExecutor;
import com.miniredis.server.RedisServer;
import com.miniredis.store.MemoryStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client on its own, WITHOUT Spring, against a real MiniRedis server
 * started inside the test on a random port.
 */
class MiniRedisClientTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private RedisServer server;
    private SimpleMeterRegistry metrics;
    private MiniRedisClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = startServer(0);
        metrics = new SimpleMeterRegistry();
        // ^ An in-memory metrics registry from Micrometer, ideal for tests.
        client = clientFor(server.port(), 4);
    }

    @AfterEach
    void tearDown() {
        client.close();
        server.stop();
    }

    private static RedisServer startServer(int port) throws IOException {
        RedisServer s = new RedisServer(port, new CommandExecutor(new MemoryStore()));
        s.start();
        return s;
    }

    private MiniRedisClient clientFor(int port, int poolSize) {
        return new MiniRedisClient("localhost", port, poolSize, TIMEOUT, TIMEOUT, TIMEOUT, metrics);
    }

    // ---------- typed commands ----------

    @Test
    void basicCommands() {
        assertEquals("PONG", client.ping());
        client.set("name", "alice");
        assertEquals(Optional.of("alice"), client.get("name"));
        assertEquals(Optional.empty(), client.get("missing"));
        assertTrue(client.exists("name"));
        assertEquals(-1, client.ttl("name"));
        assertTrue(client.delete("name"));
        assertFalse(client.delete("name"));
        assertEquals(-2, client.ttl("name"));
    }

    @Test
    void setWithTtl() {
        client.set("session", "token", 60);
        assertEquals(60, client.ttl("session"));
    }

    @Test
    void incrementCountsUp() {
        assertEquals(1, client.increment("hits"));
        assertEquals(2, client.increment("hits"));
    }

    @Test
    void valuesWithSpacesNewlinesAndUnicodeRoundTrip() {
        String value = "line one\nline two, café ☕";
        client.set("k", value);
        assertEquals(Optional.of(value), client.get("k"));
    }

    @Test
    void untypedExecuteReturnsJavaValues() {
        assertEquals(3L, client.execute("RPUSH", "l", "a", "b", "c"));
        assertEquals(List.of("a", "b", "c"), client.execute("LRANGE", "l", "0", "-1"));
    }

    // ---------- errors ----------

    @Test
    void errorReplyBecomesServerExceptionAndConnectionStaysUsable() {
        client.execute("RPUSH", "list", "a");
        MiniRedisServerException e = assertThrows(MiniRedisServerException.class, () -> client.get("list"));
        assertTrue(e.isWrongType());
        assertEquals("PONG", client.ping());
        // ^ An error REPLY leaves the connection healthy.
    }

    @Test
    void unreachableServerIsAConnectionException() {
        server.stop();
        assertThrows(MiniRedisConnectionException.class, () -> client.ping());
    }

    // ---------- retries after a server restart ----------

    @Test
    void idempotentCommandIsRetriedAfterServerRestart() throws IOException {
        client.set("k", "v");
        int port = server.port();
        server.stop();
        server = startServer(port);
        // ^ Same port, brand-new server (empty memory). The client's pooled
        //   connection still points at the OLD server and is now dead.
        client.set("k", "fresh");
        // ^ Fails on the dead connection, is retried on a new one, succeeds.
        assertEquals(Optional.of("fresh"), client.get("k"));
    }

    @Test
    void incrementIsNotRetriedAfterServerRestart() throws IOException {
        client.increment("n");
        int port = server.port();
        server.stop();
        server = startServer(port);
        assertThrows(MiniRedisConnectionException.class, () -> client.increment("n"));
        // ^ Not retried: the client cannot know whether the INCR reached a
        //   server, so it reports the failure instead of risking a double count.
        assertEquals(1, client.increment("n"));
        // ^ The broken connection was discarded, so the next call works. The
        //   new server started empty, hence 1.
    }

    // ---------- pooling and concurrency ----------

    @Test
    void connectionsAreReused() {
        for (int i = 0; i < 50; i++) {
            client.ping();
        }
        assertEquals(1, poolIdleCount());
        // ^ 50 sequential commands needed only ONE connection, which is now
        //   back in the pool, idle. Without pooling, that would have been 50
        //   TCP handshakes.
    }

    private int poolIdleCount() {
        try {
            var field = MiniRedisClient.class.getDeclaredField("pool");
            field.setAccessible(true);
            return ((ConnectionPool) field.get(client)).idleCount();
            // ^ Reflection reads a private field. Acceptable in a test to
            //   observe internals; never do this in application code.
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void manyThreadsShareASmallPoolSafely() throws Exception {
        int threads = 20;
        int perThread = 100;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            futures.add(pool.submit(() -> {
                for (int i = 0; i < perThread; i++) {
                    client.increment("shared");
                }
                return null;
            }));
        }
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertEquals(Optional.of(String.valueOf(threads * perThread)), client.get("shared"));
        // ^ 20 threads, only 4 connections, 2000 increments, none lost.
    }

    @Test
    void poolWaitsThenGivesUpWhenEveryConnectionIsBusy() {
        ConnectionPool tiny = new ConnectionPool(
                () -> new RespConnection("localhost", server.port(), TIMEOUT, TIMEOUT),
                2, Duration.ofMillis(100));
        RespConnection a = tiny.borrow();
        RespConnection b = tiny.borrow();
        assertThrows(MiniRedisConnectionException.class, tiny::borrow);
        // ^ Both connections are lent out; the third borrower waits 100 ms, then fails.
        tiny.giveBack(a);
        RespConnection c = tiny.borrow();
        // ^ After a give-back, borrowing works again (and reuses a's socket).
        tiny.giveBack(b);
        tiny.giveBack(c);
        tiny.close();
    }

    // ---------- metrics ----------

    @Test
    void commandsAreTimedWithOutcomeTags() {
        client.ping();
        client.ping();
        client.execute("RPUSH", "l", "x");
        assertThrows(MiniRedisServerException.class, () -> client.get("l"));
        assertEquals(2, metrics.get("miniredis.client.commands")
                .tags("command", "PING", "outcome", "success").timer().count());
        assertEquals(1, metrics.get("miniredis.client.commands")
                .tags("command", "GET", "outcome", "server_error").timer().count());
    }
}
