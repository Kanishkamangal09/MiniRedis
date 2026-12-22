package com.miniredis.rest.config;

import com.miniredis.rest.client.MiniRedisClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Tells Spring how to build the MiniRedisClient.
 *
 * MiniRedisClient is a plain Java class with no Spring annotations, so Spring
 * cannot discover it by scanning. A {@code @Bean} method is how you hand Spring
 * an object you construct yourself.
 */
@Configuration
@EnableConfigurationProperties(MiniRedisProperties.class)
// ^ Creates the MiniRedisProperties bean from the "miniredis.*" settings.
public class MiniRedisConfiguration {

    /**
     * One client for the whole application, shared by every request.
     *
     * The PARAMETERS are dependency injection at work: Spring sees this method
     * needs a MiniRedisProperties and a MeterRegistry, finds those beans
     * (ours, and Actuator's metrics registry), and passes them in. We never
     * call this method ourselves.
     *
     * destroyMethod = "close": on shutdown Spring calls client.close(), which
     * closes the pooled sockets cleanly.
     */
    @Bean(destroyMethod = "close")
    public MiniRedisClient miniRedisClient(MiniRedisProperties props, MeterRegistry meterRegistry) {
        return new MiniRedisClient(props.host(), props.port(), props.poolSize(),
                props.connectTimeout(), props.readTimeout(), props.borrowTimeout(), meterRegistry);
    }
}
