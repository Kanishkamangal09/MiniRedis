package com.miniredis.rest.client;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * ONE TCP connection to MiniRedis that speaks RESP2.
 *
 * This deliberately does NOT reuse any code from the MiniRedis server. The two
 * applications share only the PROTOCOL, exactly like real Redis and its
 * clients (Jedis, Lettuce) are separate projects. If the server is rewritten
 * in another language tomorrow, this class keeps working.
 *
 * Replies are turned into plain Java values:
 * <pre>
 *   +OK        String "OK"
 *   :42        Long 42
 *   $5 alice   String "alice"
 *   $-1        null
 *   *2 ...     List&lt;Object&gt; of the above
 *   -ERR ...   thrown as MiniRedisServerException
 * </pre>
 *
 * Not thread-safe: one request at a time. Many threads share connections
 * through {@link ConnectionPool}.
 */
final class RespConnection implements AutoCloseable {

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private boolean broken;

    RespConnection(String host, int port, Duration connectTimeout, Duration readTimeout) {
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), (int) connectTimeout.toMillis());
            // ^ Connecting separately from creating the socket lets us set a
            //   timeout. new Socket(host, port) could hang for a long time if
            //   the host does not answer at all.
            socket.setSoTimeout((int) readTimeout.toMillis());
            // ^ A read that waits longer than this throws, so a frozen server
            //   cannot hang our web requests forever.
            socket.setTcpNoDelay(true);
            // ^ Turns off "Nagle's algorithm", which delays small packets to
            //   batch them. Request-response protocols want each small
            //   command sent immediately. Redis clients all do this.
            in = new BufferedInputStream(socket.getInputStream());
            out = new BufferedOutputStream(socket.getOutputStream());
        } catch (IOException e) {
            throw new MiniRedisConnectionException(
                    "cannot connect to MiniRedis at " + host + ":" + port + ": " + e.getMessage(), e);
        }
    }

    /**
     * Sends one command and waits for its reply.
     *
     * @throws MiniRedisServerException     if MiniRedis replied with an error
     * @throws MiniRedisConnectionException if the connection failed; this
     *                                      connection is then marked broken
     */
    Object execute(List<String> words) {
        try {
            out.write(encodeCommand(words));
            out.flush();
            return readReply();
        } catch (IOException e) {
            broken = true;
            // ^ After an I/O error we no longer know what state the stream is
            //   in (was half a reply left unread?), so this connection must
            //   never be reused. The pool will throw it away.
            throw new MiniRedisConnectionException("lost connection to MiniRedis: " + e.getMessage(), e);
        }
    }

    boolean isBroken() {
        return broken || socket.isClosed();
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException e) {
            // closing anyway; nothing useful to do
        }
    }

    // ---------- RESP encoding (client side: always an array of bulk strings) ----------

    private static byte[] encodeCommand(List<String> words) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        ascii(buf, "*" + words.size() + "\r\n");
        for (String word : words) {
            byte[] data = word.getBytes(StandardCharsets.UTF_8);
            ascii(buf, "$" + data.length + "\r\n");
            // ^ Length in BYTES, the same rule as on the server side.
            buf.writeBytes(data);
            ascii(buf, "\r\n");
        }
        return buf.toByteArray();
    }

    private static void ascii(ByteArrayOutputStream buf, String s) {
        buf.writeBytes(s.getBytes(StandardCharsets.UTF_8));
    }

    // ---------- RESP decoding ----------

    private Object readReply() throws IOException {
        int type = readByte();
        String line = readLine();
        return switch (type) {
            case '+' -> line;
            case '-' -> throw new MiniRedisServerException(line);
            // ^ An error REPLY is not a broken connection: the stream is in a
            //   clean state, so this connection stays reusable.
            case ':' -> Long.parseLong(line);
            case '$' -> readBulk(Integer.parseInt(line));
            case '*' -> {
                int count = Integer.parseInt(line);
                if (count < 0) {
                    yield null;
                }
                List<Object> items = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    items.add(readReply());
                }
                yield items;
            }
            default -> throw new IOException("unexpected RESP reply type '" + (char) type + "'");
        };
    }

    private String readBulk(int length) throws IOException {
        if (length < 0) {
            return null;
        }
        byte[] data = in.readNBytes(length);
        if (data.length < length) {
            throw new EOFException("connection closed inside a reply");
        }
        readByte();
        readByte();
        // ^ Skip the \r\n after the data.
        return new String(data, StandardCharsets.UTF_8);
    }

    private String readLine() throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = readByte()) != '\r') {
            line.write(b);
        }
        readByte();
        // ^ The '\n' after the '\r'. The server always sends both.
        return line.toString(StandardCharsets.UTF_8);
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b == -1) {
            throw new EOFException("MiniRedis closed the connection");
        }
        return b;
    }
}
