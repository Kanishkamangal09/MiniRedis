package com.miniredis.rest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point of the REST API.
 *
 * {@code @SpringBootApplication} switches on three things:
 * <ul>
 *   <li>Component scanning: every class in this package and below marked
 *       {@code @Component}, {@code @Service}, {@code @RestController} or
 *       {@code @Configuration} is found and created by Spring.</li>
 *   <li>Auto-configuration: Spring Boot sees the libraries on the classpath
 *       (Spring MVC, Actuator, ...) and sets them up with sensible defaults,
 *       for example an embedded Tomcat web server on port 8080.</li>
 *   <li>This class can itself contain configuration.</li>
 * </ul>
 */
@SpringBootApplication
public class MiniRedisRestApplication {

    public static void main(String[] args) {
        SpringApplication.run(MiniRedisRestApplication.class, args);
        // ^ Builds the "application context" (the container holding every
        //   bean), starts Tomcat, and returns. Tomcat's threads keep the
        //   program running.
    }
}
