package com.miniredis.rest.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * JSON body of PUT /api/keys/{key}:
 * <pre>
 *   { "value": "alice" }
 *   { "value": "session-token", "ttlSeconds": 60 }
 * </pre>
 * Spring turns the JSON into this record (using the Jackson library), then
 * checks the annotations because the controller parameter is marked @Valid.
 * A failed check becomes HTTP 400 before our code ever runs.
 *
 * @param value      the value to store, required
 * @param ttlSeconds optional expiry in seconds; must be positive if present
 */
public record SetValueRequest(@NotNull String value, @Positive Long ttlSeconds) {
    // ^ Long (object), not long (primitive), so that "not given" can be null.
}
