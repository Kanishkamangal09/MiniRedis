package com.miniredis.rest.api;

import com.miniredis.rest.client.MiniRedisClient;
import org.springframework.stereotype.Service;

/**
 * The business logic between the HTTP layer and MiniRedis.
 *
 * Layering, top to bottom:
 * <pre>
 *   KeyController     HTTP: URLs, JSON, status codes
 *   KeyValueService   rules: what "get a key" means for this application
 *   MiniRedisClient   transport: RESP over TCP
 * </pre>
 * The controller never talks to MiniRedis directly, and the service never
 * sees HTTP. Each layer can be changed (or tested) without the others.
 */
@Service
// ^ Marks this class for component scanning: Spring creates ONE instance at
//   startup and injects it wherever a KeyValueService is needed.
public class KeyValueService {

    private final MiniRedisClient client;

    public KeyValueService(MiniRedisClient client) {
        this.client = client;
        // ^ CONSTRUCTOR INJECTION: Spring sees this constructor needs a
        //   MiniRedisClient and passes in the bean from MiniRedisConfiguration.
        //   No "new" anywhere. With only one constructor, no @Autowired
        //   annotation is needed. The field can be final, and a unit test can
        //   simply call new KeyValueService(someClient).
    }

    /**
     * @throws KeyNotFoundException if the key does not exist
     */
    public KeyValueResponse get(String key) {
        String value = client.get(key).orElseThrow(() -> new KeyNotFoundException(key));
        // ^ Optional.orElseThrow: the value if present, otherwise throw.
        long ttl = client.ttl(key);
        return new KeyValueResponse(key, value, ttl >= 0 ? ttl : null);
        // ^ Two separate commands, so not atomic: the key could expire between
        //   them. Then TTL returns -2 and we report no expiry for a value we
        //   just read, a harmless edge case for this API.
    }

    public KeyValueResponse put(String key, SetValueRequest request) {
        if (request.ttlSeconds() == null) {
            client.set(key, request.value());
        } else {
            client.set(key, request.value(), request.ttlSeconds());
        }
        return new KeyValueResponse(key, request.value(), request.ttlSeconds());
    }

    /**
     * @throws KeyNotFoundException if the key did not exist
     */
    public void delete(String key) {
        if (!client.delete(key)) {
            throw new KeyNotFoundException(key);
        }
    }

    public CounterResponse increment(String key) {
        return new CounterResponse(key, client.increment(key));
    }
}
