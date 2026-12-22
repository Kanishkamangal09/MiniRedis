package com.miniredis.store;

/**
 * One key as captured by {@link MemoryStore#snapshot()}: its name, its value
 * and its expiry. Used to rewrite the append-only file.
 *
 * @param key             the key
 * @param value           the stored value (live object, see snapshot() notes)
 * @param expiresAtMillis absolute expiry in epoch millis, or -1 for none
 */
public record KeySnapshot(String key, RedisValue value, long expiresAtMillis) {

    public boolean hasExpiry() {
        return expiresAtMillis != MemoryStore.TTL_NO_EXPIRY;
    }
}
