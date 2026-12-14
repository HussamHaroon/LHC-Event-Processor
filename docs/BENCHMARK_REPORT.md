# LHC Event Processor - Benchmark Report

## Purpose

This report documents the measured performance of the LHC Event Processor: command-line pipeline runs, the benchmark suite, request times of the REST API and an ingestion started through the REST API. Every number in this report comes from a run on the machine described below and depends on its hardware.

## Test Environment

| Component | Specification |
|-----------|--------------|
| **Machine** | ASUSTeK G750JX laptop |
| **CPU** | Intel Core i7-4700HQ at 2.40 GHz (4 cores, 8 logical processors) |
| **RAM** | 23.92 GiB |
| **Storage** | SATA SSD |
| **Operating system** | Windows 11 Pro build 26100 (64-bit) |
| **JDKs** | Temurin 17.0.21.1+2, Oracle JDK 25 (build 25+37-LTS-3491) |
| **Build tool** | Maven 3.9.12 |
| **Container runtime** | Docker 29.8.2 |
| **Database** | PostgreSQL 15.20 (Docker image `postgres:15`, default settings) |

## Method

### Command-Line Runs

Before every run the `particle_events` table was truncated. Each run then executed the whole `com.hussam.lhc.Main --generate 500000` command in a fresh JVM: the command generates `data/test_events.csv` with 500,000 events and runs the pipeline over that file with one producer thread, two consumer threads and a queue of 5,000. The wall clock is the time from the start of the command to its exit and therefore includes writing the CSV file and starting the JVM; the pipeline's own processing time comes from its "Pipeline completed successfully in N ms" log line. Six runs per JDK, with one warm-up run of 10,000 events before the first run of each JDK. Nothing else ran on the machine during the runs.

### Benchmark Suite

`mvn -B -Pbenchmark test` runs the benchmark scenarios and writes `benchmark_results.txt` into the project root. The suite stores the events it processes into an in-memory list, so it measures reading, parsing and the queue hand-off, but not PostgreSQL: the DB Qry column is the query time against the in-memory storage, which answers without a query. The scenarios differ in thread count, event count and queue size at the same time, and the first scenario runs in a JVM that has not warmed up, so the "Speedup" line of the suite is not a measurement of how the pipeline scales with the number of threads.

### REST API Request Times

The REST application is started from the built jar and requested with `curl` on the same machine. Each endpoint is requested ten times; every reported time is the full HTTP round trip including the JSON body.

### Ingestion Through the REST API

The ingestion is started with `POST /api/system/ingestion` against the running REST application and followed by polling `GET /api/system/status` every 0.5 s until the status returns to `IDLE`.

### Correctness Check

A run only counts as successful when it processed the data correctly: the number of rows in the database must equal the number of CSV rows above 50 GeV, and the set of event ids in the database must be identical to the set in the CSV file. All runs below passed this check.

## Results

### Command-Line Runs (500,000 events, PostgreSQL)

| JDK | Run | Wall clock (ms) | Events per second | Pipeline time (ms) | CSV rows above 50 GeV | Database rows |
|-----|-----|-----------------|-------------------|--------------------|-----------------------|---------------|
| Temurin 17.0.21.1 | 1 | 14284 | 35004.20 | 10653 | 300391 | 300391 |
| Temurin 17.0.21.1 | 2 | 14964 | 33413.52 | 11023 | 300646 | 300646 |
| Temurin 17.0.21.1 | 3 | 12791 | 39089.98 | 9039 | 299922 | 299922 |
| Temurin 17.0.21.1 | 4 | 12169 | 41088.01 | 8449 | 300002 | 300002 |
| Temurin 17.0.21.1 | 5 | 14754 | 33889.11 | 10680 | 299776 | 299776 |
| Temurin 17.0.21.1 | 6 | 12604 | 39669.94 | 9007 | 300116 | 300116 |
| Oracle JDK 25 (build 25+37) | 1 | 14015 | 35676.06 | 10675 | 300904 | 300904 |
| Oracle JDK 25 (build 25+37) | 2 | 12831 | 38968.12 | 9830 | 300207 | 300207 |
| Oracle JDK 25 (build 25+37) | 3 | 16685 | 29967.03 | 12370 | 299851 | 299851 |
| Oracle JDK 25 (build 25+37) | 4 | 13005 | 38446.75 | 10054 | 300460 | 300460 |
| Oracle JDK 25 (build 25+37) | 5 | 10643 | 46979.23 | 7948 | 300590 | 300590 |
| Oracle JDK 25 (build 25+37) | 6 | 12385 | 40371.41 | 9242 | 300886 | 300886 |

Medians and ranges (middle of the six sorted values; for an even count the mean of the two middle values, truncated, never rounded up):

| JDK | Wall clock (ms) | Events per second | Pipeline time (ms) |
|-----|-----------------|-------------------|--------------------|
| Temurin 17.0.21.1 | 13537 (12169 to 14964) | 37047.09 (33413.52 to 41088.01) | 9846 (8449 to 11023) |
| Oracle JDK 25 (build 25+37) | 12918 (10643 to 16685) | 38707.43 (29967.03 to 46979.23) | 9942 (7948 to 12370) |

All twelve runs exited with code 0; in every run the database rows equaled the CSV rows above 50 GeV and the event id sets of CSV and database were identical.

### Benchmark Suite (one clean run, Temurin 17.0.21.1, in-memory storage)

Column meanings, following the legend the suite prints at the top of `benchmark_results.txt`: Time is the total processing time in seconds, Throughput is events processed per second, Memory is the heap memory used during the scenario (a heap difference that can be negative when garbage collection ran during the scenario), Queue is the maximum queue size reached with its utilization, and DB Qry is the average query time against the in-memory storage.

| Test Name | Events | Threads | Time (s) | Throughput | Memory | Queue | DB Qry |
|-----------|--------|---------|----------|------------|--------|-------|--------|
| Baseline (1x1) | 10000 | 1x1 | 0.43 | 23518 | 33.5 MB | 5 / 5000 (0.1%) | 0 ms |
| Multi-threaded (2x2) | 50000 | 2x2 | 0.89 | 55875 | -81.9 MB | 4 / 10000 (0.0%) | 0 ms |
| Multi-threaded (4x4) | 100000 | 4x4 | 0.49 | 204329 | 43.3 MB | 2 / 20000 (0.0%) | 0 ms |
| In-Memory Storage | 100000 | 4x4 | 1.06 | 94692 | -152.9 MB | 28 / 20000 (0.1%) | 0 ms |
| End-to-End Pipeline | 1000000 | 4x4 | 3.38 | 295627 | 32.2 MB | 2246 / 20000 (11.2%) | 0 ms |

Summary lines of the suite for this run:

- Baseline Throughput: 23518 events/sec
- Best Throughput: 295627 events/sec
- Speedup: 12.57x
- Memory Efficiency: 0.04 MB/1K events
- Avg Queue Utilization: 2.3%
- Avg DB Query Time: 0 ms

### REST API Request Times

Conditions: REST application started from the built jar on Temurin 17.0.21.1, PostgreSQL 15.20 in Docker, `particle_events` table with 300,957 rows, ten requests per endpoint with curl 8.16.0 on the same machine.

| Endpoint | Minimum | Median | Maximum |
|----------|---------|--------|---------|
| `GET /api/events/high-energy?limit=10` | 8.67 ms | 9.84 ms | 25.00 ms |
| `GET /api/events/statistics` | 40.00 ms | 51.78 ms | 60.89 ms |
| `GET /api/system/status` | 40.59 ms | 44.80 ms | 70.20 ms |

### Ingestion Through the REST API

Conditions: REST application with PostgreSQL 15.20 in Docker, empty `particle_events` table, CSV file with 500,000 events, default thread counts of the ingestion endpoint.

- `POST /api/system/ingestion?file=test_events.csv` answered **202 Accepted** in 0.014642 s; the response body already showed `"status":"PROCESSING"`.
- The status endpoint, polled every 0.5 s, reported `PROCESSING` in 12 of 13 requests, with a queue size of up to 5,000, one producer thread and two consumer threads (the pipeline starts one producer thread per file, and the ingestion reads a single file).
- A second `POST` while the pipeline ran was rejected with **409 Conflict**.
- The status returned to `IDLE` 11667 ms after the `POST`.
- The database held 300957 rows afterwards, equal to the rows above 50 GeV in the CSV file; the event id sets of CSV and database were identical.

## Observations

Only what the measured numbers show:

- The spread between the six command-line runs of one JDK is larger than the difference between the two JDKs.
- The high-energy query with `limit=10` was the fastest REST endpoint (median 9.84 ms); the statistics query was the slowest (median 51.78 ms); the slowest of the 30 measured requests took 70.20 ms.
- In the ingestion run the queue held its full capacity of 5,000 events in 9 of the 12 `PROCESSING` samples, so producers temporarily read faster than consumers stored.
- The `POST` of the ingestion run answered in 0.014642 s because the pipeline runs in the background; the status returned to `IDLE` 11667 ms after the `POST`.
- In the benchmark suite the DB Qry column is 0 ms in every scenario, because the in-memory storage answers without a database query.

## How to Reproduce

```bash
# Start PostgreSQL (default settings)
docker-compose up -d postgres

# Build and run the tests
mvn clean package

# Command-line run: generate 500,000 events and process them
mvn exec:java -Dexec.mainClass="com.hussam.lhc.Main" -Dexec.args="--generate 500000"

# Process an existing file from the command line
mvn exec:java -Dexec.mainClass="com.hussam.lhc.ingestion.PipelineManager" -Dexec.args="data/test_events.csv"

# Benchmark suite; writes benchmark_results.txt into the project root
mvn -B -Pbenchmark test

# REST API: start the application, then measure request times with curl
mvn spring-boot:run
curl -s -o /dev/null -w "%{time_total}\n" "http://localhost:8080/api/events/high-energy?limit=10"
curl -s -o /dev/null -w "%{time_total}\n" "http://localhost:8080/api/events/statistics"
curl -s -o /dev/null -w "%{time_total}\n" "http://localhost:8080/api/system/status"

# Ingestion through the REST API, followed by status polls every 0.5 s until IDLE
curl -X POST "http://localhost:8080/api/system/ingestion?file=test_events.csv"
curl -s "http://localhost:8080/api/system/status"
```

## Limits of the Measurement

- All numbers come from one laptop; they depend on its hardware.
- The wall clock of the command-line runs includes writing the CSV file and starting the JVM.
- The benchmark suite stores into an in-memory list, so its numbers measure reading, parsing and the queue hand-off but not PostgreSQL.
- The suite's scenarios differ in thread count, event count and queue size at the same time, and its first scenario runs in a JVM that has not warmed up, so its "Speedup" line is not a measurement of how the pipeline scales with the number of threads.
