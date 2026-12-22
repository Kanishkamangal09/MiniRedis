package com.miniredis.protocol;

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
 * Buffering (Phase 10): the reader keeps its own 16 KB buffer and pulls bytes
 * from the stream in big chunks. Profiling showed the Phase 8 version spent
 * much of its time in BufferedInputStream.read(), which takes a lock on EVERY
 * byte, and in creating a new ByteArrayOutputStream for every line. Now a byte
 * read is an array access, and number lines like "$5" are parsed straight
 * from the buffer without creating any objects.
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
    private final byte[] buf = new byte[16 * 1024];
    private int pos;
    // ^ Next unread byte in buf.
    private int limit;
    // ^ One past the last valid byte in buf. pos == limit means "empty".
    private long consumedBefore;
    // ^ Bytes that were in buf before its latest refill: lets position() say
    //   how far into the stream we are.
    private byte[] line = new byte[256];
    private int lineLength;
    // ^ A reusable scratch area for the current line, grown when needed.
    //   Reusing it instead of allocating per line is what removes most of
    //   the garbage the profiler found.

    public RespReader(InputStream in) {
        this.in = in;
    }

    /**
     * @return true if bytes are already buffered, i.e. the client has sent
     *         more than we have processed. The server uses this to delay
     *         flushing replies while a pipeline is still being worked through.
     */
    public boolean hasBufferedInput() {
        return pos < limit;
    }

    /** @return how many bytes of the stream have been consumed so far */
    public long position() {
        return consumedBefore + pos;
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
        int first = read();
        // ^ read() returns the next byte as 0..255, or -1 at the end of the
        //   stream (the client closed the connection).
        if (first == -1) {
            return null;
        }
        if (first != '*') {
            return InlineParser.tokenize(readLine(first));
        }
        int count = readLength("array", MAX_ARRAY_ELEMENTS);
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
        int type = read();
        if (type == -1) {
            return null;
        }
        return readReplyOfType(type);
    }

    private Reply readReplyOfType(int type) throws IOException {
        return switch (type) {
            case '+' -> new Reply.SimpleString(readLine(-1));
            case '-' -> new Reply.ErrorReply(readLine(-1));
            case ':' -> new Reply.IntegerReply(readNumberLine());
            case '$' -> new Reply.BulkString(readBulkBody());
            case '*' -> {
                int count = readLength("array", MAX_ARRAY_ELEMENTS);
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
        int length = readLength("bulk string", MAX_BULK_BYTES);
        if (length < 0) {
            return null;
            // ^ $-1 is the null bulk string.
        }
        String value;
        if (limit - pos >= length) {
            value = new String(buf, pos, length, StandardCharsets.UTF_8);
            pos += length;
            // ^ Fast path: the whole value is already in the buffer, so the
            //   String is built straight from it. No intermediate copy.
        } else {
            value = new String(readSlow(length), StandardCharsets.UTF_8);
        }
        if (readByteOrEof() != '\r' || readByteOrEof() != '\n') {
            throw new ProtocolException("bulk string not followed by CRLF");
        }
        return value;
        // ^ The length counted BYTES. Only when building the String do bytes
        //   become characters. "é" is 2 bytes but 1 character, so counting
        //   characters instead of bytes would break on non-English text.
    }

    /** A value larger than what is buffered: copy what we have, then keep reading. */
    private byte[] readSlow(int length) throws IOException {
        byte[] data = new byte[length];
        int copied = 0;
        while (copied < length) {
            if (pos == limit && !fill()) {
                throw new EOFException("stream ended inside a bulk string");
            }
            int chunk = Math.min(length - copied, limit - pos);
            System.arraycopy(buf, pos, data, copied, chunk);
            pos += chunk;
            copied += chunk;
        }
        return data;
    }

    /** Reads a line holding a length, e.g. "5" after '$', and checks its range. */
    private int readLength(String what, int max) throws IOException {
        long value = readNumberLine();
        if (value < -1 || value > max) {
            throw new ProtocolException("invalid " + what + " length: " + value);
        }
        return (int) value;
    }

    /**
     * Reads a line and parses it as a whole number, digit by digit, without
     * creating a String. "-12" is: minus sign, then 1, then 12 = 1 * 10 + 2.
     */
    private long readNumberLine() throws IOException {
        fillLine(-1);
        if (lineLength == 0) {
            throw new ProtocolException("expected a number, got an empty line");
        }
        int i = 0;
        boolean negative = line[0] == '-';
        if (negative) {
            i = 1;
        }
        if (i == lineLength || lineLength - i > 18) {
            throw new ProtocolException("expected a number, got: " + lineText());
            // ^ More than 18 digits could overflow a long; no RESP length or
            //   integer we accept needs that many.
        }
        long value = 0;
        for (; i < lineLength; i++) {
            int digit = line[i] - '0';
            // ^ Characters '0'..'9' have consecutive codes, so subtracting '0'
            //   turns the character into its digit value.
            if (digit < 0 || digit > 9) {
                throw new ProtocolException("expected a number, got: " + lineText());
            }
            value = value * 10 + digit;
        }
        return negative ? -value : value;
    }

    /**
     * Reads up to the next "\n" and returns the text without the line ending.
     * A "\r" right before the "\n" is removed too, so both "\r\n" (RESP) and a
     * bare "\n" (netcat on macOS/Linux) work.
     *
     * @param firstByte a byte already read that starts the line, or -1
     */
    private String readLine(int firstByte) throws IOException {
        fillLine(firstByte);
        return lineText();
    }

    /** Reads one line into the reusable line buffer, without the line ending. */
    private void fillLine(int firstByte) throws IOException {
        lineLength = 0;
        int b = firstByte == -1 ? readByteOrEof() : firstByte;
        while (b != '\n') {
            if (lineLength == line.length) {
                if (line.length >= MAX_LINE_BYTES) {
                    throw new ProtocolException("line too long");
                }
                line = java.util.Arrays.copyOf(line, Math.min(line.length * 2, MAX_LINE_BYTES));
                // ^ Grow the scratch buffer by doubling (rare: only for long
                //   inline commands). It then stays big for later lines.
            }
            line[lineLength++] = (byte) b;
            b = readByteOrEof();
        }
        if (lineLength > 0 && line[lineLength - 1] == '\r') {
            lineLength--;
        }
    }

    private String lineText() {
        return new String(line, 0, lineLength, StandardCharsets.UTF_8);
    }

    /** Next byte, or -1 at end of stream. Refills the buffer when it runs empty. */
    private int read() throws IOException {
        if (pos == limit && !fill()) {
            return -1;
        }
        return buf[pos++] & 0xFF;
        // ^ Java bytes are signed (-128..127). "& 0xFF" turns e.g. -61 back
        //   into 195, the unsigned value 0..255 a stream byte really has.
    }

    private int readByteOrEof() throws IOException {
        int b = read();
        if (b == -1) {
            throw new EOFException("stream ended in the middle of a command");
            // ^ EOFException is a subclass of IOException. Ending HERE (rather
            //   than between commands) means a message was cut off: a client
            //   that disconnected mid-send, or a file damaged by a crash.
        }
        return b;
    }

    /** Pulls the next chunk from the stream. @return false at end of stream */
    private boolean fill() throws IOException {
        int n = in.read(buf, 0, buf.length);
        // ^ ONE call that may return thousands of bytes at once (whatever has
        //   arrived), instead of one call per byte.
        if (n <= 0) {
            return false;
        }
        consumedBefore += limit;
        pos = 0;
        limit = n;
        return true;
    }
}
