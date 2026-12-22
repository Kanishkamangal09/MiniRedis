package com.miniredis.server;

import com.miniredis.command.CommandExecutor;
import com.miniredis.protocol.InlineParser;
import com.miniredis.protocol.Reply;
import com.miniredis.protocol.RespEncoder;
import com.miniredis.protocol.RespReader;
import com.miniredis.store.MemoryStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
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
     * Tiny test-only RESP client: sends commands as RESP arrays (like
     * redis-cli) and reads typed replies. Implements AutoCloseable so it works
     * with try-with-resources.
     */
    private static class TestClient implements AutoCloseable {
        private final Socket socket;
        private final RespReader in;
        private final OutputStream out;

        TestClient(int port) throws IOException {
            socket = new Socket("localhost", port);
            socket.setSoTimeout(5_000);
            // ^ If the server never replies, a read throws after 5 s
            //   instead of hanging the whole test run forever.
            in = new RespReader(new BufferedInputStream(socket.getInputStream()));
            out = socket.getOutputStream();
        }

        /** Sends exact words as one RESP array and returns the typed reply. */
        Reply sendWords(String... words) throws IOException {
            out.write(RespEncoder.encodeCommand(List.of(words)));
            out.flush();
            return in.readReply();
        }

        /**
         * Convenience: splits a typed line into words, sends it as RESP, and
         * returns the reply in display form ("OK", "alice", "(nil)", ...).
         */
        String send(String line) throws IOException {
            List<String> words = InlineParser.tokenize(line);
            return sendWords(words.toArray(new String[0])).toDisplayString();
            // ^ toArray(new String[0]) converts a List<String> to a String[],
            //   which is what the String... parameter of sendWords expects.
        }

        /** Sends raw bytes exactly as given: for inline and malformed input. */
        void sendRaw(String text) throws IOException {
            out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.flush();
        }

        /** @return the next reply, or null once the server closed the connection */
        Reply readReply() throws IOException {
            return in.readReply();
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
            assertEquals("OK", client.send("QUIT"));
            // ^ Redis replies +OK to QUIT (Phase 3-7 MiniRedis said BYE).
            assertNull(client.readReply());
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
        assertNull(idle.readReply());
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

    // ---------- Phase 8: RESP2 ----------

    @Test
    void repliesHaveTheirRespTypes() throws IOException {
        try (TestClient c = new TestClient(server.port())) {
            assertEquals(new Reply.SimpleString("OK"), c.sendWords("SET", "k", "v"));
            assertEquals(new Reply.BulkString("v"), c.sendWords("GET", "k"));
            assertEquals(Reply.NIL, c.sendWords("GET", "missing"));
            assertEquals(new Reply.IntegerReply(1), c.sendWords("EXISTS", "k"));
            assertEquals(new Reply.IntegerReply(2), c.sendWords("LPUSH", "l", "a", "b"));
            assertEquals(Reply.bulkArray(List.of("b", "a")), c.sendWords("LRANGE", "l", "0", "-1"));
        }
    }

    @Test
    void valuesMayContainSpacesNewlinesAndUnicode() throws IOException {
        String tricky = "hello world\r\nsecond line, café ☕";
        // ^ Spaces, CR LF, and multi-byte UTF-8. With the old line protocol
        //   this value was impossible to store.
        try (TestClient c = new TestClient(server.port())) {
            c.sendWords("SET", "k", tricky);
            assertEquals(new Reply.BulkString(tricky), c.sendWords("GET", "k"));
        }
        assertEquals(tricky, store.get("k"));
    }

    @Test
    void inlineCommandsFromNetcatStillWork() throws IOException {
        try (TestClient c = new TestClient(server.port())) {
            c.sendRaw("SET greeting \"hi there\"\r\n");
            assertEquals(Reply.OK, c.readReply());
            c.sendRaw("\n");
            // ^ A blank line gets no reply at all...
            c.sendRaw("GET greeting\n");
            assertEquals(new Reply.BulkString("hi there"), c.readReply());
            // ^ ...so the next reply we read belongs to GET.
        }
    }

    @Test
    void pipelinedCommandsAreAnsweredInOrder() throws IOException {
        try (TestClient c = new TestClient(server.port())) {
            c.sendRaw("*3\r\n$3\r\nSET\r\n$1\r\nn\r\n$1\r\n1\r\n"
                    + "*2\r\n$4\r\nINCR\r\n$1\r\nn\r\n"
                    + "*2\r\n$4\r\nINCR\r\n$1\r\nn\r\n");
            // ^ Three commands in one write, without waiting for any reply.
            assertEquals(Reply.OK, c.readReply());
            assertEquals(Reply.integer(2), c.readReply());
            assertEquals(Reply.integer(3), c.readReply());
        }
    }

    @Test
    void protocolErrorRepliesAndClosesConnection() throws IOException {
        try (TestClient c = new TestClient(server.port())) {
            c.sendRaw("*1\r\n:5\r\n");
            // ^ An array element must be a bulk string ($), not an integer (:).
            Reply reply = c.readReply();
            assertTrue(reply.toDisplayString().startsWith("ERR Protocol error"), reply.toString());
            assertNull(c.readReply());
        }
    }

    @Test
    void oversizedBulkLengthIsRejectedWithoutAllocating() throws IOException {
        try (TestClient c = new TestClient(server.port())) {
            c.sendRaw("*1\r\n$2000000000\r\n");
            // ^ Claims a 2 GB value. Must be refused, not allocated.
            assertTrue(c.readReply().toDisplayString().startsWith("ERR Protocol error"));
        }
        try (TestClient c = new TestClient(server.port())) {
            assertEquals("PONG", c.send("PING"));
            // ^ The server is still healthy for everyone else.
        }
    }

    // ---------- Phase 10: many connections ----------

    @Test
    void manyIdleClientsDoNotBlockAnActiveOne() throws IOException {
        // Phase 5-9 regression: with a fixed pool of 64 threads, 64 idle
        // connections locked everyone else out. With virtual threads, 300
        // idle connections cost almost nothing.
        List<TestClient> idle = new ArrayList<>();
        try {
            for (int i = 0; i < 300; i++) {
                idle.add(new TestClient(server.port()));
            }
            try (TestClient active = new TestClient(server.port())) {
                assertEquals("PONG", active.send("PING"));
            }
            assertEquals("PONG", idle.get(0).send("PING"));
            assertEquals("PONG", idle.get(299).send("PING"));
        } finally {
            for (TestClient c : idle) {
                c.close();
            }
        }
    }

    @Test
    void clientBeyondLimitIsRefusedWithAnError() throws IOException {
        RedisServer limited = new RedisServer(0, 2, new CommandExecutor(store));
        limited.start();
        try (TestClient a = new TestClient(limited.port());
             TestClient b = new TestClient(limited.port())) {
            assertEquals("PONG", a.send("PING"));
            assertEquals("PONG", b.send("PING"));
            // ^ Make sure both are fully registered before the third connects.
            try (TestClient c = new TestClient(limited.port())) {
                assertEquals(Reply.error("ERR max number of clients reached"), c.readReply());
                assertNull(c.readReply());
                // ^ Told why, then disconnected: no silent hanging.
            }
        } finally {
            limited.stop();
        }
    }
}
