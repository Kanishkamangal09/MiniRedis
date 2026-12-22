package com.miniredis.rest.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.net.ServerSocket;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The application when MiniRedis is NOT running. It must still start, answer
 * requests with 503, and report itself DOWN on the health endpoint.
 */
@SpringBootTest
@AutoConfigureMockMvc
class MiniRedisDownTest {

    @DynamicPropertySource
    static void pointAtNothing(DynamicPropertyRegistry registry) throws IOException {
        int freePort;
        try (ServerSocket probe = new ServerSocket(0)) {
            freePort = probe.getLocalPort();
        }
        // ^ Ask the OS for a free port, then release it: nothing listens there.
        registry.add("miniredis.port", () -> freePort);
    }

    @Autowired
    MockMvc mvc;

    @Test
    void requestsGet503() throws Exception {
        mvc.perform(get("/api/keys/anything"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("the data store is currently unavailable"));
    }

    @Test
    void healthIsDown() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.components.miniRedis.status").value("DOWN"));
    }
}
