# LHC Event Processor

![CI/CD Pipeline](https://github.com/HussamHaroon/LHC-Event-Processor/actions/workflows/ci-cd.yml/badge.svg)
![CodeQL](https://github.com/HussamHaroon/LHC-Event-Processor/actions/workflows/codeql.yml/badge.svg)
![Java](https://img.shields.io/badge/Java-17-orange)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-15-blue)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-green)
![Maven](https://img.shields.io/badge/Maven-3.8-red)
![License](https://img.shields.io/badge/License-MIT-yellow)

> High-Throughput Multi-Threaded Particle Data Ingestion System

---

## Table of Contents

- [Project Overview](#project-overview)
- [Architecture](#architecture)
- [Key Features](#key-features)
- [Tech Stack](#tech-stack)
- [Quick Start](#quick-start)
- [Performance Benchmarks](#performance-benchmarks)
- [CI/CD Pipeline](#cicd-pipeline)
- [Design Patterns](#design-patterns)
- [Engineering Decisions](#engineering-decisions)
- [Project Structure](#project-structure)
- [API Documentation](#api-documentation)
- [Configuration](#configuration)
- [Testing](#testing)
- [Docker Deployment](#docker-deployment)
- [Contributing](#contributing)
- [License](#license)
- [Author](#author)

---

## Project Overview

The LHC Event Processor is a high-throughput, multi-threaded system designed to ingest and process massive volumes of particle collision data from Large Hadron Collider (LHC) detectors. The system simulates the real-world challenge of processing CSV files containing millions of particle events, filtering for high-energy collisions (potential Higgs Boson candidates), and storing them in a PostgreSQL database for scientific analysis.

This project demonstrates professional-grade software engineering concepts including concurrent programming using Java's `java.util.concurrent` framework, producer-consumer patterns, streaming I/O for memory efficiency, batch database operations, and REST API development with Spring Boot. The architecture is specifically designed to handle the scale and complexity of particle physics data processing, where millions of events must be processed in real-time with strict memory and performance constraints.

The system processes a file of 500,000 events in 10.6 to 16.7 seconds on the test machine (see [Performance Benchmarks](#performance-benchmarks)) while keeping its memory footprint low through bounded queues and streaming data processing. This throughput makes it suitable for integration with real CERN detector systems, where data ingestion speed and reliability are critical for physics research.

---

## Architecture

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
        I -->|DatabaseManager| J[PostgreSQL]
    end

    subgraph "REST API"
        J -->|Query| K[EventController]
        J -->|Statistics| L[EventController]
        M[SystemMonitor] -->|Metrics| N[SystemController]
    end

    style D fill:#ffecb3
    style E fill:#ffecb3
    style B fill:#ffecb3
```

**Architecture Highlights:**
- **Input Layer:** File-based CSV ingestion with streaming I/O
- **Producer Layer:** Multi-threaded file parsing with configurable thread pools
- **Buffer Layer:** Bounded `ArrayBlockingQueue` for backpressure management
- **Consumer Layer:** Energy filtering and batch processing
- **Output Layer:** PostgreSQL with optimized indexes and batch inserts
- **API Layer:** Spring Boot REST endpoints for data queries and monitoring

---

## Key Features

- ⚡ **Multi-threaded Producer-Consumer Pattern** - Decouples file I/O from data processing using thread-safe queues
- 📊 **Batch Database Operations** - Events are written in batches of 1,000 within one transaction
- 🔍 **High-Energy Event Filtering** - Real-time filtering for potential Higgs Boson candidates (> 50 GeV)
- 🌐 **REST API** - Query high-energy events, statistics, and system status via HTTP
- 📈 **Real-time Performance Monitoring** - Track throughput, memory usage, and queue utilization
- 🔄 **Backpressure Management** - Bounded queue prevents OutOfMemoryError
- 🛡️ **Graceful Shutdown** - Poison pill pattern ensures all events are processed
- 💾 **Streaming I/O** - Process multi-GB files with minimal memory footprint
- 🧪 **Comprehensive Benchmarking** - 5 test scenarios validating performance at scale

---

## Tech Stack

| Component | Technology | Version | Purpose |
|-----------|-----------|---------|---------|
| **Language** | Java | 17 | Core development platform with modern features |
| **Build Tool** | Maven | 3.8+ | Dependency management and build automation |
| **Framework** | Spring Boot | 4.2.0 | REST API and application framework |
| **Database** | PostgreSQL | 15 | High-performance relational database |
| **JDBC Driver** | PostgreSQL JDBC | 42.7.14 | Database connectivity |
| **Connection Pool** | HikariCP | 7.1.0 | High-performance connection pooling |
| **Testing** | JUnit Jupiter | 6.1.3 | Unit and integration testing |
| **Container** | Docker | Latest | Containerization and deployment |
| **API Docs** | SpringDoc OpenAPI | 3.3.0 | Interactive API documentation |

---

## Quick Start

### Prerequisites

- Java 17 or higher
- Maven 3.8+
- Docker (for PostgreSQL)
- Git

### 1. Clone and Setup

```bash
# Clone the repository
git clone https://github.com/HussamHaroon/LHC-Event-Processor.git
cd LHC-Event-Processor
```

### 2. Start PostgreSQL Database

```bash
# Start PostgreSQL using Docker Compose
docker-compose up -d

# Verify database is running
docker-compose ps

# Check logs
docker-compose logs postgres
```

The database will be available at `localhost:5432` with:
- Database: `lhc_events`
- Username: `postgres`
- Password: `password`

### 3. Build the Project

```bash
# Build with Maven
mvn clean package

# Run tests
mvn test

# Generate test coverage report
mvn jacoco:report
```

### 4. Run the Processing Pipeline

```bash
# Generate 10,000 test events and run pipeline
mvn exec:java -Dexec.mainClass="com.hussam.lhc.Main" -Dexec.args="--generate 10000"

# Generate 100,000 test events
mvn exec:java -Dexec.mainClass="com.hussam.lhc.Main" -Dexec.args="--generate 100000"

# Generate 1,000,000 test events (performance test)
mvn exec:java -Dexec.mainClass="com.hussam.lhc.Main" -Dexec.args="--generate 1000000"

# Process existing CSV files from the command line
mvn exec:java -Dexec.mainClass="com.hussam.lhc.ingestion.PipelineManager" -Dexec.args="data/your_events.csv"
```

### 5. Start the REST API

```bash
# Start Spring Boot application
mvn spring-boot:run
```

The API will be available at `http://localhost:8080`

### 6. Query the API

```bash
# Get API information
curl http://localhost:8080/api

# Get top 10 high-energy events
curl http://localhost:8080/api/events/high-energy

# Get top 5 high-energy events with energy >= 100 GeV
curl "http://localhost:8080/api/events/high-energy?limit=5&minEnergy=100.0"

# Get database statistics
curl http://localhost:8080/api/events/statistics

# Get system status
curl http://localhost:8080/api/system/status

# Start an ingestion pipeline for a CSV file in the ingestion directory (default: data/)
curl -X POST "http://localhost:8080/api/system/ingestion?file=test_events.csv"

# Start an ingestion pipeline with custom thread counts (accepted range 1-32)
curl -X POST "http://localhost:8080/api/system/ingestion?file=test_events.csv&producers=4&consumers=4"
```

Only one ingestion runs at a time. The endpoint answers **202 Accepted** with the system status, **400 Bad Request** for an invalid request, **404 Not Found** when the file is missing and **409 Conflict** when an ingestion is already running.

---

## Performance Benchmarks

All numbers in this section come from runs on one laptop (see [docs/BENCHMARK_REPORT.md](docs/BENCHMARK_REPORT.md) for the machine, the exact commands and the limits of the measurement). The command-line numbers come from runs that generate a CSV file and process it into PostgreSQL, the benchmark suite numbers come from `mvn -Pbenchmark test`, and the REST request times were measured with `curl` against the running application. Everything was measured on one laptop, so the numbers depend on its hardware.

### Database Query Performance

Measured request times of the REST API. The `particle_events` table held 300,957 rows, the application ran from the built jar on Temurin 17.0.21.1 with PostgreSQL 15.20 in Docker, and each endpoint was requested ten times with curl 8.16.0 on the same machine. The times are the full HTTP round trip including the JSON body.

| Endpoint | Minimum | Median | Maximum |
|----------|---------|--------|---------|
| `GET /api/events/high-energy?limit=10` | 8.67 ms | 9.84 ms | 25.00 ms |
| `GET /api/events/statistics` | 40.00 ms | 51.78 ms | 60.89 ms |
| `GET /api/system/status` | 40.59 ms | 44.80 ms | 70.20 ms |

### Command-Line Runs

Each command-line run generates a CSV file with 500,000 events and processes it into PostgreSQL in a fresh JVM. The wall clock of such a run therefore includes writing the CSV file and starting the JVM; the pipeline's own processing time comes from its "Pipeline completed successfully in N ms" log line. Every run exited with code 0, the database held exactly as many rows as the CSV had above 50 GeV, and the event id sets of CSV and database were identical.

| JDK | Wall clock (ms), min / median / max | Events per second, min / median / max | Pipeline time (ms), min / median / max |
|-----|-------------------------------------|---------------------------------------|----------------------------------------|
| Temurin 17.0.21.1 (6 runs) | 12,169 / 13,537 / 14,964 | 33,413.52 / 37,047.09 / 41,088.01 | 8,449 / 9,846 / 11,023 |
| Oracle JDK 25 (build 25+37) (6 runs) | 10,643 / 12,918 / 16,685 | 29,967.03 / 38,707.43 / 46,979.23 | 7,948 / 9,942 / 12,370 |

The spread between the six runs of one JDK is larger than the difference between the two JDKs.

### Benchmark Suite

`mvn -Pbenchmark test` runs the benchmark scenarios and writes `benchmark_results.txt` into the project root. The suite stores the processed events into an in-memory list, so it measures reading, parsing and the queue hand-off, but not PostgreSQL. Its scenarios differ in thread count, event count and queue size at the same time, and the first scenario runs in a JVM that has not warmed up, so the "Speedup" line of the suite is not a measurement of how the pipeline scales with the number of threads.

| Scenario | Events | Threads | Queue capacity | Time (s) | Events per second |
|----------|--------|---------|----------------|----------|-------------------|
| Baseline (1x1) | 10,000 | 1x1 | 5,000 | 0.43 | 23,518 |
| Multi-threaded (2x2) | 50,000 | 2x2 | 10,000 | 0.89 | 55,875 |
| Multi-threaded (4x4) | 100,000 | 4x4 | 20,000 | 0.49 | 204,329 |
| In-Memory Storage | 100,000 | 4x4 | 20,000 | 1.06 | 94,692 |
| End-to-End Pipeline | 1,000,000 | 4x4 | 20,000 | 3.38 | 295,627 |

The suite's own summary of this run reports `Speedup: 12.57x`; read it together with the explanation above.

---

## 🚀 CI/CD Pipeline

This project uses GitHub Actions for continuous integration and deployment:

### Continuous Integration (CI)

The CI pipeline runs on every push and pull request to `main` and `develop`:

- ✅ **Automated Build & Compilation**: Maven compiles and packages the application
- ✅ **Unit Tests**: The test suite runs against in-memory databases (H2), so no database service is required
- ✅ **Test Coverage Reporting**: JaCoCo generates a coverage report that is uploaded to Codecov
- ✅ **Code Quality Checks**:
  - Checkstyle with Google Java Style guidelines (informational: findings do not fail the build)
  - SpotBugs for static bug detection (fails the build on findings); `spotbugs-excludes.xml` at the project root names the bug patterns that describe the intended design of specific classes, so the same pattern is still reported everywhere else
  - Reports uploaded as build artifacts
- ✅ **CodeQL Security Scanning**:
  - Runs on pushes and PRs to `main` and on a weekly schedule
  - GitHub disables workflows after a period of repository inactivity; if the CodeQL workflow shows as disabled, enable it once from the **Actions** tab on GitHub
- ✅ **Performance Benchmarks**:
  - Runs on `main` branch pushes, manual trigger available via `workflow_dispatch`
  - Runs `mvn -B -Pbenchmark test`; throughput depends on the runner hardware, so results are informational
  - Results are uploaded as artifacts

### Continuous Deployment (CD)

The CD pipeline publishes Docker images:

- 🐳 **Docker Image Builds**:
  - Triggers on version tags (`v*.*.*`), on published releases, and on manual dispatch
  - Pushes to GitHub Container Registry (ghcr.io)
  - Tags: semantic version, major.minor, major, and `latest` for version tags; a manual run tags the image with the branch name
  - Uses the GitHub Actions cache for layer caching

### Dependency Management

- 🤖 **Dependabot**: Automated dependency updates
  - Weekly checks for Maven dependencies
  - Weekly checks for GitHub Actions
  - Auto-creates PRs with changelog
  - Labeled for easy review

### Workflows Overview

| Workflow | Trigger | Purpose |
|----------|---------|---------|
| CI/CD Pipeline | Push/PR | Build, test, coverage |
| CodeQL Security Scan | Push/PR/Weekly | Security vulnerability detection |
| CD Pipeline | Version tags, releases, manual | Docker image builds pushed to ghcr.io |
| Performance Benchmarks | Push/Manual | Performance testing |
| Dependabot | Weekly schedule | Dependency updates |

### Status Badges

Workflow status is shown via badges at the top of this README:
- CI/CD Pipeline status
- CodeQL security scan status

---

## Design Patterns

### 1. Producer-Consumer Pattern

Decouples file reading (producers) from event processing (consumers) using a thread-safe `BlockingQueue`. This allows independent scaling of I/O-bound and CPU-bound operations.

**Implementation:** `CsvProducer` reads files and puts events into queue; `EventConsumer` takes events and processes them.

**Benefits:**
- Parallel I/O and processing
- Backpressure management through bounded queue
- Resilience to producer/consumer rate mismatches

### 2. Singleton Pattern

One `DatabaseManager` instance serves each application, and every instance owns one HikariCP connection pool.

**Implementation:** `DatabaseManager` is a plain class with a public constructor `(jdbcUrl, jdbcUser, jdbcPassword)`. In the REST application it is created once as a Spring bean by `DatabaseConfig` from the `spring.datasource.*` properties, and its pool is shut down when the application shuts down. The command-line tool calls the static `DatabaseManager.getInstance()`, which reads the `JDBC_URL`, `JDBC_USER` and `JDBC_PASSWORD` environment variables (defaults: `jdbc:postgresql://localhost:5432/lhc_events`, `postgres`, `password`) and returns a new instance whose pool the caller closes after the run.

**Benefits:**
- One HikariCP connection pool shared across consumer threads
- Connection settings come from environment variables when running outside Spring
- The pool lifecycle follows the application context in the REST application

### 3. Factory Pattern

Abstracts parser implementation, enabling easy extension from CSV to JSON or XML formats.

**Implementation:** `DataParser` interface with `CsvParser` as concrete implementation.

**Benefits:**
- Open/Closed Principle (open for extension, closed for modification)
- Easy to add new file formats
- Polymorphic parser selection

### 4. Immutable Objects

All domain model fields are final, ensuring thread-safety without synchronization overhead.

**Implementation:** `ParticleEvent` is immutable with final fields and builder-style construction.

**Benefits:**
- Thread-safe by design
- No synchronization needed for shared access
- Predictable object state

### 5. Batch Processing

Accumulates events in memory before writing to database in batches, dramatically reducing transaction overhead.

**Implementation:** `EventConsumer` accumulates 1,000 events before calling `DatabaseManager.insertBatch()`.

**Benefits:**
- One commit and one round trip per batch instead of one per event
- Reduced database round-trips
- Lower transaction overhead

### 6. Poison Pill Pattern

Graceful shutdown mechanism using special marker objects to signal termination to consumer threads.

**Implementation:** `PoisonPill` objects enqueued for each consumer with termination flag.

**Benefits:**
- All events processed before shutdown
- Clean application exit
- Zero data loss

---

## Engineering Decisions

### Decision 1: Bounded Queue with Backpressure

**Challenge:** Loading entire CSV files into memory caused `OutOfMemoryError` for large datasets.

**Solution:** Implemented `ArrayBlockingQueue` as the hand-off between producers and consumers. The class default capacity is 10,000 events, and both entry points (the command line and the REST ingestion endpoint) start the pipeline with a capacity of 5,000. Producers block when the queue is full, automatically throttling based on consumer speed.

**Impact:** Prevents OOM errors and enables streaming I/O, because the amount of data held in flight is capped by the queue capacity.

**Trade-offs:**
- Fixed memory overhead for the queue
- Potential for producer blocking (mitigated by multiple producer threads)
- Requires careful queue capacity tuning

### Decision 2: Batch Database Inserts

**Challenge:** One transaction and one round trip per event limits the throughput of high-volume processing.

**Solution:** Implemented batch inserts with 1,000 events per batch and disabled auto-commit. Using `PreparedStatement.addBatch()` and `executeBatch()`.

**Impact:** One commit per batch of 1,000 events instead of one per event, which means fewer transactions and fewer network round-trips.

**Trade-offs:**
- Larger batch rollback risk (mitigated with validation)
- Requires transaction management
- Batch size requires tuning

### Decision 3: Streaming I/O for File Reading

**Challenge:** Reading entire file into memory was inefficient and memory-intensive.

**Solution:** Used `BufferedReader.readLine()` to process files line-by-line without loading entire file into memory.

**Impact:** Memory usage stays the same regardless of file size, so files of several gigabytes can be processed with a small heap.

**Trade-offs:**
- Slightly slower than memory-mapped I/O for small files
- Requires careful exception handling
- Cannot use random access patterns

### Decision 4: Poison Pill for Graceful Shutdown

**Challenge:** Hard shutdown could lose queued events and cause incomplete data.

**Solution:** Dual-mechanism shutdown using (1) Poison pill events placed in queue for each consumer, and (2) Atomic termination flag checked when queue is empty.

**Impact:** All events are processed before shutdown, data integrity maintained, clean application exit.

**Trade-offs:**
- Slight code complexity
- Requires coordination of multiple shutdown signals
- Tests needed to verify no data loss

### Decision 5: ArrayBlockingQueue over LinkedBlockingQueue

**Challenge:** Choosing the right concurrent queue implementation for producer-consumer pattern.

**Solution:** Selected `ArrayBlockingQueue` (fixed capacity, array-backed) over `LinkedBlockingQueue` (unbounded, linked list).

**Impact:** Predictable memory usage, better cache locality, faster access for bounded queue use case. The capacities in use are small and fixed: the class default is 10,000 events, and both entry points start the pipeline with 5,000.

**Trade-offs:**
- Fixed capacity (requires tuning)
- Slower under very high contention
- Cannot resize after creation

---

## Project Structure

```
LHC-Event-Processor/
│
├── data/                                          # CSV data files (ingestion directory)
├── src/
│   ├── main/
│   │   ├── java/com/hussam/lhc/
│   │   │   ├── api/
│   │   │   │   ├── Application.java           # Spring Boot entry point
│   │   │   │   ├── config/
│   │   │   │   │   ├── DatabaseConfig.java     # DatabaseManager Spring bean
│   │   │   │   │   └── OpenApiConfig.java      # OpenAPI/Swagger config
│   │   │   │   ├── EventController.java        # Events query endpoints
│   │   │   │   ├── HomeController.java         # Home page
│   │   │   │   ├── IngestionService.java       # Starts pipelines for the REST API
│   │   │   │   ├── IngestionValidationException.java    # Invalid ingestion request
│   │   │   │   ├── IngestionFileNotFoundException.java   # Missing ingestion file
│   │   │   │   ├── IngestionAlreadyRunningException.java # Ingestion already running
│   │   │   │   ├── SystemController.java       # System monitoring and ingestion endpoints
│   │   │   │   ├── SystemMonitor.java          # Metrics tracking service
│   │   │   │   └── SystemStatus.java           # System status DTO
│   │   │   ├── database/
│   │   │   │   └── DatabaseManager.java        # JDBC connection & batch inserts
│   │   │   ├── ingestion/
│   │   │   │   ├── PipelineManager.java        # Orchestrates entire pipeline
│   │   │   │   ├── CsvProducer.java            # File reader threads
│   │   │   │   ├── EventConsumer.java           # Event processor threads
│   │   │   │   ├── DataParser.java             # Parser interface
│   │   │   │   ├── CsvParser.java              # CSV parser implementation
│   │   │   │   ├── PoisonPill.java              # Graceful shutdown signal
│   │   │   │   └── ParseException.java         # Custom exception
│   │   │   ├── model/
│   │   │   │   ├── ParticleEvent.java          # Domain model (POJO)
│   │   │   │   └── ParticleType.java           # Particle type enum
│   │   │   └── Main.java                       # Pipeline entry point
│   │   └── resources/
│   │       ├── application.properties          # Spring Boot config
│   │       └── application-docker.properties   # Spring Boot config for the docker profile
│   └── test/
│       ├── java/com/hussam/lhc/
│       │   ├── api/
│       │   │   ├── EventControllerTest.java    # API controller tests
│       │   │   ├── IngestionServiceTest.java   # Ingestion endpoint tests
│       │   │   └── IngestionTestConfig.java    # Test configuration for the API tests
│       │   ├── ingestion/
│       │   │   └── PipelineManagerTest.java    # Pipeline tests
│       │   ├── BenchmarkTest.java               # Performance test suite
│       │   ├── TestRunner.java                  # Test execution
│       │   └── UnifiedTestConfig.java           # In-memory test database for the tests
│       └── resources/
│           ├── application.properties          # Spring Boot config for tests
│           └── application-test.properties     # Spring Boot config for the test profile
│
├── pom.xml                                       # Maven build configuration
├── docker-compose.yml                            # PostgreSQL container
├── Dockerfile                                    # Application container
├── database_schema.sql                           # Database initialization
└── README.md                                     # This file
```

---

## API Documentation

### Base URL
```
http://localhost:8080/api
```

### Endpoints

#### 1. GET /api
API information and available endpoints.

```bash
curl http://localhost:8080/api
```

**Response:**
```json
{
  "endpoints": [
    "/api/events/high-energy",
    "/api/events/statistics",
    "/api/system/status",
    "/api/system/ingestion"
  ],
  "application": "LHC Event Processor API",
  "version": "1.0.0",
  "status": "running",
  "timestamp": "2026-12-14T17:04:33.822897400Z"
}
```

#### 2. GET /api/events/high-energy
Query high-energy particle collision events.

**Query Parameters:**
- `limit` (int, optional, default: 10, max: 1000) - Maximum number of events to return
- `minEnergy` (double, optional, default: 50.0) - Minimum energy threshold in GeV

```bash
# Default parameters
curl http://localhost:8080/api/events/high-energy

# Custom limit
curl http://localhost:8080/api/events/high-energy?limit=5

# Custom energy threshold
curl http://localhost:8080/api/events/high-energy?minEnergy=100.0

# Both parameters
curl "http://localhost:8080/api/events/high-energy?limit=20&minEnergy=75.0"
```

**Response:**
```json
[
  {
    "eventId": "7f83b165-7f19-3405-bc85-0da05aeb8012",
    "timestamp": "2024-01-15T10:30:00Z",
    "energyGev": 124.97,
    "particleType": "PROTON",
    "detectedAtTracker": true
  }
]
```

#### 3. GET /api/events/statistics
Get database statistics.

```bash
curl http://localhost:8080/api/events/statistics
```

**Response:**
```json
{
  "totalEvents": 100000,
  "avgEnergy": 62.34,
  "maxEnergy": 124.97,
  "minEnergy": 0.15,
  "highEnergyCount": 40000
}
```

#### 4. GET /api/system/status
Get system health and performance metrics.

```bash
curl http://localhost:8080/api/system/status
```

**Response:**
```json
{
  "status": "IDLE",
  "queueSize": 0,
  "databaseStatus": "UP",
  "activeProducers": 0,
  "activeConsumers": 0,
  "processedCount": 100000,
  "eventsPerSecond": 0.0,
  "uptime": "0d 0h 5m 30s"
}
```

`status` is `"PROCESSING"` while a pipeline is running in the application and `"IDLE"` otherwise. While a pipeline is running, `queueSize`, `activeProducers`, `activeConsumers`, `processedCount` and `eventsPerSecond` describe that pipeline. When no pipeline is running, `processedCount` is the number of events in the database and `eventsPerSecond` is `0.0`. A pipeline started from the command line runs in a separate process and is not reported by this endpoint. `databaseStatus` is `"UP"` or `"DOWN"` depending on whether the database answers a simple query.

#### 5. POST /api/system/ingestion
Start an ingestion pipeline for a CSV file from the ingestion directory. The pipeline runs in the background inside the REST application and stores the events with energy above 50 GeV in the database; the response is the system status at the moment the ingestion was accepted.

**Parameters:**
- `file` (string, required) - Plain file name inside the ingestion directory. Names with path separators, `..`, absolute paths or a drive prefix are rejected
- `producers` (int, optional, default: 2) - Number of producer threads, accepted range 1-32
- `consumers` (int, optional, default: 2) - Number of consumer threads, accepted range 1-32

```bash
# Start an ingestion with default thread counts
curl -X POST "http://localhost:8080/api/system/ingestion?file=test_events.csv"

# Start an ingestion with custom thread counts
curl -X POST "http://localhost:8080/api/system/ingestion?file=test_events.csv&producers=4&consumers=4"
```

**Status Codes:**
- `202 Accepted` - Ingestion started; the body is the current system status (same shape as `GET /api/system/status`)
- `400 Bad Request` - The file name is not a plain name inside the ingestion directory, or `producers`/`consumers` is outside 1-32
- `404 Not Found` - The file does not exist in the ingestion directory
- `409 Conflict` - An ingestion pipeline is already running; only one ingestion runs at a time
- `500 Internal Server Error` - Failed to start the ingestion

Error responses have an empty body. The directory with the CSV files is configured with `app.ingestion.directory` (default `data`).

#### While the Database Does Not Answer

Requests that need the database wait for a pool connection until the connection timeout of the pool, 5,000 ms (set in `DatabaseManager.initializeConnectionPool`), and then answer:

- `GET /api/system/status` answers **200** with `"databaseStatus":"DOWN"` and `"processedCount":0`; the number of stored events cannot be read while the database does not answer
- `GET /api/events/statistics` answers **500** with an empty body
- `GET /api/events/high-energy` answers **500**
- `POST /api/system/ingestion` answers **202**; the pipeline stops in the background and the status returns to `IDLE`. The reason for the failed ingestion is in the application log, not in the status

The read queries either answer or fail as a whole, so a failed read is never reported as zeros. When the database answers again, the endpoints answer normally again.

### Interactive Documentation

When the application is running, visit:
```
http://localhost:8080/swagger-ui.html
```

---

## Configuration

### Environment Variables

| Variable | Default | Description |
|----------|---------|-------------|
| `JDBC_URL` | `jdbc:postgresql://localhost:5432/lhc_events` | Database connection URL |
| `JDBC_USER` | `postgres` | Database username |
| `JDBC_PASSWORD` | `password` | Database password |
| `SERVER_PORT` | `8080` | Server port |
| `SPRING_PROFILES_ACTIVE` | `default` | Active Spring profile |

### Application Properties

| Property | Default | Description |
|----------|---------|-------------|
| `app.ingestion.directory` | `data` | Directory that holds the CSV files the ingestion endpoint accepts (set in `application.properties` and `application-docker.properties`) |

### Pipeline Configuration (in `PipelineManager.java`)

| Parameter | Default | Description |
|-----------|---------|-------------|
| `PRODUCER_THREADS` | 4 | Number of file reader threads |
| `CONSUMER_THREADS` | 4 | Number of event processor threads |
| `QUEUE_CAPACITY` | 10,000 | Maximum events in queue |
| `BATCH_SIZE` | 1,000 | Events per database batch |
| `ENERGY_THRESHOLD` | 50.0 | Minimum energy for filtering (GeV) |

### Database Configuration (PostgreSQL)

```sql
-- Indexes created for performance
CREATE INDEX idx_energy_gev ON particle_events(energy_gev DESC);
CREATE INDEX idx_timestamp ON particle_events(timestamp DESC);

-- Recommended PostgreSQL settings
shared_buffers = 256MB
effective_cache_size = 8GB
work_mem = 16MB
maintenance_work_mem = 128MB
max_connections = 100
```

### JVM Configuration

```bash
# Recommended JVM arguments
java -Xms2g -Xmx4g \
     -XX:+UseG1GC \
     -XX:MaxGCPauseMillis=200 \
     -XX:ParallelGCThreads=8 \
     -XX:ConcGCThreads=2 \
     -XX:InitiatingHeapOccupancyPercent=35 \
     -jar lhc-event-processor.jar
```

---

## Testing

### Run All Tests

```bash
# Run the test suite (uses in-memory databases, no external services required)
mvn test
```

`mvn test` runs the unit and integration tests against in-memory test databases: `api/EventControllerTest`, `api/HomeControllerTest`, `api/IngestionServiceTest`, `api/UnreachableDatabaseTest` and `ingestion/PipelineManagerTest`.

### Run Specific Test

```bash
# Run API controller tests
mvn test -Dtest=EventControllerTest
```

The default test run excludes the benchmark group; the benchmark suite runs with `mvn -Pbenchmark test` (see below).

### Run Benchmarks

```bash
# Runs the benchmark suite and writes benchmark_results.txt into the project root
mvn -Pbenchmark test
```

Throughput depends on the machine the benchmarks run on, so treat the numbers as indicative.

### Test Coverage

Measured with JaCoCo 0.8.16 on Temurin 17.0.21.1: line coverage 61.99% (543 of 876 lines), branch coverage 43.33% (104 of 240 branches), 97 of 133 methods covered. On Oracle JDK 25 the same test run gives the same line coverage and a branch coverage of 43.75%. The uncovered lines are almost entirely the JDBC code of `DatabaseManager` and the command-line generator `Main`: the tests run against in-memory test databases, so no test opens a real PostgreSQL connection.

```bash
# Produce the coverage report, then open target/site/jacoco/index.html
mvn clean test
open target/site/jacoco/index.html
```

The coverage report is also uploaded to Codecov in CI.

---

## Docker Deployment

### Build and Run with Docker Compose

```bash
# Start PostgreSQL database only
docker-compose up -d postgres

# Start full application stack
docker-compose up -d

# View logs
docker-compose logs -f app

# Stop application
docker-compose down

# Stop and remove volumes
docker-compose down -v
```

### Build Docker Image Manually

```bash
# Build image
docker build -t lhc-event-processor:latest .

# Run container
docker run -d \
  --name lhc-app \
  -p 8080:8080 \
  -e JDBC_URL=jdbc:postgresql://host.docker.internal:5432/lhc_events \
  lhc-event-processor:latest
```

### Docker Compose Services

| Service | Image | Ports | Description |
|---------|-------|-------|-------------|
| `postgres` | postgres:15 | 5432 | PostgreSQL database |
| `app` | Built from the `Dockerfile` by Docker Compose | 8080 | Spring Boot application |

The application image runs the jar with an embedded Java 17 runtime, connects to PostgreSQL through the `JDBC_URL` environment variable, and uses the directory mounted at `/app/data` as its ingestion directory: a CSV file placed there can be ingested with `POST /api/system/ingestion`. Published images of the CD workflow are available at `ghcr.io/HussamHaroon/LHC-Event-Processor`.

---

## Contributing

This is a portfolio project demonstrating software engineering skills. Contributions are welcome!

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/AmazingFeature`)
3. Commit your changes (`git commit -m 'Add some AmazingFeature'`)
4. Push to the branch (`git push origin feature/AmazingFeature`)
5. Open a Pull Request

### Development Guidelines

- Follow Java 17 coding conventions
- Write unit tests for new features
- Update documentation as needed
- Ensure all tests pass before submitting PR
- Add comments for complex algorithms

---

## License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

---

## Author

**Hussam** - *Software Engineer*

- GitHub: [@HussamHaroon](https://github.com/HussamHaroon)
- LinkedIn: [Hussam Haroon](https://linkedin.com/in/hussam-haroon-dev)

