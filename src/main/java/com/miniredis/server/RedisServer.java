package com.miniredis.server;

import com.miniredis.command.CommandExecutor;
import com.miniredis.protocol.ProtocolException;
import com.miniredis.protocol.Reply;
import com.miniredis.protocol.RespEncoder;
import com.miniredis.protocol.RespReader;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TCP server for MiniRedis.
 *
 * Protocol (Phase 8): RESP2, the Redis wire protocol.
 * <ul>
 *   <li>Commands arrive as RESP arrays (redis-cli, client libraries) or as
 *       inline text lines (netcat, telnet). Both are accepted.</li>
 *   <li>Every reply is sent in RESP2, whatever format the command used,
 *       exactly like Redis.</li>
 *   <li>Clients may PIPELINE: send many commands without waiting for each
 *       reply. Replies come back in the same order.</li>
 *   <li>{@code QUIT} replies +OK and closes the connection.</li>
 *   <li>A protocol error replies with an error and closes the connection,
 *       because the server can no longer tell where the next command starts.</li>
 * </ul>
 *
 * Concurrency (Phase 5): one acceptor thread hands each connection to a
 * fixed-size thread pool, so up to {@code maxClients} clients are served at
 * the same time. Further clients wait in the pool's queue until a thread
 * frees up. All clients share one {@link CommandExecutor} and therefore one
 * store, which is why the store must be thread-safe.
 */
public class RedisServer {

    /** The port real Redis uses. We default to it for familiarity. */
    public static final int DEFAULT_PORT = 6379;
    /** How many clients are served simultaneously by default. */
    public static final int DEFAULT_MAX_CLIENTS = 64;

    private final int requestedPort;
    private final int maxClients;
    private final CommandExecutor executor;
    private final Set<Socket> openClients = ConcurrentHashMap.newKeySet();
    // ^ Every live client socket, so stop() can close them all. A normal
    //   HashSet would break when the acceptor adds while a worker removes;
    //   this is the thread-safe set that ConcurrentHashMap provides.
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService workers;
    private final AtomicInteger workerCounter = new AtomicInteger();
    // ^ An AtomicInteger is an int that many threads can update safely
    //   WITHOUT a lock. incrementAndGet() reads, adds one and writes back as
    //   a single indivisible CPU operation. A plain "int counter; counter++"
    //   is actually three steps (read, add, write), and two threads can
    //   interleave them and produce the same number twice.
    // ^ The thread pool. "ExecutorService" is the interface: "something that
    //   runs tasks for me". We never create threads by hand for clients;
    //   we hand the pool a task and it picks a thread.

    public RedisServer(int port, CommandExecutor executor) {
        this(port, DEFAULT_MAX_CLIENTS, executor);
    }

    /**
     * @param port       the port to listen on, or 0 to let the OS pick a free one
     * @param maxClients how many clients may be served at once (pool size)
     * @param executor   the command executor every client will share
     */
    public RedisServer(int port, int maxClients, CommandExecutor executor) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be between 0 and 65535");
        }
        if (maxClients < 1) {
            throw new IllegalArgumentException("maxClients must be at least 1");
        }
        if (executor == null) {
            throw new IllegalArgumentException("executor must not be null");
        }
        this.requestedPort = port;
        this.maxClients = maxClients;
        this.executor = executor;
    }

    /**
     * Binds to the port and starts accepting clients. Returns as soon as the
     * port is bound.
     */
    public void start() throws IOException {
        serverSocket = new ServerSocket(requestedPort);
        workers = Executors.newFixedThreadPool(maxClients,
                r -> new Thread(r, "miniredis-worker-" + workerCounter.incrementAndGet()));
        // ^ A FIXED pool creates at most maxClients threads and reuses them.
        //   Creating a thread per connection and throwing it away is wasteful;
        //   creating unlimited threads lets a flood of clients exhaust memory.
        //   A fixed pool is the safe middle ground. Tasks beyond the limit
        //   wait in an internal queue.
        acceptThread = new Thread(this::acceptLoop, "miniredis-acceptor");
        acceptThread.start();
    }

    public int port() {
        if (serverSocket == null) {
            throw new IllegalStateException("server not started");
        }
        return serverSocket.getLocalPort();
    }

    /** @return number of clients currently connected */
    public int connectedClients() {
        return openClients.size();
    }

    /**
     * Stops accepting, disconnects every client, and shuts the pool down.
     * Safe to call more than once.
     */
    public void stop() {
        if (serverSocket == null) {
            return;
        }
        closeQuietly(serverSocket);
        // ^ Step 1: wake the acceptor thread (accept() throws) so no NEW
        //   clients get in.
        for (Socket client : openClients) {
            closeQuietly(client);
        }
        // ^ Step 2: close every live client socket. Worker threads are blocked
        //   in readLine(); a blocked socket read does NOT react to thread
        //   interruption, so the only way to free them is closing the socket,
        //   which makes readLine throw. This is a classic shutdown gotcha.
        workers.shutdownNow();
        // ^ Step 3: tell the pool to accept no more tasks and interrupt its
        //   threads. By now the workers are already finishing on their own.
        try {
            workers.awaitTermination(5, TimeUnit.SECONDS);
            // ^ Wait up to 5 s for them to actually exit, so stop() returning
            //   means "really stopped", which tests rely on.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            // ^ Standard idiom: if WE get interrupted while waiting, restore
            //   the interrupt flag so our caller can see it, and move on.
        }
    }

    public void awaitShutdown() throws InterruptedException {
        if (acceptThread != null) {
            acceptThread.join();
        }
    }

    // ---------- internals ----------

    private void acceptLoop() {
        System.out.println("MiniRedis listening on port " + port() + " (max " + maxClients + " concurrent clients)");
        while (true) {
            Socket client;
            try {
                client = serverSocket.accept();
            } catch (SocketException e) {
                System.out.println("MiniRedis stopped");
                return;
            } catch (IOException e) {
                System.err.println("accept failed: " + e.getMessage());
                continue;
            }
            openClients.add(client);
            workers.submit(() -> handleClient(client));
            // ^ THE Phase 5 change. Instead of serving the client here (and
            //   blocking the acceptor until it leaves), we hand the pool a task
            //   and immediately loop back to accept() for the next client.
            //   The lambda captures "client" so each task serves its own socket.
        }
    }

    private void handleClient(Socket client) {
        String name = Thread.currentThread().getName();
        System.out.println("[" + name + "] client connected: " + client.getRemoteSocketAddress());
        try (client;
             BufferedInputStream in = new BufferedInputStream(client.getInputStream());
             OutputStream out = new BufferedOutputStream(client.getOutputStream())) {
        // ^ Since Phase 8 we work with BYTES (InputStream/OutputStream), not
        //   characters (Reader/Writer). RESP lengths count bytes, so turning
        //   the stream into characters first would make those counts wrong.
        //   The Buffered* wrappers make "read one byte" cheap: they fetch a
        //   big chunk from the socket once and hand it out byte by byte.
            RespReader reader = new RespReader(in);
            while (true) {
                List<String> words;
                try {
                    words = reader.readCommand();
                } catch (ProtocolException e) {
                    send(out, Reply.error("ERR Protocol error: " + e.getMessage()));
                    break;
                    // ^ We no longer know where the next command starts, so the
                    //   only safe thing is to close the connection.
                } catch (EOFException e) {
                    break;
                    // ^ The client disconnected in the middle of a command.
                }
                if (words == null) {
                    break;
                    // ^ The client closed the connection cleanly.
                }
                if (words.isEmpty()) {
                    continue;
                    // ^ A blank inline line (someone pressed Enter in netcat).
                    //   Redis ignores these without replying, and so do we.
                }
                if (words.get(0).equalsIgnoreCase("QUIT")) {
                    send(out, Reply.OK);
                    break;
                }
                send(out, executor.execute(words));
                // ^ Many worker threads run this line at the same time against
                //   the SAME executor and store. That is safe only because the
                //   executor holds no per-request state and the store is
                //   thread-safe.
            }
        } catch (IOException e) {
            System.err.println("[" + name + "] client error: " + e.getMessage());
        } catch (RuntimeException e) {
            System.err.println("[" + name + "] internal error while serving client: " + e);
            e.printStackTrace();
        } finally {
            openClients.remove(client);
            // ^ "finally" always runs, exception or not, so the set never
            //   keeps a dead socket.
        }
        System.out.println("[" + name + "] client disconnected");
    }

    private static void send(OutputStream out, Reply reply) throws IOException {
        out.write(RespEncoder.encode(reply));
        out.flush();
        // ^ flush() after every reply, as before. Pipelining still works: the
        //   client's extra commands simply wait in our input buffer until we
        //   loop round to read them. (Flushing only when no more input is
        //   waiting would save system calls; a Phase 10 optimisation idea.)
    }

    private static void closeQuietly(java.io.Closeable c) {
        try {
            c.close();
        } catch (IOException e) {
            // Shutting down; nothing useful to do with a close failure.
        }
    }
}
