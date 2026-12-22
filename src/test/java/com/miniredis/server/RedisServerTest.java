package com.miniredis.server;

import com.miniredis.command.CommandExecutor;
import com.miniredis.store.MemoryStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration tests: a real server on a real (random) port, and a real socket
 * client talking to it. Slower than unit tests but proves the layers fit.
 */
class RedisServerTest {

    private MemoryStore store;
    private RedisServer server;

    @BeforeEach
    void startServer() throws IOException {
        store = new MemoryStore();
        server = new RedisServer(0, new CommandExecutor(store));
        // ^ Port 0 = "any free port". Tests must never hard-code 6379: it may
        //   be busy (real Redis, or a previous test run), and two tests could
        //   collide.
        server.start();
    }

    @AfterEach
    void stopServer() {
    // ^ @AfterEach runs after every test, even if the test failed. We must
    //   release the port or the next test could not bind.
        server.stop();
    }

    /**
     * Tiny test-only client: opens a socket, lets us send a line and read a line.
     * Implements AutoCloseable so it works with try-with-resources.
     */
    private static class TestClient implements AutoCloseable {
        private final Socket socket;
        private final BufferedReader in;
        private final BufferedWriter out;

        TestClient(int port) throws IOException {
            socket = new Socket("localhost", port);
            socket.setSoTimeout(5_000);
            // ^ If the server never replies, readLine() throws after 5 s
            //   instead of hanging the whole test run forever.
            // ^ The CLIENT side of a connection. "localhost" = this machine.
            //   This call performs the TCP handshake with our ServerSocket.
            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        }

        String send(String line) throws IOException {
            out.write(line);
            out.write('\n');
            out.flush();
            return in.readLine();
            // ^ Request, then wait for exactly one reply line.
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    @Test
    void serverReportsBoundPort() {
        assertTrue(server.port() > 0);
    }

    @Test
    void pingOverTheNetwork() throws IOException {
        try (TestClient client = new TestClient(server.port())) {
            assertEquals("PONG", client.send("PING"));
        }
    }

    @Test
    void setAndGetOverTheNetwork() throws IOException {
        try (TestClient client = new TestClient(server.port())) {
            assertEquals("OK", client.send("SET name alice"));
            assertEquals("alice", client.send("GET name"));
        }
        assertEquals("alice", store.get("name"));
        // ^ Confirms the data reached the real store behind the server.
    }

    @Test
    void errorsAreRepliedNotFatal() throws IOException {
        try (TestClient client = new TestClient(server.port())) {
            assertTrue(client.send("NOPE").startsWith("ERR"));
            assertEquals("PONG", client.send("PING"));
            // ^ The connection is still usable after an error.
        }
    }

    @Test
    void quitClosesConnection() throws IOException {
        try (TestClient client = new TestClient(server.port())) {
            assertEquals("BYE", client.send("QUIT"));
            assertNull(client.in.readLine());
            // ^ readLine() returning null means the SERVER closed the socket.
        }
    }

    @Test
    void secondClientIsServedAfterFirstDisconnects() throws IOException {
        try (TestClient first = new TestClient(server.port())) {
            first.send("SET shared yes");
        }
        try (TestClient second = new TestClient(server.port())) {
            assertEquals("yes", second.send("GET shared"));
            // ^ Both clients hit the same store: state outlives a connection.
        }
    }

    // ---------- Phase 5: concurrency ----------

    @Test
    void twoClientsAreServedAtTheSameTime() throws IOException {
        try (TestClient first = new TestClient(server.port());
             TestClient second = new TestClient(server.port())) {
            // "first" stays connected and idle. In Phase 3 this test would
            // hang here: the acceptor was busy with "first".
            assertEquals("PONG", second.send("PING"));
            assertEquals("PONG", first.send("PING"));
        }
    }

    @Test
    void manyClientsIncrementingConcurrentlyLoseNothing() throws Exception {
        int clients = 20;
        int perClient = 200;
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        CountDownLatch startGun = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < clients; i++) {
            futures.add(pool.submit(() -> {
                try (TestClient c = new TestClient(server.port())) {
                    startGun.await();
                    for (int j = 0; j < perClient; j++) {
                        c.send("INCR hits");
                    }
                }
                return null;
            }));
        }
        startGun.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        try (TestClient c = new TestClient(server.port())) {
            assertEquals(String.valueOf(clients * perClient), c.send("GET hits"));
            // ^ 20 clients x 200 INCR over real sockets = exactly 4000.
        }
    }

    @Test
    void stopDisconnectsIdleClients() throws IOException {
        TestClient idle = new TestClient(server.port());
        assertEquals("PONG", idle.send("PING"));
        server.stop();
        assertNull(idle.in.readLine());
        // ^ The server closed our socket during stop(); we read end-of-stream.
        idle.close();
        assertEquals(0, server.connectedClients());
    }

    @Test
    void portIsReleasedAfterStop() throws IOException {
        int port = server.port();
        server.stop();
        assertThrows(IOException.class, () -> new TestClient(port));
        // ^ Nobody is listening any more, so connecting must fail.
    }

    @Test
    void rejectsInvalidPort() {
        assertThrows(IllegalArgumentException.class,
                () -> new RedisServer(70000, new CommandExecutor(store)));
    }

    @Test
    void portBeforeStartIsAnError() {
        RedisServer unstarted = new RedisServer(0, new CommandExecutor(store));
        assertThrows(IllegalStateException.class, unstarted::port);
    }
}
