package com.miniredis.rest.client;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The application's way to talk to MiniRedis: typed methods like
 * {@code get(key)} instead of raw RESP.
 *
 * Plain Java, no Spring annotations: it can be used and tested without Spring.
 * Spring creates exactly one instance (a "bean") in MiniRedisConfiguration and
 * hands it to whoever needs it.
 *
 * Thread-safe: every call borrows its own connection from the pool.
 *
 * Retries: a command is retried ONCE on a fresh connection if the connection
 * failed, but only if repeating it is harmless (IDEMPOTENT). GET, SET, DEL,
 * EXISTS, TTL and PING give the same end result if run twice. INCR does not:
 * if the first attempt actually reached the server and only the reply was
 * lost, a retry would count twice. So INCR is never retried, and the caller
 * gets an error instead of a wrong number.
 */
public class MiniRedisClient implements AutoCloseable {

    private final ConnectionPool pool;
    private final MeterRegistry metrics;
    private final String address;

    public MiniRedisClient(String host, int port, int poolSize, Duration connectTimeout,
                           Duration readTimeout, Duration borrowTimeout, MeterRegistry metrics) {
        this.pool = new ConnectionPool(
                () -> new RespConnection(host, port, connectTimeout, readTimeout),
                poolSize, borrowTimeout);
        // ^ The lambda is a FACTORY: the pool calls it whenever it needs a
        //   new connection. The pool itself does not know how to connect.
        this.metrics = metrics;
        this.address = host + ":" + port;
    }

    // ---------- typed commands ----------

    /** PING. @return "PONG" */
    public String ping() {
        return (String) execute(true, "PING");
    }

    /** GET. @return the value, or empty if the key does not exist */
    public Optional<String> get(String key) {
        return Optional.ofNullable((String) execute(true, "GET", key));
        // ^ Optional makes "may be missing" part of the method's type, so a
        //   caller cannot forget to handle it. ofNullable turns null into
        //   Optional.empty().
    }

    /** SET without expiry. */
    public void set(String key, String value) {
        execute(true, "SET", key, value);
    }

    /** SET with expiry in seconds. */
    public void set(String key, String value, long ttlSeconds) {
        execute(true, "SET", key, value, "EX", String.valueOf(ttlSeconds));
    }

    /** DEL. @return true if the key existed */
    public boolean delete(String key) {
        return (Long) execute(true, "DEL", key) == 1L;
    }

    /** EXISTS. */
    public boolean exists(String key) {
        return (Long) execute(true, "EXISTS", key) == 1L;
    }

    /** TTL. @return seconds left, -1 if no expiry, -2 if no such key */
    public long ttl(String key) {
        return (Long) execute(true, "TTL", key);
    }

    /** INCR. Never retried: see the class notes. @return the new value */
    public long increment(String key) {
        return (Long) execute(false, "INCR", key);
    }

    /**
     * Any command, untyped. Not retried, since we cannot know if it is safe.
     *
     * @return String, Long, null or List, depending on the reply type
     */
    public Object execute(String... words) {
        return execute(false, words);
    }

    public String address() {
        return address;
    }

    @Override
    public void close() {
        pool.close();
    }

    // ---------- internals ----------

    private Object execute(boolean idempotent, String... words) {
        String command = words[0].toUpperCase(Locale.ROOT);
        Timer.Sample sample = Timer.start(metrics);
        // ^ Micrometer: start a stopwatch. Stopped below with a tag that says
        //   how the call ended, so /actuator/metrics can show e.g. how long
        //   GETs take and how many failed.
        String outcome = "success";
        try {
            return executeOnce(words);
        } catch (MiniRedisConnectionException first) {
            if (!idempotent) {
                outcome = "connection_error";
                throw first;
            }
            pool.clearIdle();
            // ^ One idle connection was dead (typically: MiniRedis restarted),
            //   so the others probably are too. Drop them all and retry once
            //   on a brand-new connection.
            try {
                return executeOnce(words);
            } catch (MiniRedisConnectionException second) {
                outcome = "connection_error";
                throw second;
            }
        } catch (MiniRedisServerException e) {
            outcome = "server_error";
            throw e;
        } finally {
            sample.stop(Timer.builder("miniredis.client.commands")
                    .description("Commands sent from the REST API to MiniRedis")
                    .tag("command", command)
                    .tag("outcome", outcome)
                    .register(metrics));
        }
    }

    private Object executeOnce(String... words) {
        RespConnection connection = pool.borrow();
        try {
            return connection.execute(List.of(words));
        } finally {
            pool.giveBack(connection);
            // ^ finally: the connection goes back even if execute threw.
            //   Forgetting this would leak a pool slot on every error until
            //   the pool ran dry and every request timed out.
        }
    }
}
