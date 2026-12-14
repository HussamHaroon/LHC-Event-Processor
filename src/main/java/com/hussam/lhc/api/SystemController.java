package com.hussam.lhc.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.logging.Logger;

/**
 * REST controller for system monitoring and status information.
 * <p>
 * Provides endpoints for retrieving current system status including
 * processing state, throughput metrics, and uptime information.
 * </p>
 */
@RestController
@RequestMapping("/api/system")
@CrossOrigin(origins = "*", maxAge = 3600)
@Tag(name = "System Monitoring", description = "APIs for monitoring system status and performance")
public class SystemController {

    private static final Logger LOGGER = Logger.getLogger(SystemController.class.getName());

    private final SystemMonitor systemMonitor;
    private final IngestionService ingestionService;

    /**
     * Constructs a new SystemController.
     *
     * @param systemMonitor the system monitor for retrieving status information
     * @param ingestionService the service for starting ingestion pipelines
     */
    @Autowired
    public SystemController(SystemMonitor systemMonitor, IngestionService ingestionService) {
        this.systemMonitor = systemMonitor;
        this.ingestionService = ingestionService;
    }

    /**
     * Retrieves the current system status.
     */
    @GetMapping("/status")
    @Operation(
            summary = "Get system status",
            description = "Retrieve current system status including processing state, " +
                    "database availability, active pipeline threads, number of events processed, " +
                    "events per second, and system uptime."
    )
    @ApiResponses(value = {
            @ApiResponse(
                    responseCode = "200",
                    description = "Successfully retrieved system status",
                    content = @Content(schema = @Schema(implementation = SystemStatus.class))
            ),
            @ApiResponse(
                    responseCode = "500",
                    description = "Internal server error - failed to retrieve system status"
            )
    })
    public ResponseEntity<SystemStatus> getSystemStatus() {
        LOGGER.info("GET /api/system/status");

        try {
            SystemStatus status = systemMonitor.getSystemStatus();
            LOGGER.info(String.format("System status: status=%s, database=%s, producers=%d, consumers=%d, queue=%d, processed=%d, eventsPerSec=%.2f, uptime=%s",
                    status.getStatus(), status.getDatabaseStatus(), status.getActiveProducers(),
                    status.getActiveConsumers(), status.getQueueSize(), status.getProcessedCount(),
                    status.getEventsPerSecond(), status.getUptime()));
            return ResponseEntity.ok(status);
        } catch (Exception e) {
            LOGGER.severe(String.format("Failed to retrieve system status: %s", e.getMessage()));
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * Starts an ingestion pipeline for a CSV file from the ingestion directory.
     */
    @PostMapping("/ingestion")
    @Operation(
            summary = "Start an ingestion pipeline",
            description = "Start a producer/consumer pipeline that reads a CSV file from the " +
                    "ingestion directory and stores the events above 50 GeV in the database. " +
                    "The ingestion runs in the background, the current system status is returned, " +
                    "and GET /api/system/status reports PROCESSING while it runs."
    )
    @ApiResponses(value = {
            @ApiResponse(
                    responseCode = "202",
                    description = "Ingestion started",
                    content = @Content(schema = @Schema(implementation = SystemStatus.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "The file parameter is not a plain file name inside the ingestion " +
                            "directory, or producers/consumers is outside 1-32"
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "The file does not exist in the ingestion directory"
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "An ingestion pipeline is already running"
            ),
            @ApiResponse(
                    responseCode = "500",
                    description = "Internal server error - failed to start the ingestion"
            )
    })
    public ResponseEntity<SystemStatus> startIngestion(
            @RequestParam("file") String file,
            @RequestParam(name = "producers", defaultValue = "2") int producers,
            @RequestParam(name = "consumers", defaultValue = "2") int consumers) {
        LOGGER.info(String.format("POST /api/system/ingestion: file=%s, producers=%d, consumers=%d",
                file, producers, consumers));

        try {
            SystemStatus status = ingestionService.startIngestion(file, producers, consumers);
            return ResponseEntity.accepted().body(status);
        } catch (IngestionValidationException e) {
            LOGGER.warning(String.format("Ingestion request rejected: %s", e.getMessage()));
            return ResponseEntity.badRequest().build();
        } catch (IngestionFileNotFoundException e) {
            LOGGER.warning(String.format("Ingestion request for a missing file: %s", e.getMessage()));
            return ResponseEntity.notFound().build();
        } catch (IngestionAlreadyRunningException e) {
            LOGGER.warning(String.format("Ingestion request while a pipeline is running: %s", e.getMessage()));
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        } catch (Exception e) {
            LOGGER.severe(String.format("Failed to start the ingestion: %s", e.getMessage()));
            return ResponseEntity.internalServerError().build();
        }
    }
}
