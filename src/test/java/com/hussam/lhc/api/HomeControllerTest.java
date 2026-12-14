package com.hussam.lhc.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests for the API index of the REST application.
 * <p>
 * The index names the endpoints a client can call, so it has to contain every
 * endpoint the controllers provide.
 * </p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(com.hussam.lhc.UnifiedTestConfig.class)
@DisplayName("HomeController Tests")
class HomeControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("GET /api should return 200 and list every endpoint")
    void testGetApiIndex_Returns200AndListsEveryEndpoint() throws Exception {
        mockMvc.perform(get("/api"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.application").value("LHC Event Processor API"))
                .andExpect(jsonPath("$.endpoints.length()").value(4))
                .andExpect(jsonPath("$.endpoints[?(@ == '/api/events/high-energy')]").exists())
                .andExpect(jsonPath("$.endpoints[?(@ == '/api/events/statistics')]").exists())
                .andExpect(jsonPath("$.endpoints[?(@ == '/api/system/status')]").exists())
                .andExpect(jsonPath("$.endpoints[?(@ == '/api/system/ingestion')]").exists());
    }
}
