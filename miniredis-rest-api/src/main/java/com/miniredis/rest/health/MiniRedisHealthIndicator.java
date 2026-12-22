package com.miniredis.rest.health;

import com.miniredis.rest.client.MiniRedisClient;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Adds a "miniRedis" section to GET /actuator/health by sending PING.
 *
 * <pre>
 *   { "status": "UP", "components": { "miniRedis": { "status": "UP",
 *       "details": { "address": "localhost:6379", "pingMillis": 1 } } } }
 * </pre>
 * If MiniRedis is down, the overall status becomes DOWN and the endpoint
 * answers 503. Load balancers and Kubernetes poll exactly this kind of URL to
 * decide whether to send traffic to an instance.
 *
 * Spring finds this class by scanning (@Component) and the health endpoint
 * picks up every HealthIndicator bean automatically. The section name comes
 * from the bean name minus "HealthIndicator".
 */
@Component
public class MiniRedisHealthIndicator implements HealthIndicator {

    private final MiniRedisClient client;

    public MiniRedisHealthIndicator(MiniRedisClient client) {
        this.client = client;
    }

    @Override
    public Health health() {
        long start = System.nanoTime();
        try {
            String reply = client.ping();
            long millis = (System.nanoTime() - start) / 1_000_000;
            // ^ nanoTime is meant for measuring durations; currentTimeMillis
            //   can jump if the system clock is adjusted.
            return Health.up()
                    .withDetail("address", client.address())
                    .withDetail("reply", reply)
                    .withDetail("pingMillis", millis)
                    .build();
        } catch (RuntimeException e) {
            return Health.down()
                    .withDetail("address", client.address())
                    .withDetail("error", e.getMessage())
                    .build();
        }
    }
}
