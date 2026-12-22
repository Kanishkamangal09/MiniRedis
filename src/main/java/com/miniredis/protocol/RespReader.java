package com.miniredis.protocol;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads RESP2 from a stream of bytes: commands (server side) and replies
 * (client side).
 *
 * A command from redis-cli for {@code SET name alice} arrives as:
 * <pre>
 *   *3\r\n          an array of 3 elements
 *   $3\r\nSET\r\n   a bulk string of 3 bytes: SET
 *   $4\r\nname\r\n  4 bytes: name
 *   $5\r\nalice\r\n 5 bytes: alice
 * </pre>
 * The key idea: every value is preceded by its LENGTH IN BYTES. The reader
 * never searches for a separator inside a value, it just reads exactly that
 * many bytes. That is why a value can contain spaces, newlines, anything.
 *
 * Works byte by byte on the given stream, so pass a BufferedInputStream for
 * network sockets: reading one byte at a time from a raw socket would make a
 * system call per byte.
 */
public final class RespReader {

    /** Largest accepted bulk string. Real Redis allows 512 MB. */
    public static final int MAX_BULK_BYTES = 64 * 1024 * 1024;
    /** Largest accepted array. */
    public static final int MAX_ARRAY_ELEMENTS = 1024 * 1024;
    /** Longest accepted line (inline command or header). Same as Redis. */
    public static final int MAX_LINE_BYTES = 64 * 1024;
    // ^ Why limits? The client CHOOSES the length. Without a cap, a single
    //   line "$2000000000" would make us allocate 2 GB and crash the server
    //   for everyone. Never trust a size that comes from the network.

    private final InputStream in;

    public RespReader(InputStream in) {
        this.in = in;
    }

    // ---------- commands (what a server reads) ----------

    /**
     * Reads one command.
     *
     * Accepts both formats, like Redis: a RESP array (anything starting with
     * '*', what redis-cli sends) or an inline command (any other line, what a
     * person types into netcat).
     *
     * @return the command's words; an EMPTY list for a blank inline line;
     *         null if the stream ended cleanly before a new command started
     * @throws EOFException      if the stream ended in the MIDDLE of a command
     * @throws ProtocolException if the bytes are not valid RESP
     */
    public List<String> readCommand() throws IOException {
        int first = in.read();
        // ^ InputStream.read() returns the next byte as 0..255, or -1 at the
        //   end of the stream (the client closed the connection).
        if (first == -1) {
            return null;
        }
        if (first != '*') {
            String line = readLine(first);
            return InlineParser.tokenize(line);
        }
        int count = parseLength(readLine(-1), "array", MAX_ARRAY_ELEMENTS);
        if (count < 0) {
            throw new ProtocolException("a command must be an array of bulk strings, got a null array");
        }
        List<String> words = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int type = readByteOrEof();
            if (type != '$') {
                throw new ProtocolException("expected '$', got '" + (char) type + "'");
            }
            String word = readBulkBody();
            if (word == null) {
                throw new ProtocolException("a command word cannot be a null bulk string");
            }
            words.add(word);
        }
        return words;
    }

    // ---------- replies (what a client reads) ----------

    /**
     * Reads one reply. Used by test clients and, later, the Spring Boot client.
     *
     * @return the reply, or null if the stream ended cleanly
     */
    public Reply readReply() throws IOException {
        int type = in.read();
        if (type == -1) {
            return null;
        }
        return readReplyOfType(type);
    }

    private Reply readReplyOfType(int type) throws IOException {
        return switch (type) {
            case '+' -> new Reply.SimpleString(readLine(-1));
            case '-' -> new Reply.ErrorReply(readLine(-1));
            case ':' -> new Reply.IntegerReply(parseLong(readLine(-1)));
            case '$' -> new Reply.BulkString(readBulkBody());
            case '*' -> {
                int count = parseLength(readLine(-1), "array", MAX_ARRAY_ELEMENTS);
                if (count < 0) {
                    yield Reply.NIL;
                    // ^ "yield" returns a value from a { } block inside a
                    //   switch expression. A null array (*-1) is treated like nil.
                }
                List<Reply> elements = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    elements.add(readReplyOfType(readByteOrEof()));
                    // ^ RECURSION: an array element is itself a reply, which
                    //   could be another array. The method calls itself.
                }
                yield new Reply.ArrayReply(elements);
            }
            default -> throw new ProtocolException("unknown reply type '" + (char) type + "'");
        };
    }

    // ---------- building blocks ----------

    /** After the '$': reads "length\r\n", then exactly that many bytes, then "\r\n". */
    private String readBulkBody() throws IOException {
        int length = parseLength(readLine(-1), "bulk string", MAX_BULK_BYTES);
        if (length < 0) {
            return null;
            // ^ $-1 is the null bulk string.
        }
        byte[] data = in.readNBytes(length);
        // ^ readNBytes keeps reading until it has EXACTLY length bytes (a
        //   network read may deliver fewer at a time) or the stream ends.
        if (data.length < length) {
            throw new EOFException("stream ended inside a bulk string");
        }
        if (readByteOrEof() != '\r' || readByteOrEof() != '\n') {
            throw new ProtocolException("bulk string not followed by CRLF");
        }
        return new String(data, StandardCharsets.UTF_8);
        // ^ The length counted BYTES. Only now do we turn bytes into
        //   characters. "é" is 2 bytes but 1 character, so counting characters
        //   instead of bytes would break on any non-English text.
    }

    /**
     * Reads up to the next "\n" and returns the text without the line ending.
     * A "\r" right before the "\n" is removed too, so both "\r\n" (RESP) and a
     * bare "\n" (netcat on macOS/Linux) work.
     *
     * @param firstByte a byte already read that starts the line, or -1
     */
    private String readLine(int firstByte) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b = firstByte == -1 ? readByteOrEof() : firstByte;
        while (b != '\n') {
            line.write(b);
            if (line.size() > MAX_LINE_BYTES) {
                throw new ProtocolException("line too long");
            }
            b = readByteOrEof();
        }
        byte[] bytes = line.toByteArray();
        int length = bytes.length;
        if (length > 0 && bytes[length - 1] == '\r') {
            length--;
        }
        return new String(bytes, 0, length, StandardCharsets.UTF_8);
    }

    private int readByteOrEof() throws IOException {
        int b = in.read();
        if (b == -1) {
            throw new EOFException("stream ended in the middle of a command");
            // ^ EOFException is a subclass of IOException. Ending HERE (rather
            //   than between commands) means a message was cut off: a client
            //   that disconnected mid-send, or a file damaged by a crash.
        }
        return b;
    }

    private static int parseLength(String text, String what, int max) {
        long value = parseLong(text);
        if (value < -1 || value > max) {
            throw new ProtocolException("invalid " + what + " length: " + text);
        }
        return (int) value;
    }

    private static long parseLong(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            throw new ProtocolException("expected a number, got: " + text);
        }
    }
}
