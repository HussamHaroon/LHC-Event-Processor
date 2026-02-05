package com.hussam.lhc.ingestion;

import com.hussam.lhc.database.DatabaseManager;
import com.hussam.lhc.model.ParticleEvent;
import com.hussam.lhc.model.ParticleType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the pipeline manager: completion, live statistics and failure handling.
 * <p>
 * The pipelines run against small in-memory databases, so these tests need no
 * PostgreSQL service. Every run is waited for with a timeout, so a pipeline that
 * hangs fails its test instead of blocking the build.
 * </p>
 */
@DisplayName("Pipeline Manager Tests")
class PipelineManagerTest {

    private static final long TIMEOUT_SECONDS = 60;

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("A complete run returns true and saves every high-energy event")
    void testCompleteRun() throws Exception {
        Path csvFile = createTestFile("complete.csv", 5000);
        RecordingDatabase database = new RecordingDatabase();
        PipelineManager manager = new PipelineManager(2, 2, 1000, database);

        assertTrue(startAndWait(manager, csvFile));
        assertEquals(5000, manager.getProcessedCount());
        assertEquals(2500, manager.getHighEnergyCount());
        assertEquals(2500, database.saved.size());
        assertEquals(0, PipelineManager.getLiveStatistics().runningPipelines);
    }

    @Test
    @DisplayName("Live statistics describe the pipeline while it is running")
    void testLiveStatistics() throws Exception {
        Path csvFile = createTestFile("live.csv", 50000);
        BlockingDatabase database = new BlockingDatabase();
        PipelineManager manager = new PipelineManager(2, 2, 1000, database);

        ExecutorService runner = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> result = runner.submit(() -> manager.start(List.of(csvFile), new CsvParser()));

            // Both consumers end up waiting in the database and the producer fills the queue.
            assertTrue(database.insertStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            PipelineManager.LiveStatistics live = awaitLiveState();

            assertEquals(1, live.runningPipelines);
            assertEquals(1, live.activeProducers);
            assertEquals(2, live.activeConsumers);
            assertEquals(1000, live.queuedEvents);
            assertTrue(live.processedEvents > 0);
            assertTrue(live.eventsPerSecond > 0);

            database.release.countDown();
            assertTrue(result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            assertEquals(25000, database.saved.size());
            assertEquals(0, PipelineManager.getLiveStatistics().runningPipelines);
        } finally {
            database.release.countDown();
            runner.shutdownNow();
        }
    }

    @Test
    @DisplayName("A failing database stops the pipeline and the run returns false")
    void testDatabaseFailure() throws Exception {
        Path csvFile = createTestFile("failure.csv", 50000);
        // Batches hold 1000 events, so exactly two of them are stored before the database fails.
        FailingDatabase database = new FailingDatabase(2000);
        PipelineManager manager = new PipelineManager(2, 2, 1000, database);

        assertFalse(startAndWait(manager, csvFile));
        assertEquals(2000, manager.getHighEnergyCount());
        assertEquals(2000, database.saved.size());
        assertEquals(0, PipelineManager.getLiveStatistics().runningPipelines);
    }

    @Test
    @DisplayName("A file that cannot be read fails the run")
    void testMissingFile() throws Exception {
        PipelineManager manager = new PipelineManager(2, 2, 1000, new RecordingDatabase());

        assertFalse(startAndWait(manager, tempDir.resolve("missing.csv")));
    }

    /**
     * Runs the pipeline on a separate thread and waits for it with a timeout.
     *
     * @param manager the pipeline to run
     * @param csvFile the file to process
     * @return the result of the run
     */
    private boolean startAndWait(PipelineManager manager, Path csvFile) throws Exception {
        ExecutorService runner = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> result = runner.submit(() -> manager.start(List.of(csvFile), new CsvParser()));
            return result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } finally {
            runner.shutdownNow();
        }
    }

    /**
     * Waits until the queue of the running pipeline is full and its threads are counted.
     *
     * @return the live statistics of that state
     */
    private PipelineManager.LiveStatistics awaitLiveState() throws InterruptedException {
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        PipelineManager.LiveStatistics live = PipelineManager.getLiveStatistics();
        while (live.activeProducers != 1 || live.activeConsumers != 2 || live.queuedEvents != 1000) {
            if (System.currentTimeMillis() > deadline) {
                return live;
            }
            Thread.sleep(10);
            live = PipelineManager.getLiveStatistics();
        }
        return live;
    }

    /**
     * Writes a CSV file in which every second event is above the 50 GeV threshold.
     *
     * @param name the file name
     * @param rows the number of events to write
     * @return the path of the file
     */
    private Path createTestFile(String name, int rows) throws Exception {
        Path file = tempDir.resolve(name);
        try (BufferedWriter writer = Files.newBufferedWriter(file)) {
            writer.write("event_id,timestamp,energy_gev,particle_type,detected_at_tracker\n");
            for (int i = 0; i < rows; i++) {
                double energy = i % 2 == 0 ? 100.0 : 10.0;
                writer.write(String.format("%s,%s,%.2f,%s,%b%n",
                        UUID.randomUUID(), Instant.now(), energy, ParticleType.ELECTRON, true));
            }
        }
        return file;
    }

    /**
     * Stores every inserted event in a list.
     */
    private static class RecordingDatabase extends DatabaseManager {
        protected final List<ParticleEvent> saved = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void insertBatch(List<ParticleEvent> events) {
            saved.addAll(events);
        }

        @Override
        public DatabaseStatistics getStatistics() {
            return new DatabaseStatistics(saved.size(), 0.0, 0.0, 0.0, saved.size());
        }
    }

    /**
     * Accepts inserts until a given number of events is reached and fails every insert after that.
     */
    private static final class FailingDatabase extends RecordingDatabase {
        private final int acceptedEvents;
        private final AtomicInteger offeredEvents = new AtomicInteger();

        FailingDatabase(int acceptedEvents) {
            this.acceptedEvents = acceptedEvents;
        }

        @Override
        public void insertBatch(List<ParticleEvent> events) {
            if (offeredEvents.addAndGet(events.size()) > acceptedEvents) {
                throw new IllegalStateException("Database is unavailable");
            }
            super.insertBatch(events);
        }
    }

    /**
     * Holds every insert until it is released, so that the pipeline stays in progress.
     */
    private static final class BlockingDatabase extends RecordingDatabase {
        private final CountDownLatch insertStarted = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void insertBatch(List<ParticleEvent> events) {
            insertStarted.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            super.insertBatch(events);
        }
    }
}
