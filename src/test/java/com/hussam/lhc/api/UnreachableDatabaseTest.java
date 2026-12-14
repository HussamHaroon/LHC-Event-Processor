package com.hussam.lhc.api;

import com.hussam.lhc.database.DatabaseManager;
import com.hussam.lhc.model.ParticleEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Tests for the answers of the REST application while the database does not respond.
 * <p>
 * A database manager whose every read fails stands in for a database that is down.
 * </p>
 */
@DisplayName("Unreachable Database Tests")
class UnreachableDatabaseTest {

    /**
     * Stands in for a database manager whose pool cannot hand out a connection.
     */
    private static class UnreachableDatabase extends DatabaseManager {

        @Override
        public boolean isDatabaseAvailable() {
            return false;
        }

        @Override
        public DatabaseStatistics getStatistics() {
            throw new RuntimeException("Statistics query failed");
        }

        @Override
        public List<ParticleEvent> queryHighEnergyEvents(int limit, double minEnergy) {
            throw new RuntimeException("Query failed");
        }

        @Override
        public void shutdown() {
        }
    }

    /**
     * Verifies that the system status can still be read and names the database as down.
     */
    @Test
    @DisplayName("System status reports the database as DOWN while it does not respond")
    void testSystemStatus_WithUnreachableDatabase_ReportsDown() {
        SystemStatus status = new SystemMonitor(new UnreachableDatabase()).getSystemStatus();

        assertEquals("DOWN", status.getDatabaseStatus());
        assertEquals("IDLE", status.getStatus());
        assertEquals(0, status.getProcessedCount());
        assertNotNull(status.getUptime());
    }

    /**
     * Verifies that a statistics request ends in an error response instead of zeros.
     */
    @Test
    @DisplayName("Statistics answer 500 while the database does not respond")
    void testStatistics_WithUnreachableDatabase_Returns500() {
        ResponseEntity<Map<String, Object>> response =
                new EventController(new UnreachableDatabase()).getStatistics();

        assertEquals(500, response.getStatusCode().value());
        assertNull(response.getBody());
    }

    /**
     * Verifies that a request for events ends in an error response instead of an empty list.
     */
    @Test
    @DisplayName("High-energy events answer 500 while the database does not respond")
    void testHighEnergyEvents_WithUnreachableDatabase_Returns500() {
        ResponseEntity<List<ParticleEvent>> response =
                new EventController(new UnreachableDatabase()).getHighEnergyEvents(10, 50.0);

        assertEquals(500, response.getStatusCode().value());
        assertNull(response.getBody());
    }
}
