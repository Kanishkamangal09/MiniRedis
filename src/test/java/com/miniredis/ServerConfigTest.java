package com.miniredis;

import com.miniredis.persistence.FsyncPolicy;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ServerConfigTest {

    @Test
    void defaults() {
        ServerConfig c = ServerConfig.parse(new String[0]);
        assertEquals(6379, c.port());
        assertEquals(Path.of("data", "appendonly.aof"), c.aofPath());
        assertEquals(FsyncPolicy.EVERY_SECOND, c.fsync());
        assertEquals(10_000, c.maxClients());
    }

    @Test
    void maxClientsFlag() {
        assertEquals(500, ServerConfig.parse(new String[] {"--max-clients", "500"}).maxClients());
        assertThrows(IllegalArgumentException.class, () -> ServerConfig.parse(new String[] {"--max-clients", "0"}));
    }

    @Test
    void barePortIsStillAccepted() {
        assertEquals(6380, ServerConfig.parse(new String[] {"6380"}).port());
    }

    @Test
    void allFlags() {
        ServerConfig c = ServerConfig.parse(
                new String[] {"--port", "7000", "--aof", "/tmp/x.aof", "--fsync", "always"});
        assertEquals(7000, c.port());
        assertEquals(Path.of("/tmp/x.aof"), c.aofPath());
        assertEquals(FsyncPolicy.ALWAYS, c.fsync());
    }

    @Test
    void noAofDisablesPersistence() {
        ServerConfig c = ServerConfig.parse(new String[] {"--no-aof"});
        assertNull(c.aofPath());
        assertFalse(c.persistenceEnabled());
    }

    @Test
    void badInputIsRejectedWithClearErrors() {
        assertThrows(IllegalArgumentException.class, () -> ServerConfig.parse(new String[] {"--port"}));
        assertThrows(IllegalArgumentException.class, () -> ServerConfig.parse(new String[] {"--port", "abc"}));
        assertThrows(IllegalArgumentException.class, () -> ServerConfig.parse(new String[] {"--port", "99999"}));
        assertThrows(IllegalArgumentException.class, () -> ServerConfig.parse(new String[] {"--fsync", "maybe"}));
        assertThrows(IllegalArgumentException.class, () -> ServerConfig.parse(new String[] {"--colour", "red"}));
    }
}
