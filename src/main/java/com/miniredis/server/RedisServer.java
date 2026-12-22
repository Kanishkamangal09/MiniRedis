package com.miniredis.server;

import com.miniredis.command.CommandExecutor;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;

public class RedisServer {

    /** The port real Redis uses. We default to it for familiarity. */
    public static final int DEFAULT_PORT = 6379;
    // ^ "static final" = a constant shared by the whole class, named in
    //   UPPER_SNAKE_CASE by convention. Public so Main can refer to it.

    private final int requestedPort;
    private final CommandExecutor executor;
    private ServerSocket serverSocket;
    // ^ Not final: it is null until start() creates it. A ServerSocket is the
    //   object that LISTENS on a port. It does not talk to clients itself; it
    //   hands out one Socket per client connection.
    private Thread acceptThread;

    /**
     * @param port     the port to listen on, or 0 to let the OS pick a free one
     *                 (useful in tests)
     * @param executor the command executor every client will share
     */
    public RedisServer(int port, CommandExecutor executor) {
        if (port < 0 || port > 65535) {
        // ^ TCP ports are 16-bit numbers: 0..65535. Below 1024 usually needs
        //   admin rights, but we leave that check to the OS.
            throw new IllegalArgumentException("port must be between 0 and 65535");
        }
        if (executor == null) {
            throw new IllegalArgumentException("executor must not be null");
        }
        this.requestedPort = port;
        this.executor = executor;
    }

    /**
     * Binds to the port and starts accepting clients in a background thread.
     * Returns as soon as the port is bound, so callers (and tests) can
     * immediately connect.
     *
     * @throws IOException if the port is already in use or cannot be opened
     */
    public void start() throws IOException {
    // ^ "throws IOException" is a promise in the method signature: this method
    //   may fail with an IOException and does NOT handle it itself. The caller
    //   must either catch it or declare it too. IOException is a CHECKED
    //   exception: the compiler forces you to deal with it, unlike our
    //   CommandException (a RuntimeException).
        serverSocket = new ServerSocket(requestedPort);
        // ^ This one line asks the operating system: "reserve this port for me
        //   and queue up anyone who connects." If another program already owns
        //   the port, it throws IOException ("Address already in use").
        //   With port 0 the OS picks any free port; port() tells us which.

        acceptThread = new Thread(this::acceptLoop, "miniredis-acceptor");
        // ^ A Thread runs code in parallel with the rest of the program.
        //   "this::acceptLoop" is a METHOD REFERENCE: it hands the acceptLoop
        //   method to the thread as "the code to run" without calling it yet.
        //   The second argument is just a name you will see in stack traces
        //   and debuggers.
        //   We need a separate thread because acceptLoop() never returns on
        //   its own (it loops forever). If we ran it on the calling thread,
        //   start() would never return and tests could never continue.
        //   Threads are covered properly in Phase 5; for now this is the only
        //   one we create.
        acceptThread.start();
        // ^ Begin running acceptLoop on the new thread. Note: .start(), not
        //   .run(). Calling .run() would execute it on THIS thread like a
        //   normal method call, which is a classic beginner bug.
    }

    /**
     * @return the port actually bound, which differs from the requested port
     *         only when 0 was requested
     * @throws IllegalStateException if the server has not been started
     */
    public int port() {
        if (serverSocket == null) {
            throw new IllegalStateException("server not started");
            // ^ IllegalStateException = "you called me at the wrong time",
            //   as opposed to IllegalArgumentException = "wrong input".
        }
        return serverSocket.getLocalPort();
    }

    /**
     * Stops accepting clients and releases the port. Safe to call more than once.
     */
    public void stop() {
        if (serverSocket == null) {
            return;
        }
        try {
            serverSocket.close();
            // ^ Closing the ServerSocket makes the accept() call in acceptLoop
            //   throw a SocketException, which is how we wake that thread up
            //   and let it exit. There is no "stop the thread" button in Java;
            //   you must make the code it runs come to an end.
        } catch (IOException e) {
            // Nothing useful can be done if closing fails; we are shutting down.
            System.err.println("warning: failed to close server socket: " + e.getMessage());
        }
    }

    /**
     * Blocks the calling thread until the server has stopped.
     * Main uses this to keep the program alive.
     */
    public void awaitShutdown() throws InterruptedException {
        if (acceptThread != null) {
            acceptThread.join();
            // ^ join() = "wait here until that thread finishes".
        }
    }

    // ---------- internals ----------

    /**
     * Runs on the acceptor thread: waits for clients forever, one at a time.
     */
    private void acceptLoop() {
        System.out.println("MiniRedis listening on port " + port());
        while (true) {
        // ^ Intentional infinite loop. The only exit is the "return" below when
        //   the socket is closed by stop().
            Socket client;
            try {
                client = serverSocket.accept();
                // ^ accept() BLOCKS: the thread sleeps here until a client
                //   connects, then returns a Socket representing that single
                //   connection. Each client gets its own Socket; the
                //   ServerSocket keeps listening for more.
            } catch (SocketException e) {
                // Thrown when stop() closes the server socket. Normal shutdown.
                System.out.println("MiniRedis stopped");
                return;
            } catch (IOException e) {
                System.err.println("accept failed: " + e.getMessage());
                continue;
                // ^ "continue" jumps back to the top of the while loop: a single
                //   failed accept should not take the whole server down.
            }
            handleClient(client);
            // ^ Phase 3: serve this client to completion before accepting the
            //   next one. This is the line Phase 5 will change.
        }
    }

    /**
     * Serves one client until it sends QUIT or disconnects.
     */
    private void handleClient(Socket client) {
        System.out.println("client connected: " + client.getRemoteSocketAddress());
        try (client;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(
                     new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8))) {
        // ^ TRY-WITH-RESOURCES: everything declared inside the parentheses is
        //   closed automatically when the block ends, whether normally or by
        //   exception, in reverse order. No chance of leaking a socket.
        //
        //   The layering, bottom-up:
        //     client.getInputStream()  -> raw bytes arriving from the client
        //     InputStreamReader        -> turns bytes into characters using
        //                                 UTF-8 (always say which encoding!)
        //     BufferedReader           -> reads characters in chunks and gives
        //                                 us readLine(), which is what we want
        //   The output side mirrors it: characters -> bytes -> the network.
        //   Streams are how ALL I/O works in Java: files, sockets, console.

            String line;
            while ((line = in.readLine()) != null) {
            // ^ readLine() blocks until a full line arrives, returns it WITHOUT
            //   the trailing newline, or returns null when the client has
            //   closed the connection. The "(line = ...) != null" idiom assigns
            //   and tests in one step; you will see it everywhere in Java I/O.
                if (line.trim().equalsIgnoreCase("QUIT")) {
                // ^ QUIT is handled here, not in the executor, because it is
                //   about the CONNECTION, not about data. equalsIgnoreCase
                //   compares text ignoring case without creating a new string.
                    writeLine(out, "BYE");
                    break;
                    // ^ "break" exits the while loop; try-with-resources then
                    //   closes the socket.
                }
                String reply = executor.execute(line);
                writeLine(out, reply);
            }
        } catch (IOException e) {
            // The client vanished mid-conversation (closed terminal, network
            // drop). That is their problem, not ours: log it and move on.
            System.err.println("client error: " + e.getMessage());
        } catch (RuntimeException e) {
            // A bug in command handling must not kill the acceptor thread,
            // or the whole server would silently stop accepting clients.
            // Log it loudly; the connection is closed by try-with-resources.
            System.err.println("internal error while serving client: " + e);
            e.printStackTrace();
        }
        System.out.println("client disconnected");
    }

    private static void writeLine(BufferedWriter out, String text) throws IOException {
        out.write(text);
        out.write('\n');
        out.flush();
        // ^ flush() is essential. BufferedWriter collects text in memory and
        //   only sends it when the buffer is full or you flush. Without this
        //   line the client would wait forever for a reply that is sitting in
        //   our buffer. Forgetting flush() is the #1 "my server hangs" bug.
    }
}
