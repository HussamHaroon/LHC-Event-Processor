# Architecture Diagrams

The thread and queue numbers in the diagrams show the class defaults of `PipelineManager`: four producer threads, four consumer threads and a queue capacity of 10,000. Both entry points start the pipeline with two producer threads, two consumer threads and a queue capacity of 5,000 (`Main` and the REST ingestion endpoint pass these values).

## 1. System Architecture

```mermaid
graph TD
    subgraph "Input Layer"
        A[CSV Files] -->|Read by| B[CsvProducer Threads]
    end

    subgraph "Producer Layer"
        B -->|Parse CSV| C[DataParser]
        C -->|ParticleEvent| D[BlockingQueue<br/>10,000 capacity]
    end

    subgraph "Consumer Layer"
        D -->|Take Event| E[EventConsumer Threads]
        E -->|Filter| F{Energy > 50?}
        F -->|Yes| G[Batch Buffer]
        F -->|No| H[Discard]
    end

    subgraph "Output Layer"
        G -->|1000 events| I[Process Batch]
        I -->|insertBatch| J[DatabaseManager]
        J --> K[PostgreSQL]
        J -->|Batch stats| L[Log Statistics]
    end

    subgraph "Shutdown"
        K[PoisonPill] -->|Signal| E
        L[Atomic Flag] -->|Set| E
    end

    style D fill:#ffecb3
    style E fill:#ffecb3
    style B fill:#ffecb3
    style K fill:#ffcdd2
    style L fill:#ffcdd2
```

## 2. Class Hierarchy

```
LHC Event Processor
│
├── model/                          Events that flow through the pipeline
│   ├── ParticleEvent               Immutable event (POJO)
│   └── ParticleType                ELECTRON, MUON, PROTON (enum)
│
├── ingestion/                      The processing pipeline
│   ├── PipelineManager             Orchestrates the pipeline; command-line entry point
│   ├── CsvProducer                 Reads one CSV file and fills the queue
│   ├── EventConsumer               Filters events above 50 GeV and batches inserts
│   ├── DataParser                  Parser interface
│   ├── CsvParser                   CSV implementation of DataParser
│   ├── PoisonPill                  Graceful shutdown signal
│   └── ParseException              Thrown for malformed CSV lines
│
├── database/                       Persistence
│   └── DatabaseManager             HikariCP pool, schema, batch inserts, queries, statistics
│
├── api/                            Spring Boot REST application
│   ├── Application                 Spring Boot entry point
│   ├── HomeController              GET /api
│   ├── EventController             GET /api/events/high-energy, GET /api/events/statistics
│   ├── SystemController            GET /api/system/status, POST /api/system/ingestion
│   ├── IngestionService            Starts one ingestion pipeline at a time in the background
│   ├── SystemMonitor               Builds the system status from the live pipeline statistics
│   ├── SystemStatus                Immutable status DTO
│   ├── IngestionValidationException      400 - invalid file name or thread count
│   ├── IngestionFileNotFoundException     404 - file missing in the ingestion directory
│   ├── IngestionAlreadyRunningException  409 - an ingestion is already running
│   └── config/
│       ├── DatabaseConfig          Creates the DatabaseManager bean from spring.datasource.*
│       └── OpenApiConfig           OpenAPI/Swagger metadata
│
└── Main                            Generates test data and runs the pipeline from the command line
```

## 3. Producer-Consumer Flow

```
┌──────────────────────────────────────────────────────────────┐
│                    Production Phase                          │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  ┌──────────────┐      ┌──────────────┐                     │
│  │ CsvProducer  │─────▶│ BlockingQueue │                     │
│  │   Thread 1   │      │              │                     │
│  └──────────────┘      │   [Event]    │                     │
│                        │   [Event]    │                     │
│  ┌──────────────┐      │   [Event]    │                     │
│  │ CsvProducer  │─────▶│   [Event]    │◀─── BLOCKS WHEN   │
│  │   Thread 2   │      │   [Event]    │     FULL           │
│  └──────────────┘      │   [Event]    │                     │
│                        └──────┬───────┘                     │
│                               │                             │
└───────────────────────────────┼───────────────────────────────┘
                                │
                                ▼
┌──────────────────────────────────────────────────────────────┐
│                    Consumption Phase                         │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  ┌──────────────┐      ┌──────────────┐                     │
│  │ EventConsumer│◀─────│ BlockingQueue │                     │
│  │   Thread 1   │      │              │                     │
│  └──────────────┘      │   [Event]    │◀─── BLOCKS WHEN   │
│                        │   [Event]    │     EMPTY          │
│  ┌──────────────┐      │   [Event]    │                     │
│  │ EventConsumer│◀─────│   [Event]    │                     │
│  │   Thread 2   │      │   [Event]    │                     │
│  └──────────────┘      └──────────────┘                     │
│         │                                                   │
│         ▼                                                   │
│  ┌─────────────────────────────────┐                      │
│  │  Filter: Energy > 50 GeV?        │                      │
│  │  YES → Add to batch (1000)       │                      │
│  │  NO  → Discard                   │                      │
│  └─────────────────────────────────┘                      │
│                                                              │
└──────────────────────────────────────────────────────────────┘
```

## 4. Graceful Shutdown Sequence

```
┌──────────────────────────────────────────────────────────────┐
│                   Normal Operation                           │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  Producers ───▶ Queue ───▶ Consumers ───▶ Processing         │
│                                                              │
└──────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌──────────────────────────────────────────────────────────────┐
│                   File Reading Complete                        │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  1. Producer threads finish reading                          │
│  2. ProducerPool.shutdown() called                           │
│  3. ProducerPool.awaitTermination() blocks until done        │
│                                                              │
└──────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌──────────────────────────────────────────────────────────────┐
│                   Poison Pill Injection                        │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  Only when no thread failed:                                 │
│                                                              │
│  Set termination flag:                                       │
│    poisonPill.signalTermination()                            │
│                                                              │
│  For each consumer:                                          │
│    queue.offer(poisonPill, 1, SECONDS)                       │
│                                                              │
└──────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌──────────────────────────────────────────────────────────────┐
│                   Consumer Shutdown                           │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  Consumer loop:                                              │
│    while (!interrupted) {                                    │
│      event = queue.poll(1, SEC)                              │
│      if (event == null && shouldTerminate()) break;         │
│      if (isPoisonPill(event)) break;                         │
│      process(event)                                          │
│    }                                                         │
│                                                              │
│  Finally:                                                    │
│    flush remaining batch                                     │
│    log statistics                                            │
│                                                              │
└──────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌──────────────────────────────────────────────────────────────┐
│                   Final Shutdown                             │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  1. ConsumerPool.shutdown() called                           │
│  2. ConsumerPool.awaitTermination() blocks until done        │
│  3. PipelineManager reports final statistics                 │
│  4. The run returns true; the command line exits with code 0 │
│  5. A DatabaseManager created by the pipeline is shut down,  │
│     a manager that was passed in stays open                  │
│                                                              │
└──────────────────────────────────────────────────────────────┘
```

## 5. Thread Pool Configuration

```
┌──────────────────────────────────────────────────────────────┐
│                    Producer Pool                              │
├──────────────────────────────────────────────────────────────┤
│  Threads: 4 (default)                                         │
│  Task: Read CSV files and parse events                       │
│  Type: I/O-bound                                              │
│  Strategy: Fixed thread pool                                  │
│                                                              │
│  ┌────────┐  ┌────────┐  ┌────────┐  ┌────────┐             │
│  │ P-Thread│  │ P-Thread│  │ P-Thread│  │ P-Thread│            │
│  │   #1   │  │   #2   │  │   #3   │  │   #4   │            │
│  └────────┘  └────────┘  └────────┘  └────────┘            │
│      │           │           │           │                    │
│      └───────────┴───────────┴───────────┘                    │
│                          │                                    │
│                          ▼                                    │
│                    BlockingQueue                              │
└──────────────────────────────────────────────────────────────┘

┌──────────────────────────────────────────────────────────────┐
│                    Consumer Pool                              │
├──────────────────────────────────────────────────────────────┤
│  Threads: 4 (default)                                         │
│  Task: Filter and batch process events                       │
│  Type: CPU-bound + I/O (statistics)                         │
│  Strategy: Fixed thread pool                                  │
│                                                              │
│                    BlockingQueue                              │
│                          │                                    │
│      ┌───────────┬───────┴───────┬───────────┐              │
│      │           │               │           │              │
│  ┌───▼───┐   ┌───▼───┐       ┌───▼───┐   ┌───▼───┐         │
│  │C-Thread│   │C-Thread│       │C-Thread│   │C-Thread│        │
│  │  #1   │   │  #2   │       │  #3   │   │  #4   │         │
│  └───────┘   └───────┘       └───────┘   └───────┘         │
└──────────────────────────────────────────────────────────────┘
```

## 6. Data Flow

```
CSV File Line:
"550e8400-e29b-41d4-a716-446655440000,2024-01-15T10:30:00Z,125.50,MUON,true"

│
├─▶ CsvProducer.readLine()
│   └─▶ "550e8400-e29b-41d4-a716-446655440000,2024-01-15T10:30:00Z,125.50,MUON,true"
│
├─▶ CsvParser.parse(line)
│   ├─▶ eventId: UUID.fromString(...)
│   ├─▶ timestamp: Instant.parse(...)
│   ├─▶ energyGev: Double.parseDouble(...) → 125.50
│   ├─▶ particleType: ParticleType.MUON
│   └─▶ detectedAtTracker: true
│
├─▶ ParticleEvent object
│   ├─▶ eventId = 550e8400-e29b-41d4-a716-446655440000
│   ├─▶ timestamp = 2024-01-15T10:30:00Z
│   ├─▶ energyGev = 125.50
│   ├─▶ particleType = MUON
│   └─▶ detectedAtTracker = true
│
├─▶ BlockingQueue.offer(event, 1, SECONDS)
│   └─▶ If queue full: retry with put(event) until space is available
│
├─▶ EventConsumer.poll(1, SECONDS)
│   └─▶ If queue empty and producers not done: wait and retry
│
├─▶ Energy Filter: 125.50 > 50.0 → TRUE
│   └─▶ Add to batch buffer
│
├─▶ Batch Size Check: 1000 events reached?
│   ├─▶ YES → processBatch()
│   │   ├─▶ Calculate avg energy
│   │   ├─▶ Calculate max energy
│   │   └─▶ Log statistics
│   └─▶ NO → continue accumulating
│
└─▶ Statistics Updated
    ├─▶ eventCounter++ (producer, per event read)
    ├─▶ totalConsumed++ (consumer, per event taken)
    └─▶ highEnergyCounter += batch size (consumer, after the batch is stored)
```

## 7. Memory Layout

```
┌──────────────────────────────────────────────────────────────┐
│                    JVM Heap                                   │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  ┌──────────────────────────────────────────────────────┐  │
│  │  BlockingQueue (10,000 events)                       │  │
│  │  ~1MB (10,000 × 100 bytes/event)                     │  │
│  └──────────────────────────────────────────────────────┘  │
│                                                              │
│  ┌────────────┐  ┌────────────┐  ┌────────────┐          │
│  │Consumer #1 │  │Consumer #2 │  │Consumer #N │          │
│  │Batch Buffer│  │Batch Buffer│  │Batch Buffer│          │
│  │  ~100KB    │  │  ~100KB    │  │  ~100KB    │          │
│  │  (1000 ev) │  │  (1000 ev) │  │  (1000 ev) │          │
│  └────────────┘  └────────────┘  └────────────┘          │
│                                                              │
│  ┌────────────┐  ┌────────────┐  ┌────────────┐          │
│  │Producer #1 │  │Producer #2 │  │Producer #N │          │
│  │Read Buffer │  │Read Buffer │  │Read Buffer │          │
│  │  ~64KB     │  │  ~64KB     │  │  ~64KB     │          │
│  └────────────┘  └────────────┘  └────────────┘          │
│                                                              │
│  Total: ~2-3MB for core data structures                     │
│  + JVM overhead, metadata, stacks                           │
│  Recommended: -Xmx2g                                        │
│                                                              │
└──────────────────────────────────────────────────────────────┘
```

## 8. Thread State Transitions

```
                    ┌──────────┐
                    │  NEW     │
                    └─────┬────┘
                          │ start()
                    ┌─────▼────┐
                    │  RUNNABLE│ ◀─── CPU
                    └─────┬────┘
                          │
          ┌───────────────┼───────────────┐
          │               │               │
    ┌─────▼─────┐   ┌─────▼─────┐   ┌─────▼─────┐
    │  BLOCKED  │   │ WAITING   │   │TIMED_WAIT │
    │(acquire   │   │(await)    │   │(sleep,    │
    │ monitor)  │   │           │   │ wait,     │
    └───────────┘   └───────────┘   │ poll)     │
          │               │       └───────────┘
          │               │               │
          └───────────────┴───────────────┘
                          │
                    ┌─────▼─────┐
                    │ TERMINATED│
                    └───────────┘

Examples:
- Producer: NEW → RUNNABLE → (queue.offer, TIMED_WAIT when full) → RUNNABLE → TERMINATED
- Consumer: NEW → RUNNABLE → (queue.poll) TIMED_WAIT → RUNNABLE → TERMINATED
- Shutdown: any state → interrupt flag set → TERMINATED
```

## 9. Error Handling Flow

```
┌──────────────────────────────────────────────────────────────┐
│                   Producer Error Handling                    │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  Read Line ──▶ Parse ──▶ Success?                            │
│                           │                                   │
│              ┌────────────┴────────────┐                      │
│              │                         │                      │
│             YES                       NO                     │
│              │                         │                      │
│              ▼                         ▼                      │
│         Put to Queue          Log WARNING                   │
│              │                   Continue                    │
│              │                         │                      │
│              ▼                         ▼                      │
│         (Blocking)         Next Line (Skip)                  │
│                                                              │
└──────────────────────────────────────────────────────────────┘

┌──────────────────────────────────────────────────────────────┐
│                   Consumer Error Handling                    │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  Take Event ──▶ Poison Pill? ──▶ YES → Exit Gracefully      │
│                           │                                   │
│                          NO                                  │
│                           │                                   │
│                           ▼                                   │
│                   Filter Energy                               │
│                           │                                   │
│              ┌────────────┴────────────┐                      │
│              │                         │                      │
│            > 50                    <= 50                     │
│              │                         │                      │
│              ▼                         ▼                      │
│        Add to Batch              Discard                     │
│              │                                                   │
│              ▼                                                   │
│        Batch Full? ──▶ YES → Process Batch                      │
│                           │                                    │
│                          NO                                   │
│                           │                                    │
│                           ▼                                    │
│                    Continue Loop                               │
│                                                              │
└──────────────────────────────────────────────────────────────┘
```

## 10. Performance Metrics Collection

```
┌──────────────────────────────────────────────────────────────┐
│                   Metrics Tracked                            │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│  AtomicLong eventCounter                                     │
│    - Total events produced                                    │
│    - Updated by each producer                                │
│    - Used for throughput calculation                         │
│                                                              │
│  AtomicLong highEnergyCounter                                 │
│    - High-energy events filtered                              │
│    - Updated by each consumer                                 │
│    - Used for statistics reporting                           │
│                                                              │
│  AtomicLong totalConsumed                                    │
│    - Total events consumed                                   │
│    - Updated by each consumer                                 │
│    - Used for validation (should equal eventCounter)         │
│                                                              │
│  BlockingQueue.size()                                        │
│    - Current queue size                                      │
│    - Monitored for backpressure                               │
│    - Logged at progress intervals                             │
│                                                              │
│  System.currentTimeMillis()                                   │
│    - Elapsed time measurement                                │
│    - Used for throughput calculation                         │
│    - Performance benchmarking                                │
│                                                              │
└──────────────────────────────────────────────────────────────┘

Throughput Calculation:
  eventsPerSecond = (eventCounter.get() * 1000.0) / elapsedMillis

High-Energy Ratio:
  percentage = (highEnergyCounter.get() * 100.0) / eventCounter.get()
```

## 11. REST Layer and Ingestion Flow

```mermaid
graph TD
    C[Client] -->|GET /api| H[HomeController]
    C -->|GET /api/events/high-energy| EC[EventController]
    C -->|GET /api/events/statistics| EC
    C -->|GET /api/system/status| SC[SystemController]
    C -->|POST /api/system/ingestion| SC
    SC -->|startIngestion| IS[IngestionService]
    IS -->|validate file name and thread counts| V{Request valid?}
    V -->|No| E400[400 Bad Request]
    V -->|File missing| E404[404 Not Found]
    V -->|Ingestion already running| E409[409 Conflict]
    V -->|Yes| BG[Background worker thread]
    BG --> PM[PipelineManager.start]
    PM -->|stores events above 50 GeV| DB[DatabaseManager bean]
    SM[SystemMonitor] -->|builds SystemStatus| SC
    PM -->|LiveStatistics while running| SM
    SC -->|202 Accepted + SystemStatus| C
```

- The CSV file must be a plain file name inside the ingestion directory configured with `app.ingestion.directory` (default `data`). Names with path separators, `..`, absolute paths or a drive prefix are rejected with **400**.
- `producers` and `consumers` default to 2 each and must be between 1 and 32.
- `IngestionService` accepts only one ingestion at a time; a request while a pipeline runs gets **409**.
- The pipeline runs on a background worker thread inside the REST application, so `GET /api/system/status` reports `PROCESSING` while it runs. The endpoint answers **202** with the system status, and error responses have an empty body.
- A pipeline started from the command line is a separate process and is not reported by the status endpoint.
- `SystemMonitor` builds the status with the availability check first: `DatabaseManager.isDatabaseAvailable()` (`SELECT 1`) decides `databaseStatus`, and the statistics query runs only when the database answers. While the database does not answer, the status is therefore built without a statistics query: it reports `databaseStatus` `DOWN` and `processedCount` `0`, because the number of stored events cannot be read. The availability check waits for a pool connection for at most the connection timeout of 5,000 ms (set in `DatabaseManager.initializeConnectionPool`), which bounds how long a status request can take during a database outage. `status` is `PROCESSING` while a pipeline runs in the application and `IDLE` otherwise, from `PipelineManager.getLiveStatistics()`; when idle and the database answers, `processedCount` is the number of events in the database.

## 12. Entry Points and Tests

| Entry point | Database manager | Exit behaviour |
|-------------|------------------|----------------|
| REST API (`Application`) | Spring bean created by `DatabaseConfig` from `spring.datasource.url`, `spring.datasource.username`, `spring.datasource.password`; the pool is closed when the application shuts down | Ingestion endpoint answers 202, 400, 404, 409; errors have an empty body |
| Command line (`Main`, `PipelineManager.main`) | `DatabaseManager.getInstance()` reads `JDBC_URL`, `JDBC_USER`, `JDBC_PASSWORD` (defaults: `jdbc:postgresql://localhost:5432/lhc_events`, `postgres`, `password`); a manager created by the pipeline is shut down after the run | Exit code 0 when every event that was read was processed, exit code 1 for a failed run, a missing file or a failure |

Each `DatabaseManager` instance owns one HikariCP connection pool.

Log messages of a run: a producer that is interrupted logs "stopped early" with the number of events it read, and `PipelineManager.start` returns true only when no thread failed and every event that was read was also processed.

Tests run with `mvn test`:
- `api/EventControllerTest` - query and status endpoints
- `api/HomeControllerTest` - API index endpoint
- `api/IngestionServiceTest` - ingestion endpoint, status codes and status transitions
- `api/UnreachableDatabaseTest` - the endpoints while the database does not answer
- `ingestion/PipelineManagerTest` - pipeline runs, failure handling, command-line exit codes and log messages

Benchmarks: `BenchmarkTest` runs with `mvn -Pbenchmark test` and writes `benchmark_results.txt` into the project root; it is not part of `mvn test`.
