package com.miniredis.protocol;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Turns replies and commands into RESP2 bytes. The mirror image of
 * {@link RespReader}.
 */
public final class RespEncoder {

    private RespEncoder() {
    }

    /** Encodes a reply for sending to a client. */
    public static byte[] encode(Reply reply) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // ^ An in-memory byte buffer that grows as we write. We build the
        //   whole reply first, then send it with one write().
        write(reply, out);
        return out.toByteArray();
    }

    /**
     * Encodes a command as an array of bulk strings: exactly what redis-cli
     * sends. Used by the append-only file and by clients.
     */
    public static byte[] encodeCommand(List<String> words) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAscii(out, "*" + words.size() + "\r\n");
        for (String word : words) {
            writeBulk(out, word);
        }
        return out.toByteArray();
    }

    private static void write(Reply reply, ByteArrayOutputStream out) {
        switch (reply) {
            case Reply.SimpleString s -> writeAscii(out, "+" + singleLine(s.value()) + "\r\n");
            case Reply.ErrorReply e -> writeAscii(out, "-" + singleLine(e.message()) + "\r\n");
            case Reply.IntegerReply i -> writeAscii(out, ":" + i.value() + "\r\n");
            case Reply.BulkString b -> {
                if (b.value() == null) {
                    writeAscii(out, "$-1\r\n");
                } else {
                    writeBulk(out, b.value());
                }
            }
            case Reply.ArrayReply a -> {
                writeAscii(out, "*" + a.elements().size() + "\r\n");
                for (Reply element : a.elements()) {
                    write(element, out);
                }
            }
        }
    }

    private static void writeBulk(ByteArrayOutputStream out, String value) {
        byte[] data = value.getBytes(StandardCharsets.UTF_8);
        writeAscii(out, "$" + data.length + "\r\n");
        // ^ data.length, NOT value.length(): the length on the wire is in
        //   BYTES. "café".length() is 4 characters, but it is 5 bytes in UTF-8.
        //   Sending 4 would make the client read one byte too few and then
        //   misread everything after it.
        out.writeBytes(data);
        writeAscii(out, "\r\n");
    }

    /**
     * Simple strings and errors end at the first CR/LF, so they must not
     * contain one. Error messages can include text the client sent (an unknown
     * command name, for example). Without this, a client could send a command
     * name containing "\r\n" and inject fake extra replies into the stream.
     */
    private static String singleLine(String text) {
        return text.replace('\r', ' ').replace('\n', ' ');
    }

    private static void writeAscii(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
