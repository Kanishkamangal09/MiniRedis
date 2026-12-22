package com.miniredis;

import com.miniredis.command.CommandExecutor;
import com.miniredis.server.RedisServer;
import com.miniredis.store.ExpirationSweeper;
import com.miniredis.store.MemoryStore;

import java.io.IOException;

/**
 * Entry point. Wires the three layers together and runs the server.
 *
 * Usage: {@code java -jar miniredis-server.jar [port]}
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
    // ^ "String[] args" are the words typed after the program name on the
    //   command line. We allow an optional port.
        int port = RedisServer.DEFAULT_PORT;
        if (args.length > 0) {
            port = Integer.parseInt(args[0]);
            // ^ Converts text "6380" to the int 6380. Throws
            //   NumberFormatException on garbage, which is fine: a bad launch
            //   argument SHOULD crash immediately with a clear message.
        }

        // This is the whole architecture in three lines: store <- executor <- server.
        MemoryStore store = new MemoryStore();
        CommandExecutor executor = new CommandExecutor(store);
        RedisServer server = new RedisServer(port, executor);
        ExpirationSweeper sweeper = new ExpirationSweeper(store, 1_000);
        // ^ Active expiration every second, like Redis's background cleanup.

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            sweeper.stop();
        }, "miniredis-shutdown"));
        // ^ A shutdown hook runs when the JVM is asked to exit, e.g. Ctrl+C in
        //   the terminal. We use it to close the port cleanly instead of just
        //   dying. (Phase 7 will also flush data to disk here.)

        sweeper.start();
        server.start();
        server.awaitShutdown();
        // ^ Without this, main() would return immediately and... actually the
        //   JVM would keep running because the acceptor thread is alive, but
        //   being explicit about "wait for the server" is clearer.
    }
}
