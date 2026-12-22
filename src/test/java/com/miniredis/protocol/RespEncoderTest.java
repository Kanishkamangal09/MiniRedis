package com.miniredis.protocol;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Producing RESP2 bytes. */
class RespEncoderTest {

    private static String encode(Reply reply) {
        return new String(RespEncoder.encode(reply), StandardCharsets.UTF_8);
    }

    @Test
    void encodesEveryReplyType() {
        assertEquals("+OK\r\n", encode(Reply.OK));
        assertEquals("-ERR bad\r\n", encode(Reply.error("ERR bad")));
        assertEquals(":-3\r\n", encode(Reply.integer(-3)));
        assertEquals("$5\r\nalice\r\n", encode(Reply.bulk("alice")));
        assertEquals("$-1\r\n", encode(Reply.NIL));
        assertEquals("$0\r\n\r\n", encode(Reply.bulk("")));
        assertEquals("*2\r\n$1\r\na\r\n$1\r\nb\r\n", encode(Reply.bulkArray(List.of("a", "b"))));
        assertEquals("*0\r\n", encode(Reply.EMPTY_ARRAY));
    }

    @Test
    void bulkLengthIsInBytes() {
        assertEquals("$5\r\ncafé\r\n", encode(Reply.bulk("café")));
        assertEquals("$3\r\n☕\r\n", encode(Reply.bulk("☕")));
        // ^ One character, three bytes.
    }

    @Test
    void crlfCannotBeInjectedIntoErrors() {
        assertEquals("-ERR unknown command 'X  +OK'\r\n", encode(Reply.error("ERR unknown command 'X\r\n+OK'")));
        // ^ Otherwise a client could make us send a fake "+OK" reply.
    }

    @Test
    void encodedCommandParsesBackToTheSameWords() throws IOException {
        List<String> words = List.of("SET", "k", "spaces and\nnewlines", "é");
        byte[] bytes = RespEncoder.encodeCommand(words);
        assertEquals(words, new RespReader(new ByteArrayInputStream(bytes)).readCommand());
        // ^ A ROUND-TRIP test: encode, then decode, and expect what we started
        //   with. It checks the encoder and reader agree with each other.
    }

    @Test
    void encodedRepliesParseBackToEqualReplies() throws IOException {
        Reply reply = new Reply.ArrayReply(List.of(Reply.bulk("a b"), Reply.NIL, Reply.integer(7)));
        assertEquals(reply, new RespReader(new ByteArrayInputStream(RespEncoder.encode(reply))).readReply());
    }
}
