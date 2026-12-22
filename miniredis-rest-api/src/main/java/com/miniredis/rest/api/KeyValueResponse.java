package com.miniredis.rest.api;

/**
 * JSON returned for a key:
 * <pre>
 *   { "key": "user:1", "value": "alice", "ttlSeconds": null }
 * </pre>
 *
 * @param ttlSeconds seconds until the key expires, or null if it never does
 */
public record KeyValueResponse(String key, String value, Long ttlSeconds) {
}
