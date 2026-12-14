package com.hussam.lhc.ingestion;

import com.hussam.lhc.UnifiedTestConfig;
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
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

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

    @Test
    @DisplayName("A database manager that was passed in stays open after the run")
    void testPassedInDatabaseStaysOpen() throws Exception {
        Path csvFile = createTestFile("shared.csv", 2000);
        ClosableRecordingDatabase database = new ClosableRecordingDatabase();
        PipelineManager manager = new PipelineManager(2, 2, 1000, database);

        assertTrue(startAndWait(manager, csvFile));
        assertEquals(1000, database.saved.size());
        assertFalse(database.shutdownCalled);
    }

    @Test
    @DisplayName("A producer that reads its file to the end reports completion")
    void testProducerReportsCompletionAfterFullRead() throws Exception {
        Path csvFile = createTestFile("complete-producer.csv", 10);
        CsvProducer producer = new CsvProducer(csvFile, new CsvParser(),
                new ArrayBlockingQueue<>(100), new AtomicLong());

        Logger producerLogger = Logger.getLogger(CsvProducer.class.getName());
        Level originalLevel = producerLogger.getLevel();
        CaptureHandler handler = attachCaptureHandler(producerLogger);
        try {
            producer.run();
        } finally {
            detachCaptureHandler(producerLogger, handler, originalLevel);
        }

        assertEquals(1, handler.recordsMatching(Level.INFO, "Producer completed for file").size());
        assertEquals(0, handler.recordsMatching(Level.INFO, "stopped early").size());
    }

    @Test
    @DisplayName("An interrupted producer reports the events it had read")
    void testProducerInterruptedMidFile() throws Exception {
        // The queue holds a single event, so the producer blocks on the second one and
        // the interrupt reaches it while it waits for space.
        Path csvFile = createTestFile("interrupted.csv", 10000);
        AtomicLong eventCounter = new AtomicLong();
        CsvProducer producer = new CsvProducer(csvFile, new CsvParser(),
                new ArrayBlockingQueue<>(1), eventCounter);

        Logger producerLogger = Logger.getLogger(CsvProducer.class.getName());
        Level originalLevel = producerLogger.getLevel();
        CaptureHandler handler = attachCaptureHandler(producerLogger);
        Thread producerThread = new Thread(producer, "producer-under-test");
        try {
            producerThread.start();
            awaitEventCount(eventCounter, 1);

            producerThread.interrupt();
            producerThread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            assertFalse(producerThread.isAlive());
        } finally {
            detachCaptureHandler(producerLogger, handler, originalLevel);
        }

        assertEquals(1, handler.recordsMatching(Level.INFO, "stopped early").size());
        assertEquals(0, handler.recordsMatching(Level.INFO, "Producer completed for file").size());
    }

    @Test
    @DisplayName("A command line failure is logged once as SEVERE and yields exit code 1")
    void testCommandLineFailureIsLoggedOnce() {
        Logger managerLogger = Logger.getLogger(PipelineManager.class.getName());
        Level originalLevel = managerLogger.getLevel();
        CaptureHandler handler = attachCaptureHandler(managerLogger);
        try {
            assertEquals(1, PipelineManager.logFailure(
                    new RuntimeException("Connection pool cannot be created")));
        } finally {
            detachCaptureHandler(managerLogger, handler, originalLevel);
        }

        assertEquals(1, handler.recordsMatching(Level.SEVERE, "Connection pool cannot be created").size());
    }

    @Test
    @DisplayName("The command line run without files succeeds without touching the database")
    void testRunCommandLineWithoutFiles() {
        assertEquals(0, PipelineManager.runFromCommandLine(new String[0]));
    }

    @Test
    @DisplayName("The in-memory test database accepts concurrent inserts from several threads")
    void testInMemoryDatabaseConcurrentInserts() throws Exception {
        UnifiedTestConfig.InMemoryTestDatabase database = new UnifiedTestConfig.InMemoryTestDatabase();
        int threadCount = 4;
        int batchesPerThread = 25;
        int batchSize = 100;

        ExecutorService inserters = Executors.newFixedThreadPool(threadCount);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threadCount; t++) {
                futures.add(inserters.submit(() -> {
                    for (int b = 0; b < batchesPerThread; b++) {
                        List<ParticleEvent> events = new ArrayList<>();
                        for (int i = 0; i < batchSize; i++) {
                            events.add(new ParticleEvent(UUID.randomUUID(), Instant.now(),
                                    100.0, ParticleType.ELECTRON, true));
                        }
                        database.insertBatch(events);
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
        } finally {
            inserters.shutdownNow();
        }

        // The database starts with 20 seeded events, all of them above the threshold.
        assertEquals(20 + threadCount * batchesPerThread * batchSize,
                database.countHighEnergyEvents(50.0));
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
     * Waits until the given counter reaches the expected value.
     *
     * @param counter the counter to watch
     * @param expected the value to wait for
     */
    private static void awaitEventCount(AtomicLong counter, long expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (counter.get() != expected) {
            if (System.currentTimeMillis() > deadline) {
                fail("Producer did not reach " + expected + " events in time");
            }
            Thread.sleep(10);
        }
    }

    /**
     * Attaches a capture handler to the given logger and makes it publish every level.
     *
     * @param logger the logger to capture from
     * @return the attached handler
     */
    private static CaptureHandler attachCaptureHandler(Logger logger) {
        CaptureHandler handler = new CaptureHandler();
        handler.setLevel(Level.ALL);
        logger.addHandler(handler);
        logger.setLevel(Level.ALL);
        return handler;
    }

    /**
     * Removes a capture handler from the given logger and restores its level.
     *
     * @param logger the logger the handler was attached to
     * @param handler the handler to remove
     * @param originalLevel the level the logger had before the handler was attached
     */
    private static void detachCaptureHandler(Logger logger, CaptureHandler handler, Level originalLevel) {
        logger.removeHandler(handler);
        logger.setLevel(originalLevel);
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
     * Stores every inserted event in a list and remembers whether it was asked to shut down.
     */
    private static final class ClosableRecordingDatabase extends RecordingDatabase {
        private volatile boolean shutdownCalled;

        @Override
        public void shutdown() {
            shutdownCalled = true;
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

    /**
     * Collects the log records published through it, so that tests can assert on the
     * logged lines instead of reading them from the console.
     */
    private static final class CaptureHandler extends Handler {
        private final List<LogRecord> records = new ArrayList<>();

        @Override
        public void publish(LogRecord record) {
            synchronized (records) {
                records.add(record);
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        /**
         * Returns the captured records of the given level whose message contains the given part.
         *
         * @param level the level to match
         * @param messagePart the message part to match
         * @return the matching records
         */
        List<LogRecord> recordsMatching(Level level, String messagePart) {
            synchronized (records) {
                List<LogRecord> matches = new ArrayList<>();
                for (LogRecord record : records) {
                    if (record.getLevel() == level && record.getMessage().contains(messagePart)) {
                        matches.add(record);
                    }
                }
                return matches;
            }
        }
    }
}
