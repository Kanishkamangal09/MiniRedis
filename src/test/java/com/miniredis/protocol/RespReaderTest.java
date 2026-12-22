package com.miniredis.protocol;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Parsing RESP2 bytes, with no network involved. */
class RespReaderTest {

    private static RespReader reader(String bytes) {
        return new RespReader(new ByteArrayInputStream(bytes.getBytes(StandardCharsets.UTF_8)));
    }

    // ---------- commands ----------

    @Test
    void readsRespArrayCommand() throws IOException {
        RespReader r = reader("*3\r\n$3\r\nSET\r\n$4\r\nname\r\n$5\r\nalice\r\n");
        assertEquals(List.of("SET", "name", "alice"), r.readCommand());
        assertNull(r.readCommand());
        // ^ Clean end of stream after a complete command: null, not an error.
    }

    @Test
    void bulkStringsMayContainSpacesAndCrlf() throws IOException {
        RespReader r = reader("*2\r\n$4\r\nECHO\r\n$7\r\na b\r\ncd\r\n");
        // ^ "a b\r\ncd" is 7 bytes. The reader trusts the length and never
        //   looks for a separator inside it.
        assertEquals(List.of("ECHO", "a b\r\ncd"), r.readCommand());
    }

    @Test
    void lengthsCountBytesNotCharacters() throws IOException {
        RespReader r = reader("*2\r\n$4\r\nECHO\r\n$5\r\ncafé\r\n");
        // ^ "café" is 4 characters but 5 bytes in UTF-8.
        assertEquals(List.of("ECHO", "café"), r.readCommand());
    }

    @Test
    void readsSeveralPipelinedCommands() throws IOException {
        RespReader r = reader("*1\r\n$4\r\nPING\r\n*1\r\n$4\r\nPING\r\n");
        assertEquals(List.of("PING"), r.readCommand());
        assertEquals(List.of("PING"), r.readCommand());
        assertNull(r.readCommand());
    }

    @Test
    void readsInlineCommandsWithEitherLineEnding() throws IOException {
        RespReader r = reader("SET k v\r\nGET k\n");
        assertEquals(List.of("SET", "k", "v"), r.readCommand());
        assertEquals(List.of("GET", "k"), r.readCommand());
    }

    @Test
    void blankInlineLineIsAnEmptyCommand() throws IOException {
        assertEquals(List.of(), reader("\r\n").readCommand());
    }

    @Test
    void streamEndingMidCommandIsEof() {
        assertThrows(EOFException.class, () -> reader("*2\r\n$3\r\nGET\r\n").readCommand());
        assertThrows(EOFException.class, () -> reader("*1\r\n$5\r\nhel").readCommand());
        assertThrows(EOFException.class, () -> reader("PING").readCommand());
        // ^ An inline line with no newline yet is also incomplete.
    }

    @Test
    void malformedInputIsAProtocolError() {
        assertThrows(ProtocolException.class, () -> reader("*1\r\n:5\r\n").readCommand());
        assertThrows(ProtocolException.class, () -> reader("*x\r\n").readCommand());
        assertThrows(ProtocolException.class, () -> reader("*1\r\n$-5\r\n").readCommand());
        assertThrows(ProtocolException.class, () -> reader("*-1\r\n").readCommand());
        assertThrows(ProtocolException.class, () -> reader("*1\r\n$-1\r\n").readCommand());
        assertThrows(ProtocolException.class, () -> reader("*1\r\n$2\r\nabXY").readCommand());
        // ^ The 2 data bytes must be followed by CRLF, not "XY".
    }

    @Test
    void absurdLengthsAreRejected() {
        assertThrows(ProtocolException.class, () -> reader("*1\r\n$999999999999\r\n").readCommand());
        assertThrows(ProtocolException.class, () -> reader("*99999999\r\n").readCommand());
        assertThrows(ProtocolException.class,
                () -> reader("x".repeat(RespReader.MAX_LINE_BYTES + 1)).readCommand());
    }

    // ---------- replies ----------

    @Test
    void readsEveryReplyType() throws IOException {
        RespReader r = reader("+OK\r\n-ERR nope\r\n:42\r\n$5\r\nhello\r\n$-1\r\n*2\r\n$1\r\na\r\n:1\r\n*0\r\n");
        assertEquals(new Reply.SimpleString("OK"), r.readReply());
        assertEquals(new Reply.ErrorReply("ERR nope"), r.readReply());
        assertEquals(new Reply.IntegerReply(42), r.readReply());
        assertEquals(new Reply.BulkString("hello"), r.readReply());
        assertEquals(Reply.NIL, r.readReply());
        assertEquals(new Reply.ArrayReply(List.of(new Reply.BulkString("a"), new Reply.IntegerReply(1))),
                r.readReply());
        assertEquals(Reply.EMPTY_ARRAY, r.readReply());
        assertNull(r.readReply());
    }
}
