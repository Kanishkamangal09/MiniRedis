package com.miniredis;

import com.miniredis.persistence.FsyncPolicy;
import com.miniredis.server.RedisServer;

import java.nio.file.Path;

/**
 * Startup settings, parsed from the command line.
 *
 * <pre>
 *   java -jar miniredis.jar                          port 6379, AOF in data/appendonly.aof
 *   java -jar miniredis.jar 6380                     just a port (still supported)
 *   java -jar miniredis.jar --port 6380 --fsync always
 *   java -jar miniredis.jar --aof /tmp/test.aof
 *   java -jar miniredis.jar --no-aof                 memory only, nothing saved
 *   java -jar miniredis.jar --max-clients 500        refuse the 501st connection
 * </pre>
 *
 * @param port    TCP port to listen on
 * @param aofPath append-only file location, or null when persistence is off
 * @param fsync      how often the file is forced to disk
 * @param maxClients how many clients may be connected at once
 */
public record ServerConfig(int port, Path aofPath, FsyncPolicy fsync, int maxClients) {

    public static final Path DEFAULT_AOF_PATH = Path.of("data", "appendonly.aof");
    // ^ Path.of("data", "appendonly.aof") builds "data/appendonly.aof" with
    //   the right separator for the operating system. A relative path is
    //   resolved against the folder the server is started from.

    public static final String USAGE =
            "usage: java -jar miniredis.jar [port] [--port N] [--aof PATH | --no-aof] [--fsync always|everysec|no] [--max-clients N]";

    /**
     * @throws IllegalArgumentException with a readable message for bad input
     */
    public static ServerConfig parse(String[] args) {
        int port = RedisServer.DEFAULT_PORT;
        Path aofPath = DEFAULT_AOF_PATH;
        FsyncPolicy fsync = FsyncPolicy.EVERY_SECOND;
        int maxClients = RedisServer.DEFAULT_MAX_CLIENTS;
        // ^ Start from the defaults; each flag found below overrides one.

        int i = 0;
        while (i < args.length) {
            String arg = args[i];
            switch (arg) {
                case "--port" -> {
                    port = parsePort(valueAfter(args, i));
                    i += 2;
                    // ^ Skip both the flag and its value.
                }
                case "--aof" -> {
                    aofPath = Path.of(valueAfter(args, i));
                    i += 2;
                }
                case "--no-aof" -> {
                    aofPath = null;
                    i += 1;
                }
                case "--fsync" -> {
                    fsync = FsyncPolicy.parse(valueAfter(args, i));
                    i += 2;
                }
                case "--max-clients" -> {
                    maxClients = parsePositiveInt(valueAfter(args, i), "max-clients");
                    i += 2;
                }
                default -> {
                    if (i == 0 && !arg.startsWith("--")) {
                        port = parsePort(arg);
                        // ^ Backwards compatible with "java -jar miniredis.jar 6380".
                        i += 1;
                    } else {
                        throw new IllegalArgumentException("unknown option: " + arg);
                    }
                }
            }
        }
        return new ServerConfig(port, aofPath, fsync, maxClients);
    }

    public boolean persistenceEnabled() {
        return aofPath != null;
    }

    private static String valueAfter(String[] args, int flagIndex) {
        if (flagIndex + 1 >= args.length) {
            throw new IllegalArgumentException(args[flagIndex] + " needs a value");
        }
        return args[flagIndex + 1];
    }

    private static int parsePositiveInt(String text, String what) {
        try {
            int value = Integer.parseInt(text);
            if (value >= 1) {
                return value;
            }
        } catch (NumberFormatException e) {
            // fall through to the error below
        }
        throw new IllegalArgumentException(what + " must be a positive number, got: " + text);
    }

    private static int parsePort(String text) {
        int port;
        try {
            port = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("port must be a number, got: " + text);
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be between 0 and 65535, got: " + port);
        }
        return port;
    }
}
