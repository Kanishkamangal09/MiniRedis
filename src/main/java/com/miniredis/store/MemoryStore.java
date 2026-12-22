package com.miniredis.store;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory key-value storage engine for MiniRedis, with key expiration.
 *
 * Expiration model (same as Redis):
 * <ul>
 *   <li>A key may carry an absolute "expires at" timestamp.</li>
 *   <li>LAZY expiration: every read checks the timestamp and deletes the key
 *       if it has passed. An expired key is therefore never returned, even if
 *       nobody has cleaned it up yet.</li>
 *   <li>ACTIVE expiration: {@link #purgeExpired()} scans and removes expired
 *       keys so that memory is reclaimed even for keys nobody reads again.
 *       Scheduling it periodically is done by the server (Phase 5).</li>
 * </ul>
 *
 * Time comes from an injected {@link Clock}, so tests can move time forward
 * instantly instead of sleeping.
 *
 * Thread safety (Phase 5): backed by a {@link ConcurrentHashMap}. Single
 * operations (get/put/remove) are atomic by themselves. The compound
 * operations in this class (check-then-remove, read-then-replace) use the
 * map's atomic helpers ({@code remove(key, value)}, {@code compute}) so that
 * two threads working on the same key can never corrupt it or lose an update.
 */
public class MemoryStore {

    /** TTL reply meaning "key does not exist". Same value Redis uses. */
    public static final long TTL_NO_KEY = -2;
    /** TTL reply meaning "key exists but has no expiry". Same value Redis uses. */
    public static final long TTL_NO_EXPIRY = -1;

    /**
     * One stored value plus its expiry.
     *
     * @param value         the stored string
     * @param expiresAtMillis absolute time in epoch milliseconds, or NO_EXPIRY
     */
    private record Entry(String value, long expiresAtMillis) {
    // ^ A private record nested inside the class: a tiny data holder nobody
    //   outside needs to know about. The map now stores Entry objects instead
    //   of bare Strings, because each value needs a second piece of data (the
    //   expiry) glued to it.

        static final long NO_EXPIRY = -1;

        boolean isExpired(long nowMillis) {
            return expiresAtMillis != NO_EXPIRY && nowMillis >= expiresAtMillis;
            // ^ "expired" means: has an expiry AND the current time has reached
            //   it. Using >= (not >) means a key set to expire at exactly T is
            //   gone at T, which is what Redis does.
        }
    }

    private final Map<String, Entry> data;
    private final Clock clock;
    // ^ java.time.Clock is a small abstract class with one job: tell the
    //   current time. The real one reads the system clock. A fake one in tests
    //   returns whatever we set. The store cannot tell the difference, which
    //   is exactly the point: the store asks "what time is it?" and never
    //   calls System.currentTimeMillis() directly.

    /** Creates an empty store that uses the real system clock. */
    public MemoryStore() {
        this(Clock.systemUTC());
        // ^ "this(...)" calls ANOTHER constructor of the same class. This is
        //   constructor chaining: the no-argument constructor just picks a
        //   default clock and delegates, so the real setup is written once.
    }

    /**
     * Creates an empty store with the given time source.
     *
     * @param clock the time source, must not be null
     */
    public MemoryStore(Clock clock) {
        if (clock == null) {
            throw new IllegalArgumentException("clock must not be null");
        }
        this.data = new ConcurrentHashMap<>();
        // ^ The ONE-LINE swap promised in Phase 1. Same Map interface, but
        //   safe for many threads: internally it locks only the small part
        //   of the table being modified, so unrelated keys never wait for
        //   each other. A plain HashMap used from two threads at once can
        //   silently lose entries or even loop forever.
        this.clock = clock;
    }

    // ---------- basic commands ----------

    /**
     * Stores a value with no expiry. If the key existed, its value is replaced
     * AND any previous expiry is removed (Redis semantics for plain SET).
     */
    public void set(String key, String value) {
        validateKey(key);
        validateValue(value);
        data.put(key, new Entry(value, Entry.NO_EXPIRY));
    }

    /**
     * Stores a value that expires after {@code ttlMillis} milliseconds.
     *
     * @param ttlMillis time to live in milliseconds, must be positive
     */
    public void set(String key, String value, long ttlMillis) {
    // ^ Overload of set() with a third parameter. Internally we store an
    //   ABSOLUTE timestamp ("expires at 14:05:30.000"), not the relative TTL
    //   ("30 seconds"). Relative values would need updating every millisecond;
    //   an absolute one is computed once and compared when needed.
        validateKey(key);
        validateValue(value);
        validateTtl(ttlMillis);
        data.put(key, new Entry(value, clock.millis() + ttlMillis));
        // ^ clock.millis() = milliseconds since 1 Jan 1970 (the "epoch"),
        //   a long. Adding the TTL gives the expiry moment.
    }

    /**
     * @return the value, or null if the key is missing OR has expired
     */
    public String get(String key) {
        validateKey(key);
        Entry entry = liveEntry(key);
        return entry == null ? null : entry.value();
    }

    public boolean delete(String key) {
        validateKey(key);
        return data.remove(key) != null;
        // ^ Deleting an expired-but-not-yet-purged key still returns true here.
        //   Redis returns 0 in that case. Keeping it simple on purpose; it is
        //   noted in the README limitations.
    }

    public boolean exists(String key) {
        validateKey(key);
        return liveEntry(key) != null;
    }

    /**
     * @return number of keys, including expired ones not yet purged
     *         (same behaviour as Redis DBSIZE)
     */
    public int size() {
        return data.size();
    }

    /**
     * Atomically adds one to the integer stored at key. A missing (or expired)
     * key is treated as 0, so the result is 1. Any existing expiry is kept.
     *
     * @return the new value
     * @throws IllegalArgumentException if the current value is not an integer
     */
    public long increment(String key) {
        validateKey(key);
        long now = clock.millis();
        Entry result = data.compute(key, (k, entry) -> {
        // ^ compute() is like computeIfPresent but also runs when the key is
        //   ABSENT (entry == null). The whole read-add-write happens under the
        //   map's lock for this key, so 10 threads doing INCR 1000 times each
        //   ALWAYS end at 10000. With get()+put() they would not: two threads
        //   could both read 5, both write 6, and one increment is lost. That
        //   "lost update" is the classic race condition.
            if (entry == null || entry.isExpired(now)) {
                return new Entry("1", Entry.NO_EXPIRY);
            }
            long current;
            try {
                current = Long.parseLong(entry.value());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("value is not an integer or out of range");
            }
            return new Entry(String.valueOf(current + 1), entry.expiresAtMillis());
        });
        return Long.parseLong(result.value());
    }

    // ---------- expiration commands ----------

    /**
     * Sets or replaces the expiry of an existing key.
     *
     * @param ttlMillis time to live from now, must be positive
     * @return true if the key existed and the expiry was set, false if no such key
     */
    public boolean expire(String key, long ttlMillis) {
        validateKey(key);
        validateTtl(ttlMillis);
        long now = clock.millis();
        Entry updated = data.computeIfPresent(key, (k, entry) ->
                entry.isExpired(now) ? null : new Entry(entry.value(), now + ttlMillis));
        // ^ A RACE we must avoid: "read the entry, then put a new one" is two
        //   steps. Between them another thread could DEL the key, and our put
        //   would resurrect it. computeIfPresent does read-and-replace as ONE
        //   atomic step: the map locks that key, runs our lambda with the
        //   current entry, and stores whatever the lambda returns. Returning
        //   null REMOVES the key, which is how we also clean up an expired
        //   entry here. If the key is absent the lambda never runs and null
        //   is returned.
        return updated != null;
    }

    /**
     * Remaining time to live in milliseconds.
     *
     * @return remaining millis (never negative), {@link #TTL_NO_EXPIRY} if the
     *         key has no expiry, or {@link #TTL_NO_KEY} if it does not exist
     */
    public long ttlMillis(String key) {
        validateKey(key);
        Entry entry = liveEntry(key);
        if (entry == null) {
            return TTL_NO_KEY;
        }
        if (entry.expiresAtMillis() == Entry.NO_EXPIRY) {
            return TTL_NO_EXPIRY;
        }
        return entry.expiresAtMillis() - clock.millis();
        // ^ liveEntry already removed it if expired, so this is >= 1 here.
    }

    /**
     * Active expiration: removes every expired key.
     *
     * @return how many keys were removed
     */
    public int purgeExpired() {
        long now = clock.millis();
        int removed = 0;
        for (Map.Entry<String, Entry> e : data.entrySet()) {
        // ^ Unlike HashMap, a ConcurrentHashMap may be modified while being
        //   iterated: no ConcurrentModificationException. The iteration is
        //   "weakly consistent": it sees a snapshot-ish view and may or may
        //   not see entries added during the walk, which is fine for cleanup.
            if (e.getValue().isExpired(now) && data.remove(e.getKey(), e.getValue())) {
            // ^ remove(key, value) removes ONLY if the key still maps to that
            //   exact entry. If another thread SET a fresh value for this key
            //   a microsecond ago, the fresh value survives. A plain
            //   remove(key) would have deleted the new value by mistake.
                removed++;
            }
        }
        return removed;
    }

    // ---------- internals ----------

    /**
     * Looks up a key and applies LAZY expiration: if the entry has expired it
     * is deleted right now and null is returned, exactly as if it never existed.
     * Every read path goes through here so expiry is enforced in one place.
     */
    private Entry liveEntry(String key) {
        Entry entry = data.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.isExpired(clock.millis())) {
            data.remove(key, entry);
            // ^ Conditional remove again: only delete the expired entry we
            //   saw, never a newer one that another thread may have just set.
            return null;
        }
        return entry;
    }

    private static void validateKey(String key) {
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("key must not be null or empty");
        }
    }

    private static void validateValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("value must not be null");
        }
    }

    private static void validateTtl(long ttlMillis) {
        if (ttlMillis <= 0) {
            throw new IllegalArgumentException("ttl must be positive");
        }
    }
}
