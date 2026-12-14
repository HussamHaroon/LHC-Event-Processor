package com.hussam.lhc.api;

import com.hussam.lhc.api.IngestionTestConfig.GatingInMemoryDatabase;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests for starting an ingestion pipeline from the REST application.
 * <p>
 * The pipeline is held on a gate inside the in-memory database manager, so every
 * state is reached through a bounded wait on a deterministic condition instead of
 * a fixed sleep.
 * </p>
 */
@SpringBootTest(classes = IngestionServiceTest.IngestionTestBootstrap.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("IngestionService Tests")
class IngestionServiceTest {

    /**
     * Narrow bootstrap for this test class: only the REST package is scanned, so
     * the gated database manager of {@link IngestionTestConfig} is the only
     * database manager bean in the context.
     */
    @Configuration
    @EnableAutoConfiguration
    @ComponentScan(basePackages = "com.hussam.lhc.api",
            excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = Application.class))
    @Import(IngestionTestConfig.class)
    static class IngestionTestBootstrap {
    }

    /** Deadline for the bounded waits; a miss fails the test. */
    private static final long AWAIT_TIMEOUT_MILLIS = 30000;
    private static final String CSV_FILE_NAME = "events.csv";
    // The CSV holds five events; 50.0 GeV is not above the consumer threshold, so three rows are stored.
    private static final int EXPECTED_STORED_ROWS = 3;

    @TempDir
    static Path ingestionDirectory;

    /**
     * Points the ingestion directory property at the per-test temporary directory.
     *
     * @param registry the registry for the test properties
     */
    @DynamicPropertySource
    static void ingestionDirectoryProperty(DynamicPropertyRegistry registry) {
        registry.add("app.ingestion.directory", () -> ingestionDirectory.toString());
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private GatingInMemoryDatabase database;

    /**
     * Empties the in-memory store, so each test counts only its own rows.
     */
    @BeforeEach
    void resetDatabaseStore() {
        database.clearStored();
    }

    /**
     * Writes the CSV file used by the ingestion runs into the temporary directory.
     */
    @BeforeAll
    static void writeCsvFile() throws Exception {
        Files.writeString(ingestionDirectory.resolve(CSV_FILE_NAME), """
                event_id,timestamp,energy_gev,particle_type,detected_at_tracker
                11111111-1111-1111-1111-111111111111,2026-01-01T00:00:00Z,80.5,ELECTRON,true
                22222222-2222-2222-2222-222222222222,2026-01-01T00:01:00Z,30.0,MUON,false
                33333333-3333-3333-3333-333333333333,2026-01-01T00:02:00Z,120.25,PROTON,true
                44444444-4444-4444-4444-444444444444,2026-01-01T00:03:00Z,50.0,ELECTRON,false
                55555555-5555-5555-5555-555555555555,2026-01-01T00:04:00Z,75.0,MUON,true
                """);
    }

    @Test
    @DisplayName("POST /api/system/ingestion should return 202 with the system status")
    void startIngestion_Returns202WithSystemStatus() throws Exception {
        CountDownLatch gate = armGate();
        try {
            mockMvc.perform(post("/api/system/ingestion")
                            .param("file", CSV_FILE_NAME)
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isAccepted())
                    .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.status").exists())
                    .andExpect(jsonPath("$.databaseStatus").exists());

            releaseGate(gate);
            awaitStatus("IDLE", "after the ingestion was released");
            assertEquals(EXPECTED_STORED_ROWS, database.getStoredCount(),
                    "every event above 50 GeV should be stored");
        } finally {
            releaseGate(gate);
            awaitStatus("IDLE", "during cleanup");
        }
    }

    @Test
    @DisplayName("GET /api/system/status should report PROCESSING with active consumers while the insert is held")
    void status_ShowsProcessingWithActiveConsumersWhileInsertIsHeld() throws Exception {
        CountDownLatch gate = armGate();
        try {
            mockMvc.perform(post("/api/system/ingestion")
                            .param("file", CSV_FILE_NAME)
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isAccepted());

            // The gate is only reached when a consumer is flushing its batch into the database.
            awaitCondition("an insertBatch call waiting at the gate", () -> database.getThreadsAtGate() > 0);

            mockMvc.perform(get("/api/system/status")
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PROCESSING"))
                    .andExpect(jsonPath("$.activeConsumers", greaterThanOrEqualTo(1)));
        } finally {
            releaseGate(gate);
            awaitStatus("IDLE", "during cleanup");
        }
    }

    @Test
    @DisplayName("POST /api/system/ingestion should return 409 while an ingestion is running")
    void startIngestion_Returns409WhileIngestionIsRunning() throws Exception {
        CountDownLatch gate = armGate();
        try {
            mockMvc.perform(post("/api/system/ingestion")
                            .param("file", CSV_FILE_NAME)
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isAccepted());

            awaitCondition("an insertBatch call waiting at the gate", () -> database.getThreadsAtGate() > 0);

            mockMvc.perform(post("/api/system/ingestion")
                            .param("file", CSV_FILE_NAME)
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isConflict());
        } finally {
            releaseGate(gate);
            awaitStatus("IDLE", "during cleanup");
        }
    }

    @Test
    @DisplayName("GET /api/system/status should report IDLE and the stored rows after the insert is released")
    void status_ReturnsToIdleWithExpectedRowsAfterRelease() throws Exception {
        CountDownLatch gate = armGate();
        try {
            mockMvc.perform(post("/api/system/ingestion")
                            .param("file", CSV_FILE_NAME)
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isAccepted());

            awaitCondition("an insertBatch call waiting at the gate", () -> database.getThreadsAtGate() > 0);

            releaseGate(gate);
            awaitStatus("IDLE", "after the ingestion was released");

            mockMvc.perform(get("/api/system/status")
                            .accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("IDLE"));
            assertEquals(EXPECTED_STORED_ROWS, database.getStoredCount(),
                    "every event above 50 GeV should be stored");
        } finally {
            releaseGate(gate);
            awaitStatus("IDLE", "during cleanup");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"sub/events.csv", "sub\\events.csv"})
    @DisplayName("POST /api/system/ingestion should return 400 for a file name with a path separator")
    void startIngestion_RejectsFileNameWithPathSeparator(String fileName) throws Exception {
        mockMvc.perform(post("/api/system/ingestion")
                        .param("file", fileName)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", "../events.csv", "..\\events.csv"})
    @DisplayName("POST /api/system/ingestion should return 400 for a file name with a parent directory reference")
    void startIngestion_RejectsFileNameWithParentDirectoryReference(String fileName) throws Exception {
        mockMvc.perform(post("/api/system/ingestion")
                        .param("file", fileName)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/tmp/events.csv", "C:\\events.csv"})
    @DisplayName("POST /api/system/ingestion should return 400 for an absolute path")
    void startIngestion_RejectsAbsoluteFilePath(String fileName) throws Exception {
        mockMvc.perform(post("/api/system/ingestion")
                        .param("file", fileName)
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @CsvSource({
            "0, 2",
            "33, 2",
            "2, 0",
            "2, 33"
    })
    @DisplayName("POST /api/system/ingestion should return 400 for thread counts outside 1-32")
    void startIngestion_RejectsThreadCountOutsideAcceptedRange(int producers, int consumers) throws Exception {
        mockMvc.perform(post("/api/system/ingestion")
                        .param("file", CSV_FILE_NAME)
                        .param("producers", String.valueOf(producers))
                        .param("consumers", String.valueOf(consumers))
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/system/ingestion should return 404 for a file that does not exist")
    void startIngestion_Returns404ForMissingFile() throws Exception {
        mockMvc.perform(post("/api/system/ingestion")
                        .param("file", "ghost.csv")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound());
    }

    /**
     * Arms a fresh gate so the next ingestion is held inside insertBatch.
     *
     * @return the latch that releases the gate
     */
    private CountDownLatch armGate() {
        CountDownLatch gate = new CountDownLatch(1);
        database.setGate(gate);
        return gate;
    }

    /**
     * Releases the gate so a held insertBatch can continue.
     *
     * @param gate the latch from armGate
     */
    private static void releaseGate(CountDownLatch gate) {
        gate.countDown();
    }

    /**
     * Waits until the status endpoint reports the expected state.
     *
     * @param expectedStatus the status value to wait for
     * @param when the situation the wait belongs to, used in the failure message
     */
    private void awaitStatus(String expectedStatus, String when) {
        awaitCondition("system status " + expectedStatus + " " + when, () -> {
            try {
                return expectedStatus.equals(currentStatus());
            } catch (Exception e) {
                // A failed status request is retried until the deadline expires.
                return false;
            }
        });
    }

    /**
     * Reads the status value from the monitoring endpoint.
     *
     * @return the current status value
     */
    private String currentStatus() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/system/status")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.status");
    }

    /**
     * Bounded wait for a deterministic condition; the test fails when the
     * condition is not reached within the deadline, so no test ever hopes for a
     * state after a fixed sleep.
     *
     * @param description the condition, used in the failure message
     * @param condition the condition to wait for
     */
    private static void awaitCondition(String description, BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting for: " + description);
            }
        }
        fail("Condition not reached within " + AWAIT_TIMEOUT_MILLIS + " ms: " + description);
    }
}
