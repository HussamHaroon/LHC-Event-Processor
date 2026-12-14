# LHC Event Processor - API Endpoints Reference

## Available Endpoints

### 1. GET /api
**Description:** API information and available endpoints

**Example:**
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

---

### 2. GET /api/events/high-energy
**Description:** Query high-energy particle collision events. Returns the events with energy at or above the threshold, ordered by energy descending.

**Query Parameters:**

| Parameter | Type | Default | Max | Description |
|-----------|------|----------|------|-------------|
| `limit` | int | 10 | 1000 | Maximum number of events to return |
| `minEnergy` | double | 50.0 | N/A | Minimum energy threshold in GeV |

**Parameter Handling:**
- `limit` of 0 or negative falls back to the default of 10
- `limit` above 1000 is capped at 1000
- Negative `minEnergy` falls back to the default of 50.0

**Status Codes:**

| Status | Description |
|--------|-------------|
| 200 OK | Events retrieved |
| 500 Internal Server Error | Failed to query the database |

**Examples:**

**Example 1: Default Parameters**
```bash
curl http://localhost:8080/api/events/high-energy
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
  },
  {
    "eventId": "550e8400-e29b-41d4-a716-446655440000",
    "timestamp": "2024-01-15T10:30:01Z",
    "energyGev": 119.88,
    "particleType": "MUON",
    "detectedAtTracker": false
  }
]
```

**Example 2: Custom Limit**
```bash
curl http://localhost:8080/api/events/high-energy?limit=5
```

**Example 3: Custom Energy Threshold**
```bash
curl http://localhost:8080/api/events/high-energy?minEnergy=100.0
```

**Example 4: Both Parameters**
```bash
curl "http://localhost:8080/api/events/high-energy?limit=20&minEnergy=75.0"
```

---

### 3. GET /api/events/statistics
Get database statistics.

**Query Parameters:**
- None required

**Response Fields:**

| Field | Type | Format | Description |
|-------|------|---------|-------------|
| `totalEvents` | Number | Integer | Total number of events in database |
| `avgEnergy` | Number | X.XX | Average energy in GeV (2 decimal places) |
| `maxEnergy` | Number | X.XX | Maximum energy in GeV (2 decimal places) |
| `minEnergy` | Number | X.XX | Minimum energy in GeV (2 decimal places) |
| `highEnergyCount` | Number | Integer | Count of events with energy >= 50.0 GeV |

**Note:** Energy fields are numbers rounded to 2 decimal places. Count fields are integers.

**Status Codes:**

| Status | Description |
|--------|-------------|
| 200 OK | Statistics retrieved |
| 500 Internal Server Error | Failed to retrieve statistics |

**Note:** The statistics query either answers or fails as a whole; a failed read is never reported as zeros. When the database does not answer, the endpoint answers 500 with an empty body after the connection timeout of the pool (see [While the Database Does Not Answer](#while-the-database-does-not-answer)).

---

### 4. GET /api/system/status
Get system health and performance metrics.

**Query Parameters:**
- None required

**Status Codes:**

| Status | Description |
|--------|-------------|
| 200 OK | Status retrieved |
| 500 Internal Server Error | Failed to retrieve the status |

**Response Fields:**

| Field | Type | Values | Description |
|-------|------|---------|-------------|
| `status` | String | "IDLE", "PROCESSING" | Whether a pipeline is running in the application |
| `queueSize` | Number | Integer | Events waiting in the queue of the running pipeline (0 if not processing) |
| `databaseStatus` | String | "UP", "DOWN" | Whether the database answers a simple query |
| `activeProducers` | Number | Integer | Producer threads that are currently reading files |
| `activeConsumers` | Number | Integer | Consumer threads that are currently processing events |
| `processedCount` | Number | Long | Events processed by the running pipeline, or events in database when idle |
| `eventsPerSecond` | Number | Float | Throughput of the running pipeline (events/second), 0.0 when idle |
| `uptime` | String | Xd Xh Xm Xs | Application uptime |

**Status Values:**
- `"IDLE"` - No pipeline is running
- `"PROCESSING"` - A pipeline is reading and processing events

**Note:** A pipeline started from the command line runs in a separate process and is not reported by this endpoint. The metrics describe the pipelines that run inside the REST application.

---

### 5. POST /api/system/ingestion
Start an ingestion pipeline for a CSV file from the ingestion directory. The pipeline runs in the background inside the REST application and stores the events with energy above 50 GeV in the database. The response is the system status at the moment the ingestion was accepted, with the same fields as `GET /api/system/status`; the status is `PROCESSING` while the pipeline runs.

Only one ingestion runs at a time. The CSV file must be a plain file name inside the ingestion directory configured with `app.ingestion.directory` (default `data`).

**Request Parameters:**

| Parameter | Type | Required | Default | Description |
|-----------|------|----------|---------|-------------|
| `file` | string | Yes | - | Plain file name inside the ingestion directory. Names with path separators, `..`, absolute paths or a drive prefix are rejected |
| `producers` | int | No | 2 | Number of producer threads, accepted range 1-32 |
| `consumers` | int | No | 2 | Number of consumer threads, accepted range 1-32 |

**Example:**
```bash
curl -X POST "http://localhost:8080/api/system/ingestion?file=events.csv&producers=4&consumers=4"
```

**Response (202 Accepted):**
```json
{
  "status": "PROCESSING",
  "queueSize": 0,
  "databaseStatus": "UP",
  "activeProducers": 2,
  "activeConsumers": 2,
  "processedCount": 0,
  "eventsPerSecond": 0.0,
  "uptime": "0d 0h 5m 30s"
}
```

**Status Codes:**

| Status | Description |
|--------|-------------|
| 202 Accepted | Ingestion started; the body is the current system status |
| 400 Bad Request | The file name is not a plain name inside the ingestion directory, or `producers`/`consumers` is outside 1-32 |
| 404 Not Found | The file does not exist in the ingestion directory |
| 409 Conflict | An ingestion pipeline is already running |
| 500 Internal Server Error | Failed to start the ingestion |

Error responses have an empty body.

---

## Quick Test Commands

```bash
# Test API is running
curl http://localhost:8080/api

# Get top 10 high-energy events
curl http://localhost:8080/api/events/high-energy

# Get top 5 high-energy events
curl http://localhost:8080/api/events/high-energy?limit=5

# Get events >= 100 GeV
curl http://localhost:8080/api/events/high-energy?minEnergy=100.0

# Get top 20 events >= 75 GeV
curl "http://localhost:8080/api/events/high-energy?limit=20&minEnergy=75.0"

# Get database statistics
curl http://localhost:8080/api/events/statistics

# Get system status
curl http://localhost:8080/api/system/status

# Start an ingestion pipeline (runs in the background)
curl -X POST "http://localhost:8080/api/system/ingestion?file=events.csv"

# Start an ingestion pipeline with custom thread counts
curl -X POST "http://localhost:8080/api/system/ingestion?file=events.csv&producers=4&consumers=4"
```

---

## Response Codes

| Status | Description |
|---------|-------------|
| 200 OK | Request successful |
| 202 Accepted | Ingestion started |
| 400 Bad Request | Invalid parameters or invalid ingestion request |
| 404 Not Found | Missing ingestion file or unknown endpoint |
| 409 Conflict | An ingestion pipeline is already running |
| 500 Internal Server Error | Database or server error |

---

## CORS

Cross-Origin Resource Sharing is enabled for all origins on the event and system endpoints:
```java
@CrossOrigin(origins = "*", maxAge = 3600)
```

**Frontend Example:**
```javascript
fetch('http://localhost:8080/api/events/high-energy')
  .then(response => response.json())
  .then(data => console.log(data));
```

---

## JSON Format

All responses are in JSON format with `Content-Type: application/json`.

**ParticleEvent Object:**
```json
{
  "eventId": "UUID (string)",
  "timestamp": "ISO-8601 timestamp",
  "energyGev": "double (GeV)",
  "particleType": "ELECTRON|MUON|PROTON",
  "detectedAtTracker": "boolean"
}
```

---

## Error Handling

### Example Error Response
```bash
curl http://localhost:8080/api/does-not-exist
```

**Response:**
```json
{
  "timestamp": "2026-12-14T16:49:27.041Z",
  "status": 404,
  "error": "Not Found",
  "path": "/api/does-not-exist"
}
```

**Ingestion Errors:** The ingestion endpoint answers an invalid request with `400`, a missing file with `404` and a request while another ingestion runs with `409`. These error responses have an empty body.

### While the Database Does Not Answer

Requests that need the database wait for a pool connection until the connection timeout of the pool, 5,000 ms (set in `DatabaseManager.initializeConnectionPool`), and then answer:

| Endpoint | Response |
|----------|----------|
| `GET /api/system/status` | 200 with `"databaseStatus":"DOWN"` and `"processedCount":0`; the number of stored events cannot be read while the database does not answer |
| `GET /api/events/statistics` | 500 with an empty body |
| `GET /api/events/high-energy` | 500 |
| `POST /api/system/ingestion` | 202; the pipeline stops in the background and the status returns to `IDLE`. The reason for the failed ingestion is in the application log, not in the status |

The read queries either answer or fail as a whole, so a failed read is never reported as zeros. When the database answers again, the endpoints answer normally again.

---

## Performance

### Expected Response Times

Measured request times of the REST API (see [BENCHMARK_REPORT.md](BENCHMARK_REPORT.md) for the full conditions): REST application started from the built jar on Temurin 17.0.21.1, PostgreSQL 15.20 in Docker, `particle_events` table with 300,957 rows, ten requests per endpoint with curl 8.16.0 on the same machine. The times are the full HTTP round trip including the JSON body and depend on the hardware they were measured on.

| Endpoint | Minimum | Median | Maximum |
|----------|---------|--------|---------|
| `GET /api/events/high-energy?limit=10` | 8.67 ms | 9.84 ms | 25.00 ms |
| `GET /api/events/statistics` | 40.00 ms | 51.78 ms | 60.89 ms |
| `GET /api/system/status` | 40.59 ms | 44.80 ms | 70.20 ms |

### Caching

Not implemented yet. Future enhancement.

---

## Rate Limiting

Not implemented yet. Future enhancement.

---

## Authentication

Not implemented yet. Public API for demonstration purposes.
