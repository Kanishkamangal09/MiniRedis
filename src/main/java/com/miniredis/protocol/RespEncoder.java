package com.miniredis.protocol;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Turns replies and commands into RESP2 bytes. The mirror image of
 * {@link RespReader}.
 */
public final class RespEncoder {

    private RespEncoder() {
    }

    /** Encodes a reply into a new byte array. Handy for tests. */
    public static byte[] encode(Reply reply) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            writeTo(reply, out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
            // ^ Cannot happen: writing to memory never fails. The compiler
            //   still requires us to handle the checked exception.
        }
        return out.toByteArray();
    }

    /**
     * Writes a reply straight into a stream, e.g. the socket's buffered output.
     * The server uses this instead of encode(), which builds every reply in a
     * temporary array first and then copies it: two extra allocations per
     * reply, which profiling showed to matter under load.
     */
    public static void writeTo(Reply reply, OutputStream out) throws IOException {
        write(reply, out);
    }

    /**
     * Encodes a command as an array of bulk strings: exactly what redis-cli
     * sends. Used by the append-only file and by clients.
     */
    public static byte[] encodeCommand(List<String> words) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            writeHeader(out, '*', words.size());
            for (String word : words) {
                writeBulk(out, word);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private static final byte[] CRLF = {'\r', '\n'};
    private static final byte[] NULL_BULK = "$-1\r\n".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] OK = "+OK\r\n".getBytes(StandardCharsets.US_ASCII);
    // ^ Fixed replies prepared once, so sending them creates no objects.

    private static void write(Reply reply, OutputStream out) throws IOException {
        switch (reply) {
            case Reply.SimpleString s -> {
                if (s == Reply.OK) {
                    out.write(OK);
                    // ^ The most common reply of all gets a precomputed shortcut.
                } else {
                    writeLine(out, '+', s.value());
                }
            }
            case Reply.ErrorReply e -> writeLine(out, '-', e.message());
            case Reply.IntegerReply i -> writeHeader(out, ':', i.value());
            case Reply.BulkString b -> {
                if (b.value() == null) {
                    out.write(NULL_BULK);
                } else {
                    writeBulk(out, b.value());
                }
            }
            case Reply.ArrayReply a -> {
                writeHeader(out, '*', a.elements().size());
                for (Reply element : a.elements()) {
                    write(element, out);
                }
            }
        }
    }

    /** "+text\r\n" or "-text\r\n", with CR/LF removed from the text. */
    private static void writeLine(OutputStream out, char prefix, String text) throws IOException {
        out.write(prefix);
        out.write(singleLine(text).getBytes(StandardCharsets.UTF_8));
        out.write(CRLF);
    }

    /**
     * A type byte followed by a number and CRLF, e.g. "$5\r\n" or ":42\r\n",
     * written digit by digit instead of building a String first.
     */
    private static void writeHeader(OutputStream out, char prefix, long value) throws IOException {
        out.write(prefix);
        if (value < 0) {
            out.write('-');
            value = -value;
        }
        byte[] digits = new byte[20];
        int i = digits.length;
        do {
            digits[--i] = (byte) ('0' + value % 10);
            value /= 10;
        } while (value > 0);
        // ^ Produces digits from the right: 42 % 10 = 2, then 4 % 10 = 4.
        //   The small array stays local, so the JVM usually avoids a real
        //   heap allocation for it ("escape analysis").
        out.write(digits, i, digits.length - i);
        out.write(CRLF);
    }

    private static void writeBulk(OutputStream out, String value) throws IOException {
        byte[] data = value.getBytes(StandardCharsets.UTF_8);
        writeHeader(out, '$', data.length);
        // ^ data.length, NOT value.length(): the length on the wire is in
        //   BYTES. "café".length() is 4 characters, but it is 5 bytes in UTF-8.
        //   Sending 4 would make the client read one byte too few and then
        //   misread everything after it.
        out.write(data);
        out.write(CRLF);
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

}
