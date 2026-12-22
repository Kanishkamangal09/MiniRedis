package com.miniredis.rest.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Settings for the MiniRedis connection, read from application.properties,
 * environment variables or command-line flags. All keys start with "miniredis.":
 * <pre>
 *   miniredis.host=localhost
 *   miniredis.port=6379
 *   miniredis.pool-size=8
 *   miniredis.connect-timeout=2s
 * </pre>
 * Spring maps "pool-size" to the poolSize field, and turns "2s" into a Duration.
 * The same value can come from an environment variable MINIREDIS_PORT or a flag
 * --miniredis.port=6380, without changing code. That is "externalised
 * configuration": the same jar runs on a laptop and on a server.
 *
 * @Validated: if a value is invalid (pool-size=0), the application refuses to
 * start with a clear message, instead of failing later in a confusing way.
 */
@ConfigurationProperties(prefix = "miniredis")
@Validated
public record MiniRedisProperties(
        @DefaultValue("localhost") @NotBlank String host,
        @DefaultValue("6379") @Min(1) @Max(65535) int port,
        @DefaultValue("8") @Min(1) @Max(1024) int poolSize,
        @DefaultValue("2s") @NotNull Duration connectTimeout,
        @DefaultValue("2s") @NotNull Duration readTimeout,
        @DefaultValue("2s") @NotNull Duration borrowTimeout) {
    // ^ A record works well here: settings are read once and never change.
    //   @DefaultValue applies when the property is not set at all.
}
