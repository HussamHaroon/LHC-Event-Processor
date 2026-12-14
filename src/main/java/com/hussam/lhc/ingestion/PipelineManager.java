package com.hussam.lhc.ingestion;

import com.hussam.lhc.database.DatabaseManager;
import com.hussam.lhc.model.ParticleEvent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Orchestrates the producer-consumer pipeline for processing particle events.
 * <p>
 * Coordinates CSV producers and filtering consumers using thread pools.
 * Uses bounded queue for backpressure when producers outpace consumers.
 * </p>
 */
public class PipelineManager {
    private static final Logger LOGGER = Logger.getLogger(PipelineManager.class.getName());
    // Bounded queue prevents memory overflow if producers outpace consumers.
    // Capacity of 10,000 events balances memory (~1MB) with throughput.
    private static final int DEFAULT_QUEUE_CAPACITY = 10000;
    // Producer count matches CPU cores (I/O bound) - reads from disk.
    private static final int DEFAULT_PRODUCER_THREADS = 4;
    // Consumer count is doubled (CPU bound) - filters and processes events.
    private static final int DEFAULT_CONSUMER_THREADS = 4;

    // Pipelines that are running right now, so that the monitoring API can report on them.
    private static final Set<PipelineManager> RUNNING_PIPELINES = ConcurrentHashMap.newKeySet();

    private final int producerThreads;
    private final int consumerThreads;
    private final int queueCapacity;

    private BlockingQueue<ParticleEvent> eventQueue;
    private ExecutorService producerPool;
    private ExecutorService consumerPool;
    private PoisonPill poisonPill;
    private AtomicLong eventCounter;
    private AtomicLong highEnergyCounter;
    private AtomicLong totalConsumed;
    private AtomicInteger activeProducers;
    private AtomicInteger activeConsumers;
    private AtomicInteger failedTasks;
    private DatabaseManager dbManager;
    // A database manager that was passed in belongs to the caller and stays open.
    private final boolean ownsDbManager;
    // Both are written by the thread that runs the pipeline and read by the threads
    // that ask for the state of the pipeline.
    private volatile boolean isRunning;
    private volatile long pipelineStartTime;

    /**
     * Constructs a PipelineManager with the specified configuration.
     *
     * @param producerThreads the number of producer threads
     * @param consumerThreads the number of consumer threads
     * @param queueCapacity the capacity of the event queue
     */
    public PipelineManager(int producerThreads, int consumerThreads, int queueCapacity) {
        this(producerThreads, consumerThreads, queueCapacity, null);
    }

    /**
     * Constructs a PipelineManager with the specified configuration and custom database manager.
     *
     * @param producerThreads the number of producer threads
     * @param consumerThreads the number of consumer threads
     * @param queueCapacity the capacity of the event queue
     * @param dbManager the database manager to use
     */
    public PipelineManager(int producerThreads, int consumerThreads, int queueCapacity, DatabaseManager dbManager) {
        this.producerThreads = producerThreads;
        this.consumerThreads = consumerThreads;
        this.queueCapacity = queueCapacity;
        this.dbManager = dbManager;
        this.ownsDbManager = dbManager == null;
        this.isRunning = false;
    }

    /**
     * Constructs a PipelineManager with default configuration.
     */
    public PipelineManager() {
        this(DEFAULT_PRODUCER_THREADS, DEFAULT_CONSUMER_THREADS, DEFAULT_QUEUE_CAPACITY);
    }

    /**
     * Starts the pipeline processing for the given CSV files.
     * <p>
     * This method creates producer threads for each file and consumer threads
     * to process events. It blocks until all processing is complete. If a producer
     * or consumer fails, the other threads are stopped as well.
     * </p>
     *
     * @param csvFiles the list of CSV files to process
     * @param parser the data parser to use for reading files
     * @return true if every event read from the files was processed, false otherwise
     */
    public boolean start(List<Path> csvFiles, DataParser parser) {
        if (isRunning) {
            LOGGER.warning("Pipeline is already running");
            return false;
        }

        // Each producer reads one file, so more producer threads than files would sit idle.
        int producerCount = Math.max(1, Math.min(producerThreads, csvFiles.size()));

        LOGGER.info(String.format("Starting pipeline with %d producer(s) and %d consumer(s), queue capacity: %d",
                producerCount, consumerThreads, queueCapacity));

        eventCounter = new AtomicLong(0);
        highEnergyCounter = new AtomicLong(0);
        totalConsumed = new AtomicLong(0);
        activeProducers = new AtomicInteger(0);
        activeConsumers = new AtomicInteger(0);
        failedTasks = new AtomicInteger(0);
        poisonPill = new PoisonPill();
        // Use ArrayBlockingQueue for bounded capacity and thread-safe operations.
        eventQueue = new ArrayBlockingQueue<>(queueCapacity);
        if (dbManager == null) {
            dbManager = DatabaseManager.getInstance();
        }

        // Create fixed-size thread pools to control resource usage.
        // Non-daemon threads ensure clean shutdown before JVM exit.
        producerPool = Executors.newFixedThreadPool(producerCount,
                r -> {
                    Thread t = new Thread(r, "Producer-" + threadCounter());
                    t.setDaemon(false);
                    return t;
                });

        consumerPool = Executors.newFixedThreadPool(consumerThreads,
                r -> {
                    Thread t = new Thread(r, "Consumer-" + threadCounter());
                    t.setDaemon(false);
                    return t;
                });

        long startTime = System.currentTimeMillis();
        pipelineStartTime = startTime;
        RUNNING_PIPELINES.add(this);

        try {
            for (int i = 0; i < consumerThreads; i++) {
                EventConsumer consumer = new EventConsumer(eventQueue, highEnergyCounter, totalConsumed, i, poisonPill, dbManager);
                String taskName = "Consumer " + i;
                consumerPool.submit(() -> runTracked(consumer, activeConsumers, taskName));
            }

            for (Path file : csvFiles) {
                CsvProducer producer = new CsvProducer(file, parser, eventQueue, eventCounter);
                String taskName = "Producer for " + file.getFileName();
                producerPool.submit(() -> runTracked(producer, activeProducers, taskName));
            }

            isRunning = true;
            LOGGER.info("Pipeline started successfully");

            // Wait for all producers to finish reading files before stopping consumers.
            producerPool.shutdown();
            producerPool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);

            if (failedTasks.get() == 0) {
                // The termination flag lets a consumer exit when it finds the queue empty,
                // and one poison pill per consumer wakes up the consumers that are waiting.
                LOGGER.info("All producers completed, sending poison pills to consumers");
                poisonPill.signalTermination();
                for (int i = 0; i < consumerThreads; i++) {
                    // A pill that does not fit into a full queue is not needed: the consumers
                    // also stop on the termination flag once they have emptied the queue.
                    if (!eventQueue.offer(poisonPill, 1, TimeUnit.SECONDS)) {
                        LOGGER.warning("A poison pill did not fit into the queue; the consumers stop on the termination flag");
                    }
                }
            }

            consumerPool.shutdown();
            consumerPool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);

            long elapsed = System.currentTimeMillis() - startTime;

            // The run is complete when no thread failed and every event that was read
            // from the files was also taken from the queue.
            int failed = failedTasks.get();
            if (failed > 0 || eventCounter.get() != totalConsumed.get()) {
                LOGGER.severe(String.format("Pipeline failed in %d ms: %d thread(s) stopped with an error, " +
                                "%d events read, %d processed, %d high-energy events confirmed saved",
                        elapsed, failed, eventCounter.get(), totalConsumed.get(), highEnergyCounter.get()));
                return false;
            }

            LOGGER.info(String.format("Pipeline completed successfully in %d ms", elapsed));
            LOGGER.info(String.format("Statistics: Total events: %d, High-energy events: %d (%.2f%%), Processed: %d",
                    eventCounter.get(), highEnergyCounter.get(),
                    eventCounter.get() > 0 ? (highEnergyCounter.get() * 100.0 / eventCounter.get()) : 0, 
                    totalConsumed.get()));
            LOGGER.info(String.format("Throughput: %.0f events/second", (eventCounter.get() * 1000.0) / elapsed));

            try {
                LOGGER.info("Database Statistics: " + dbManager.getStatistics().toString());
            } catch (RuntimeException e) {
                // Every event was processed at this point, so the run stands on the
                // counters above even when the statistics cannot be read any more.
                LOGGER.warning("Database statistics are not available after the run: " + e.getMessage());
            }

            return true;

        } catch (InterruptedException e) {
            LOGGER.log(Level.SEVERE, "Pipeline interrupted during execution", e);
            Thread.currentThread().interrupt();
            shutdownNow();
            return false;
        } finally {
            RUNNING_PIPELINES.remove(this);
            if (dbManager != null && ownsDbManager) {
                dbManager.shutdown();
            }
            isRunning = false;
        }
    }

    /**
     * Immediately shuts down all producer and consumer threads.
     * <p>
     * This method attempts to gracefully shutdown the thread pools within 10 seconds,
     * then forcibly interrupts any remaining threads.
     * </p>
     */
    public void shutdownNow() {
        LOGGER.warning("Initiating immediate shutdown");

        if (producerPool != null && !producerPool.isShutdown()) {
            producerPool.shutdownNow();
            try {
                if (!producerPool.awaitTermination(10, TimeUnit.SECONDS)) {
                    LOGGER.warning("Producer pool did not terminate in time");
                }
            } catch (InterruptedException e) {
                LOGGER.log(Level.SEVERE, "Interrupted while waiting for producer pool shutdown", e);
                Thread.currentThread().interrupt();
            }
        }

        if (consumerPool != null && !consumerPool.isShutdown()) {
            consumerPool.shutdownNow();
            try {
                if (!consumerPool.awaitTermination(10, TimeUnit.SECONDS)) {
                    LOGGER.warning("Consumer pool did not terminate in time");
                }
            } catch (InterruptedException e) {
                LOGGER.log(Level.SEVERE, "Interrupted while waiting for consumer pool shutdown", e);
                Thread.currentThread().interrupt();
            }
        }

        if (poisonPill != null) {
            poisonPill.signalTermination();
        }

        if (dbManager != null && ownsDbManager) {
            dbManager.shutdown();
        }

        isRunning = false;
        LOGGER.info("Immediate shutdown completed");
    }

    /**
     * Runs a producer or consumer task, counts it in the live statistics, and stops the
     * other threads if it fails, so that none of them is left waiting on a queue that
     * nobody reads or fills anymore.
     *
     * @param task the producer or consumer to run
     * @param activeCount the counter of active threads to update
     * @param taskName the name used in the log
     */
    private void runTracked(Runnable task, AtomicInteger activeCount, String taskName) {
        activeCount.incrementAndGet();
        try {
            task.run();
        } catch (RuntimeException | Error e) {
            failedTasks.incrementAndGet();
            LOGGER.severe(taskName + " stopped with an error, stopping the pipeline");
            stopThreads();
        } finally {
            activeCount.decrementAndGet();
        }
    }

    /**
     * Interrupts all producer and consumer threads.
     */
    private void stopThreads() {
        if (producerPool != null) {
            producerPool.shutdownNow();
        }
        if (consumerPool != null) {
            consumerPool.shutdownNow();
        }
    }

    /**
     * Returns the current number of events in the queue.
     *
     * @return the current queue size, or 0 if the pipeline is not started
     */
    public int getCurrentQueueSize() {
        return eventQueue != null ? eventQueue.size() : 0;
    }

    /**
     * Returns the remaining capacity of the event queue.
     *
     * @return the remaining queue capacity, or 0 if the pipeline is not started
     */
    public int getRemainingCapacity() {
        return eventQueue != null ? eventQueue.remainingCapacity() : 0;
    }

    /**
     * Returns the total number of events processed so far.
     *
     * @return the total processed count
     */
    public long getProcessedCount() {
        return totalConsumed.get();
    }

    /**
     * Returns the total number of high-energy events saved to the database.
     *
     * @return the high-energy event count
     */
    public long getHighEnergyCount() {
        return highEnergyCounter.get();
    }

    /**
     * Summarises the pipelines that are running right now in this JVM.
     *
     * @return the combined live statistics, with zeros when no pipeline is running
     */
    public static LiveStatistics getLiveStatistics() {
        int activeProducers = 0;
        int activeConsumers = 0;
        int queuedEvents = 0;
        long processedEvents = 0;
        long earliestStart = Long.MAX_VALUE;

        for (PipelineManager pipeline : RUNNING_PIPELINES) {
            activeProducers += pipeline.activeProducers.get();
            activeConsumers += pipeline.activeConsumers.get();
            queuedEvents += pipeline.eventQueue.size();
            processedEvents += pipeline.totalConsumed.get();
            earliestStart = Math.min(earliestStart, pipeline.pipelineStartTime);
        }

        int runningPipelines = RUNNING_PIPELINES.size();
        double eventsPerSecond = 0.0;
        if (runningPipelines > 0) {
            long elapsed = System.currentTimeMillis() - earliestStart;
            if (elapsed > 0) {
                eventsPerSecond = (processedEvents * 1000.0) / elapsed;
            }
        }

        return new LiveStatistics(runningPipelines, activeProducers, activeConsumers, queuedEvents,
                processedEvents, eventsPerSecond);
    }

    /**
     * Indicates whether the pipeline is currently running.
     *
     * @return true if the pipeline is running, false otherwise
     */
    public boolean isRunning() {
        return isRunning;
    }

    private static int threadCounter = 0;
    private synchronized static int threadCounter() {
        return threadCounter++;
    }

    /**
     * Live statistics of the pipelines that are running at the moment of the call.
     */
    public static class LiveStatistics {
        public final int runningPipelines;
        public final int activeProducers;
        public final int activeConsumers;
        public final int queuedEvents;
        public final long processedEvents;
        public final double eventsPerSecond;

        public LiveStatistics(int runningPipelines, int activeProducers, int activeConsumers,
                              int queuedEvents, long processedEvents, double eventsPerSecond) {
            this.runningPipelines = runningPipelines;
            this.activeProducers = activeProducers;
            this.activeConsumers = activeConsumers;
            this.queuedEvents = queuedEvents;
            this.processedEvents = processedEvents;
            this.eventsPerSecond = eventsPerSecond;
        }

        @Override
        public String toString() {
            return String.format("LiveStatistics{runningPipelines=%d, activeProducers=%d, activeConsumers=%d, " +
                    "queuedEvents=%d, processedEvents=%d, eventsPerSecond=%.2f}",
                    runningPipelines, activeProducers, activeConsumers, queuedEvents,
                    processedEvents, eventsPerSecond);
        }
    }

    /**
     * Main entry point for running the pipeline manager from the command line.
     *
     * @param args command line arguments, where each argument should be a path to a CSV file
     */
    public static void main(String[] args) {
        try {
            int exitCode = runFromCommandLine(args);
            if (exitCode != 0) {
                System.exit(exitCode);
            }
        } catch (Exception e) {
            System.exit(logFailure(e));
        }
    }

    /**
     * Runs the command line pipeline and returns the exit code of the run, so the
     * command line logic can be exercised without ending the process.
     *
     * @param args command line arguments, where each argument should be a path to a CSV file
     * @return 0 when every event was processed or no files were given, 1 otherwise
     */
    static int runFromCommandLine(String[] args) {
        LOGGER.info("LHC Event Processor - Starting Pipeline Manager");

        List<Path> testFiles = new ArrayList<>();
        for (String arg : args) {
            testFiles.add(Path.of(arg));
        }

        if (testFiles.isEmpty()) {
            LOGGER.warning("No CSV files provided. Usage: java PipelineManager <file1.csv> <file2.csv> ...");
            return 0;
        }

        PipelineManager manager = new PipelineManager(2, 2, 5000);
        return manager.start(testFiles, new CsvParser()) ? 0 : 1;
    }

    /**
     * Logs the given failure as one SEVERE entry and returns the exit code that the
     * process should end with.
     *
     * @param e the failure to report
     * @return the exit code for the process
     */
    static int logFailure(Exception e) {
        LOGGER.log(Level.SEVERE, "Error: " + e.getMessage(), e);
        return 1;
    }
}
