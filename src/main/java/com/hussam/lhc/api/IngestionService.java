package com.hussam.lhc.api;

import com.hussam.lhc.database.DatabaseManager;
import com.hussam.lhc.ingestion.CsvParser;
import com.hussam.lhc.ingestion.PipelineManager;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Starts ingestion pipelines for the REST application.
 * <p>
 * Runs a {@link PipelineManager} on a background thread with the Spring-managed
 * {@link DatabaseManager}, so the monitoring API reports the pipeline while it
 * runs and the database manager stays open. Only one ingestion runs at a time.
 * </p>
 */
@Service
public class IngestionService {

    private static final Logger LOGGER = Logger.getLogger(IngestionService.class.getName());

    /** Range of producer and consumer counts accepted from the API. */
    static final int MIN_THREAD_COUNT = 1;
    static final int MAX_THREAD_COUNT = 32;
    // Bounded queue for backpressure between producers and consumers.
    private static final int QUEUE_CAPACITY = 5000;

    private final SystemMonitor systemMonitor;
    private final DatabaseManager databaseManager;
    private final Path ingestionDirectory;

    // The claim on the single ingestion slot; taken before a pipeline is started.
    private final AtomicBoolean ingestionRunning = new AtomicBoolean(false);

    // Single worker keeps the one-ingestion-at-a-time rule simple.
    private final ExecutorService ingestionWorker =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "ingestion-worker"));

    /**
     * Constructs a new IngestionService.
     *
     * @param systemMonitor the system monitor for the returned status
     * @param databaseManager the database manager the pipelines store events with
     * @param ingestionDirectory the directory that holds the CSV files the API may read
     */
    @Autowired
    public IngestionService(SystemMonitor systemMonitor,
                            DatabaseManager databaseManager,
                            @Value("${app.ingestion.directory:data}") String ingestionDirectory) {
        this.systemMonitor = systemMonitor;
        this.databaseManager = databaseManager;
        this.ingestionDirectory = Paths.get(ingestionDirectory);
        LOGGER.info("Ingestion service initialized. Directory: " + ingestionDirectory);
    }

    /**
     * Starts an ingestion pipeline in the background.
     * <p>
     * The pipeline reads the requested CSV file from the ingestion directory and
     * stores the events above 50 GeV with the application database manager. The
     * call returns as soon as the pipeline is handed to the worker thread; the
     * monitoring API reports the pipeline while it runs.
     * </p>
     *
     * @param fileName a plain file name inside the ingestion directory
     * @param producers the number of producer threads
     * @param consumers the number of consumer threads
     * @return the system status at the moment the ingestion was accepted
     * @throws IngestionValidationException if the file name is not a plain name inside
     *         the ingestion directory or a thread count is outside the accepted range
     * @throws IngestionFileNotFoundException if the file does not exist in the ingestion directory
     * @throws IngestionAlreadyRunningException if an ingestion pipeline is already running
     */
    public SystemStatus startIngestion(String fileName, int producers, int consumers) {
        validateThreadCount(producers, "producers");
        validateThreadCount(consumers, "consumers");
        Path csvFile = resolveIngestionFile(fileName);

        // The slot is claimed before anything is started, so two simultaneous
        // requests cannot both pass this point.
        if (!ingestionRunning.compareAndSet(false, true)) {
            throw new IngestionAlreadyRunningException("An ingestion pipeline is already running");
        }

        try {
            PipelineManager pipeline = new PipelineManager(producers, consumers, QUEUE_CAPACITY, databaseManager);
            List<Path> csvFiles = List.of(csvFile);
            ingestionWorker.submit(() -> runIngestion(pipeline, csvFiles, fileName, producers, consumers));
        } catch (RejectedExecutionException e) {
            // The application is shutting down; the slot is released so nothing stays claimed.
            ingestionRunning.set(false);
            LOGGER.warning("Ingestion request refused because the worker is shutting down");
            throw new IllegalStateException("Ingestion cannot be started while the application is stopping", e);
        }

        LOGGER.info(String.format("Ingestion accepted: file=%s, producers=%d, consumers=%d, queueCapacity=%d",
                fileName, producers, consumers, QUEUE_CAPACITY));
        return systemMonitor.getSystemStatus();
    }

    /**
     * Runs one ingestion pipeline on the worker thread and releases the ingestion
     * slot when the run is over.
     *
     * @param pipeline the pipeline to run
     * @param csvFiles the CSV files to process
     * @param fileName the name of the requested file, used in the log
     * @param producers the number of producer threads, used in the log
     * @param consumers the number of consumer threads, used in the log
     */
    private void runIngestion(PipelineManager pipeline, List<Path> csvFiles,
                              String fileName, int producers, int consumers) {
        try {
            // start() blocks until the run is over and leaves the database manager open.
            boolean completed = pipeline.start(csvFiles, new CsvParser());
            if (completed) {
                LOGGER.info(String.format("Ingestion of %s completed with %d producer(s) and %d consumer(s)",
                        fileName, producers, consumers));
            } else {
                LOGGER.warning(String.format("Ingestion of %s did not process every event that was read", fileName));
            }
        } catch (RuntimeException e) {
            LOGGER.log(Level.SEVERE, String.format("Ingestion of %s stopped with an error", fileName), e);
        } finally {
            ingestionRunning.set(false);
        }
    }

    /**
     * Checks that a thread count is inside the accepted range.
     *
     * @param count the requested number of threads
     * @param name the request parameter name, used in the error message
     */
    private static void validateThreadCount(int count, String name) {
        if (count < MIN_THREAD_COUNT || count > MAX_THREAD_COUNT) {
            throw new IngestionValidationException(String.format(
                    "%s must be between %d and %d, got %d", name, MIN_THREAD_COUNT, MAX_THREAD_COUNT, count));
        }
    }

    /**
     * Resolves a plain file name inside the ingestion directory.
     * <p>
     * Only a name that designates a file directly inside the ingestion directory
     * is accepted. Names with path elements are rejected so that the endpoint
     * cannot reach outside that directory.
     * </p>
     *
     * @param fileName the plain file name from the request
     * @return the path of the file inside the ingestion directory
     */
    private Path resolveIngestionFile(String fileName) {
        if (fileName == null || fileName.isBlank()
                || fileName.contains("/") || fileName.contains("\\")
                || fileName.contains("..")) {
            throw new IngestionValidationException(
                    "The file parameter must be a plain file name without path elements: " + fileName);
        }

        final Path candidate;
        try {
            candidate = Paths.get(fileName);
        } catch (InvalidPathException e) {
            throw new IngestionValidationException(
                    "The file parameter is not a valid file name: " + fileName);
        }

        // A drive-relative name such as "C:events.csv" is not a plain file name either,
        // and a path without any name part is not one either.
        Path namePart = candidate.getFileName();
        if (candidate.isAbsolute() || namePart == null || !fileName.equals(namePart.toString())) {
            throw new IngestionValidationException(
                    "The file parameter must be a plain file name without path elements: " + fileName);
        }

        Path directory = ingestionDirectory.toAbsolutePath().normalize();
        Path csvFile = directory.resolve(fileName).normalize();
        if (!csvFile.startsWith(directory)) {
            throw new IngestionValidationException(
                    "The file parameter must stay inside the ingestion directory: " + fileName);
        }
        if (!Files.isRegularFile(csvFile)) {
            throw new IngestionFileNotFoundException("No CSV file named " + fileName + " in the ingestion directory");
        }
        return csvFile;
    }

    /**
     * Stops a running ingestion so that the application can shut down promptly.
     * <p>
     * The worker thread is interrupted, which makes the pipeline stop its producer
     * and consumer threads as well.
     * </p>
     */
    @PreDestroy
    public void shutdown() {
        LOGGER.info("Stopping the ingestion service");
        ingestionWorker.shutdownNow();
        try {
            if (!ingestionWorker.awaitTermination(30, TimeUnit.SECONDS)) {
                LOGGER.warning("The ingestion worker did not terminate in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
