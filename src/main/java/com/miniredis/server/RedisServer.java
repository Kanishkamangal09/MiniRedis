package com.miniredis.server;

import com.miniredis.command.CommandExecutor;
import com.miniredis.protocol.ProtocolException;
import com.miniredis.protocol.Reply;
import com.miniredis.protocol.RespEncoder;
import com.miniredis.protocol.RespReader;

import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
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
 * Concurrency: one acceptor thread hands each connection to its own VIRTUAL
 * thread (Phase 10; Phase 5 used a fixed pool of 64 platform threads). Up to
 * {@code maxClients} clients may be connected at once; one more is refused with
 * an error, as Redis does. All clients share one {@link CommandExecutor} and
 * therefore one store, which is why the store must be thread-safe.
 */
public class RedisServer {

    /** The port real Redis uses. We default to it for familiarity. */
    public static final int DEFAULT_PORT = 6379;
    /** How many clients may be connected at once by default. Same as Redis. */
    public static final int DEFAULT_MAX_CLIENTS = 10_000;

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
    // ^ "ExecutorService" is the interface: "something that runs tasks for
    //   me". Since Phase 10 it starts one virtual thread per task.

    public RedisServer(int port, CommandExecutor executor) {
        this(port, DEFAULT_MAX_CLIENTS, executor);
    }

    /**
     * @param port       the port to listen on, or 0 to let the OS pick a free one
     * @param maxClients how many clients may be connected at once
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
        workers = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("miniredis-client-", 1).factory());
        // ^ PHASE 10 FIX. Phase 5 used a fixed pool of 64 PLATFORM threads.
        //   Benchmarking with 100 clients exposed the flaw: a thread stays
        //   busy for as long as its client is CONNECTED, even when the client
        //   is idle. Clients 65-100 waited in the queue forever, and anyone
        //   could lock the server by opening 64 idle connections.
        //
        //   A platform thread is an operating-system thread (about 1 MB of
        //   stack, so a few thousand at most). A VIRTUAL thread (Java 21) is
        //   managed by the JVM and costs a few hundred bytes. When it blocks
        //   on a socket read, the JVM parks it and reuses the underlying OS
        //   thread for another virtual thread. So we can keep the simple
        //   "one thread per client, blocking reads" code and still hold
        //   thousands of mostly idle connections.
        //
        //   name("miniredis-client-", 1) numbers them 1, 2, 3... for logs
        //   and thread dumps.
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
        System.out.println("MiniRedis listening on port " + port() + " (max " + maxClients + " clients)");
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
            if (openClients.size() >= maxClients) {
                refuse(client);
                continue;
                // ^ Only this thread ADDS to openClients (others only remove),
                //   so the count cannot grow between the check and the add.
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
             InputStream in = client.getInputStream();
             OutputStream out = new BufferedOutputStream(client.getOutputStream())) {
        // ^ Since Phase 8 we work with BYTES (InputStream/OutputStream), not
        //   characters (Reader/Writer). RESP lengths count bytes, so turning
        //   the stream into characters first would make those counts wrong.
        //   RespReader buffers the input itself (Phase 10); BufferedOutputStream
        //   collects reply bytes so each flush is one socket write.
            RespReader reader = new RespReader(in);
            while (true) {
                List<String> words;
                try {
                    words = reader.readCommand();
                } catch (ProtocolException e) {
                    send(out, Reply.error("ERR Protocol error: " + e.getMessage()));
                    out.flush();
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
                    flushIfIdle(reader, out);
                    continue;
                    // ^ A blank inline line (someone pressed Enter in netcat).
                    //   Redis ignores these without replying, and so do we.
                }
                if (words.get(0).equalsIgnoreCase("QUIT")) {
                    send(out, Reply.OK);
                    out.flush();
                    break;
                }
                send(out, executor.execute(words));
                // ^ Many worker threads run this line at the same time against
                //   the SAME executor and store. That is safe only because the
                //   executor holds no per-request state and the store is
                //   thread-safe.
                flushIfIdle(reader, out);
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

    /** Too many clients: tell this one why, then hang up. Same message as Redis. */
    private static void refuse(Socket client) {
        try (client) {
            client.getOutputStream().write(
                    RespEncoder.encode(Reply.error("ERR max number of clients reached")));
        } catch (IOException e) {
            // the client is being turned away anyway
        }
    }

    /** Adds a reply to the output buffer. Nothing is sent until a flush. */
    private static void send(OutputStream out, Reply reply) throws IOException {
        RespEncoder.writeTo(reply, out);
    }

    /**
     * Sends the buffered replies, unless the client has already sent more
     * commands that we have not processed yet.
     *
     * Phase 10: before, every reply was flushed on its own, so a pipeline of
     * 16 commands cost 16 socket writes (16 system calls). Now replies pile up
     * in the buffer while more commands are waiting, and go out together in
     * one write once the input runs dry.
     *
     * It can never leave a client waiting: if nothing more is buffered, we
     * flush BEFORE blocking on the next read. Redis batches its replies in the
     * same way.
     */
    private static void flushIfIdle(RespReader reader, OutputStream out) throws IOException {
        if (!reader.hasBufferedInput()) {
            out.flush();
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        try {
            c.close();
        } catch (IOException e) {
            // Shutting down; nothing useful to do with a close failure.
        }
    }
}
