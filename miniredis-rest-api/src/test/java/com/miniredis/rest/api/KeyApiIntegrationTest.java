package com.miniredis.rest.api;

import com.miniredis.command.CommandExecutor;
import com.miniredis.rest.client.MiniRedisClient;
import com.miniredis.server.RedisServer;
import com.miniredis.store.MemoryStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The whole application, end to end: Spring context, controller, service,
 * client, pool, RESP over TCP, and a REAL MiniRedis server.
 *
 * {@code @SpringBootTest} starts the full application context, like main()
 * would. {@code @AutoConfigureMockMvc} gives us MockMvc: it sends HTTP
 * requests straight into Spring MVC without opening a network port, and lets
 * us check status, headers and JSON.
 */
@SpringBootTest
@AutoConfigureMockMvc
class KeyApiIntegrationTest {

    static RedisServer miniRedis;

    /**
     * Runs BEFORE the Spring context is built: starts MiniRedis on a free port
     * and tells Spring to use that port instead of the 6379 written in
     * application.properties.
     */
    @DynamicPropertySource
    static void miniRedisProperties(DynamicPropertyRegistry registry) throws IOException {
        miniRedis = new RedisServer(0, new CommandExecutor(new MemoryStore()));
        miniRedis.start();
        registry.add("miniredis.port", miniRedis::port);
    }

    @AfterAll
    static void stopMiniRedis() {
        miniRedis.stop();
    }

    @Autowired
    MockMvc mvc;
    // ^ Field injection: fine in tests, where there is no constructor to use.

    @Autowired
    MiniRedisClient client;

    // ---------- happy paths ----------

    @Test
    void putThenGet() throws Exception {
        mvc.perform(put("/api/keys/user:1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\": \"alice\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("user:1"))
                .andExpect(jsonPath("$.value").value("alice"));
        // ^ jsonPath("$.value") reads the "value" field of the JSON response.

        mvc.perform(get("/api/keys/user:1"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.value").value("alice"))
                .andExpect(jsonPath("$.ttlSeconds").isEmpty());
    }

    @Test
    void putWithTtlReportsRemainingSeconds() throws Exception {
        mvc.perform(put("/api/keys/session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\": \"token\", \"ttlSeconds\": 120}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/keys/session"))
                .andExpect(jsonPath("$.ttlSeconds").value(120));
    }

    @Test
    void valuesWithSpacesAndUnicodeSurviveTheWholeTrip() throws Exception {
        mvc.perform(put("/api/keys/greeting")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\": \"hello world, café ☕\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/keys/greeting"))
                .andExpect(jsonPath("$.value").value("hello world, café ☕"));
    }

    @Test
    void dataWrittenThroughRestIsVisibleToOtherClients() throws Exception {
        mvc.perform(put("/api/keys/shared")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\": \"from REST\"}"))
                .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Optional.of("from REST"), client.get("shared"));
        // ^ The REST API is only a gateway: the data lives in MiniRedis, where
        //   redis-cli or any other client sees it too.
    }

    @Test
    void deleteThenGetIs404() throws Exception {
        client.set("temp", "x");
        mvc.perform(delete("/api/keys/temp")).andExpect(status().isNoContent());
        mvc.perform(delete("/api/keys/temp")).andExpect(status().isNotFound());
        mvc.perform(get("/api/keys/temp")).andExpect(status().isNotFound());
    }

    @Test
    void incrementCounter() throws Exception {
        mvc.perform(post("/api/keys/page:home/increment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.value").value(1));
        mvc.perform(post("/api/keys/page:home/increment"))
                .andExpect(jsonPath("$.value").value(2));
    }

    // ---------- errors ----------

    @Test
    void missingKeyIsProblemDetail404() throws Exception {
        mvc.perform(get("/api/keys/nope"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("key 'nope' does not exist"));
    }

    @Test
    void invalidBodiesAre400() throws Exception {
        mvc.perform(put("/api/keys/k").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        // ^ "value" is @NotNull.
        mvc.perform(put("/api/keys/k").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\": \"v\", \"ttlSeconds\": 0}"))
                .andExpect(status().isBadRequest());
        // ^ ttlSeconds must be @Positive.
        mvc.perform(put("/api/keys/k").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void wrongTypeIs409() throws Exception {
        client.execute("RPUSH", "mylist", "a");
        mvc.perform(get("/api/keys/mylist"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("the key holds a list, set or sorted set, not a string value"));
    }

    @Test
    void incrementOnTextIs502() throws Exception {
        client.set("word", "hello");
        mvc.perform(post("/api/keys/word/increment"))
                .andExpect(status().isBadGateway());
    }

    // ---------- operations ----------

    @Test
    void healthIncludesMiniRedis() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components.miniRedis.status").value("UP"))
                .andExpect(jsonPath("$.components.miniRedis.details.reply").value("PONG"));
    }

    @Test
    void commandMetricsAreExposed() throws Exception {
        client.ping();
        mvc.perform(get("/actuator/metrics/miniredis.client.commands"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("miniredis.client.commands"));
    }
}
