package com.hussam.lhc.api;

import com.hussam.lhc.database.DatabaseManager;
import com.hussam.lhc.ingestion.PipelineManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.logging.Logger;

/**
 * Monitors system status and performance metrics.
 * <p>
 * Tracks uptime, throughput, and provides status via monitoring API.
 * Throughput calculation gives events/second rate for performance tracking.
 * </p>
 */
@Service
public class SystemMonitor {

    private static final Logger LOGGER = Logger.getLogger(SystemMonitor.class.getName());
    private static final Instant APPLICATION_START_TIME = Instant.now();

    private final DatabaseManager databaseManager;

    /**
     * Constructs a new SystemMonitor.
     *
     * @param databaseManager the database manager for retrieving statistics
     */
    @Autowired
    public SystemMonitor(DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
        LOGGER.info("SystemMonitor initialized. Application started at: " + APPLICATION_START_TIME);
    }

    /**
     * Retrieves the current system status.
     * <p>
     * The queue depth, active threads and throughput come from the pipelines that are
     * running in this application. When no pipeline is running, the processed count is
     * the number of events in the database and the throughput is zero. While the
     * database does not answer, the status reports the database as down and the
     * processed count as zero, because the number of stored events cannot be read.
     * </p>
     *
     * @return a SystemStatus object containing current system metrics
     */
    public SystemStatus getSystemStatus() {
        // The availability check comes first. While the database does not answer, the
        // status is built without a statistics query, so the outage is reported after a
        // single wait for a connection.
        boolean databaseAvailable = databaseManager.isDatabaseAvailable();
        DatabaseManager.DatabaseStatistics stats = databaseAvailable ? databaseManager.getStatistics() : null;
        PipelineManager.LiveStatistics live = PipelineManager.getLiveStatistics();

        String databaseStatus = databaseAvailable ? "UP" : "DOWN";
        String status = live.runningPipelines > 0 ? "PROCESSING" : "IDLE";
        long uptimeMillis = Duration.between(APPLICATION_START_TIME, Instant.now()).toMillis();
        String uptime = formatUptime(uptimeMillis);

        long processedCount = 0;
        if (live.runningPipelines > 0) {
            processedCount = live.processedEvents;
        } else if (stats != null) {
            processedCount = stats.totalEvents;
        }
        double eventsPerSecond = live.eventsPerSecond;

        LOGGER.info(String.format("System status: %s, database: %s, producers: %d, consumers: %d, " +
                "queue: %d, processed: %d, eventsPerSec: %.2f, uptime: %s",
                status, databaseStatus, live.activeProducers, live.activeConsumers, live.queuedEvents,
                processedCount, eventsPerSecond, uptime));

        return SystemStatus.builder()
                .status(status)
                .queueSize(live.queuedEvents)
                .databaseStatus(databaseStatus)
                .activeProducers(live.activeProducers)
                .activeConsumers(live.activeConsumers)
                .processedCount(processedCount)
                .eventsPerSecond(eventsPerSecond)
                .uptime(uptime)
                .build();
    }

    /**
     * Formats uptime in milliseconds to a human-readable string.
     *
     * @param millis the uptime in milliseconds
     * @return a formatted string (e.g., "1d 2h 3m 4s")
     */
    private String formatUptime(long millis) {
        long seconds = millis / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;
        long days = hours / 24;

        seconds = seconds % 60;
        minutes = minutes % 60;
        hours = hours % 24;

        if (days > 0) {
            return String.format("%dd %dh %dm %ds", days, hours, minutes, seconds);
        } else if (hours > 0) {
            return String.format("%dh %dm %ds", hours, minutes, seconds);
        } else if (minutes > 0) {
            return String.format("%dm %ds", minutes, seconds);
        } else {
            return String.format("%ds", seconds);
        }
    }

    /**
     * Returns the application start time.
     *
     * @return the Instant when the application started
     */
    public Instant getApplicationStartTime() {
        return APPLICATION_START_TIME;
    }
}
