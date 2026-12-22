package com.miniredis;

import com.miniredis.command.CommandExecutor;
import com.miniredis.persistence.AppendOnlyFile;
import com.miniredis.server.RedisServer;
import com.miniredis.store.ExpirationSweeper;
import com.miniredis.store.MemoryStore;

import java.io.IOException;
import java.util.List;

/**
 * Entry point. Wires the layers together and runs the server.
 *
 * Startup order with persistence enabled:
 * <ol>
 *   <li>Load the append-only file (repairing a crash-damaged last line).</li>
 *   <li>Replay it into an empty store.</li>
 *   <li>Rewrite it compactly, so it does not grow forever across restarts.</li>
 *   <li>Only then start accepting clients.</li>
 * </ol>
 *
 * Usage: see {@link ServerConfig#USAGE}.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        ServerConfig config;
        try {
            config = ServerConfig.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("error: " + e.getMessage());
            System.err.println(ServerConfig.USAGE);
            System.exit(1);
            // ^ Exit code 1 tells the shell "this failed". 0 means success.
            return;
            // ^ Never reached, but the compiler does not know System.exit
            //   ends the program, and would complain config might be unset.
        }

        MemoryStore store = new MemoryStore();
        AppendOnlyFile aof = null;
        CommandExecutor executor;
        if (config.persistenceEnabled()) {
            long started = System.currentTimeMillis();
            List<List<String>> log = AppendOnlyFile.load(config.aofPath());
            aof = AppendOnlyFile.open(config.aofPath(), config.fsync());
            executor = new CommandExecutor(store, aof);
            int replayed = executor.replay(log);
            int compacted = executor.rewriteAppendOnlyFile();
            System.out.println("Loaded " + config.aofPath() + ": replayed " + replayed + " commands, "
                    + store.size() + " keys, compacted to " + compacted + " commands in "
                    + (System.currentTimeMillis() - started) + " ms (fsync: " + config.fsync() + ")");
        } else {
            executor = new CommandExecutor(store);
            System.out.println("Persistence disabled: data will be lost when the server stops");
        }

        RedisServer server = new RedisServer(config.port(), config.maxClients(), executor);
        ExpirationSweeper sweeper = new ExpirationSweeper(store, 1_000);

        AppendOnlyFile aofToClose = aof;
        // ^ A lambda may only use variables that never change after being set
        //   ("effectively final"). "aof" is assigned twice above (null, then
        //   maybe the real file), so we copy it into a variable assigned once.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            sweeper.stop();
            if (aofToClose != null) {
                try {
                    aofToClose.close();
                    // ^ Flush and fsync the log on Ctrl+C, so even the last
                    //   write before shutdown is on disk whatever the policy.
                } catch (IOException e) {
                    System.err.println("warning: could not close append-only file: " + e.getMessage());
                }
            }
        }, "miniredis-shutdown"));
        // ^ Order matters: stop the server first so no new writes arrive,
        //   then close the file.

        sweeper.start();
        server.start();
        server.awaitShutdown();
    }
}
