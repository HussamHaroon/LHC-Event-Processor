package com.hussam.lhc.api;

import com.hussam.lhc.database.DatabaseManager;
import com.hussam.lhc.model.ParticleEvent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test configuration for the ingestion tests.
 * <p>
 * Supplies a thread-safe in-memory DatabaseManager whose insertBatch waits on a
 * CountDownLatch, so a test can hold the pipeline in the middle of a database
 * insert and observe the system while the ingestion is running.
 * </p>
 */
@TestConfiguration
public class IngestionTestConfig {

    /**
     * Constructs a new IngestionTestConfig.
     */
    public IngestionTestConfig() {
    }

    /**
     * Provides the in-memory database manager used by the ingestion tests.
     *
     * @return a database manager with a gated insertBatch
     */
    @Bean
    public GatingInMemoryDatabase gatingInMemoryDatabase() {
        return new GatingInMemoryDatabase();
    }

    /**
     * In-memory DatabaseManager that keeps every inserted event in a list and can
     * hold insertBatch calls on a CountDownLatch.
     */
    public static class GatingInMemoryDatabase extends DatabaseManager {

        private final List<ParticleEvent> storedEvents = new ArrayList<>();
        private final AtomicInteger threadsAtGate = new AtomicInteger(0);

        // Replaced by a test before an ingestion starts; volatile so the worker
        // and consumer threads see the current gate.
        private volatile CountDownLatch gate = new CountDownLatch(1);

        /**
         * Constructs a new GatingInMemoryDatabase.
         */
        public GatingInMemoryDatabase() {
        }

        /**
         * The in-memory store holds nothing that needs to be closed.
         */
        @Override
        public void shutdown() {
        }

        /**
         * Replaces the latch that holds insertBatch calls.
         *
         * @param gate the latch that insertBatch waits on
         */
        public void setGate(CountDownLatch gate) {
            this.gate = gate;
        }

        /**
         * Returns the number of insertBatch calls currently waiting at the gate.
         *
         * @return the number of threads held on the latch
         */
        public int getThreadsAtGate() {
            return threadsAtGate.get();
        }

        /**
         * Returns the number of events stored so far.
         *
         * @return the number of events in the in-memory store
         */
        public int getStoredCount() {
            synchronized (storedEvents) {
                return storedEvents.size();
            }
        }

        /**
         * Empties the store, so each test counts only its own rows.
         */
        public void clearStored() {
            synchronized (storedEvents) {
                storedEvents.clear();
            }
        }

        /**
         * Waits on the gate and then stores the batch in memory.
         *
         * @param events the events to store
         */
        @Override
        public void insertBatch(List<ParticleEvent> events) {
            CountDownLatch currentGate = gate;
            threadsAtGate.incrementAndGet();
            try {
                currentGate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting at the insert gate", e);
            } finally {
                threadsAtGate.decrementAndGet();
            }
            synchronized (storedEvents) {
                storedEvents.addAll(events);
            }
        }

        /**
         * Returns the stored events above the given energy.
         *
         * @param limit the maximum number of events to return
         * @param minEnergy the minimum energy in GeV
         * @return the stored events matching the filter
         */
        @Override
        public List<ParticleEvent> queryHighEnergyEvents(int limit, double minEnergy) {
            synchronized (storedEvents) {
                List<ParticleEvent> result = new ArrayList<>();
                for (ParticleEvent event : storedEvents) {
                    if (event.getEnergyGev() >= minEnergy) {
                        result.add(event);
                        if (result.size() >= limit) {
                            break;
                        }
                    }
                }
                return result;
            }
        }

        /**
         * Counts the stored events above the given energy.
         *
         * @param minEnergy the minimum energy in GeV
         * @return the number of stored events matching the filter
         */
        @Override
        public long countHighEnergyEvents(double minEnergy) {
            synchronized (storedEvents) {
                return storedEvents.stream()
                        .filter(event -> event.getEnergyGev() >= minEnergy)
                        .count();
            }
        }

        /**
         * Builds the statistics from the stored events.
         *
         * @return the statistics over the in-memory store
         */
        @Override
        public DatabaseStatistics getStatistics() {
            synchronized (storedEvents) {
                if (storedEvents.isEmpty()) {
                    return new DatabaseStatistics(0, 0.0, 0.0, 0.0, 0);
                }

                double totalEnergy = 0;
                double maxEnergy = Double.MIN_VALUE;
                double minEnergy = Double.MAX_VALUE;
                long highEnergyCount = 0;

                for (ParticleEvent event : storedEvents) {
                    totalEnergy += event.getEnergyGev();
                    maxEnergy = Math.max(maxEnergy, event.getEnergyGev());
                    minEnergy = Math.min(minEnergy, event.getEnergyGev());
                    if (event.getEnergyGev() >= 50.0) {
                        highEnergyCount++;
                    }
                }

                return new DatabaseStatistics(
                        storedEvents.size(),
                        totalEnergy / storedEvents.size(),
                        maxEnergy,
                        minEnergy,
                        highEnergyCount
                );
            }
        }

        /**
         * The in-memory store is always available.
         *
         * @return true
         */
        @Override
        public boolean isDatabaseAvailable() {
            return true;
        }

        /**
         * The in-memory store has no connection pool, so the depth is zero.
         *
         * @return 0
         */
        @Override
        public int getQueueDepth() {
            return 0;
        }
    }
}
