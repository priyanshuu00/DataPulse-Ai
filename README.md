# DataPulse AI — Enterprise Data Intelligence Platform

An end-to-end **Data Ingestion, Schema Inference, and Automated Data-Quality Platform** built with **Java 21**, **Spring Boot 3.3**, **Apache Kafka**, **Apache Spark 3.5**, **Next.js 16**, and **Google Gemini AI**.

DataPulse AI runs in a zero-Docker **4-terminal standalone mode** (using an embedded Kafka broker, shared file-backed H2 in PostgreSQL compatibility mode, and local filesystem storage fallback) as well as a **containerized stack** via Docker Compose (PostgreSQL + Flyway + MinIO S3 + Kafka).

<!-- Screenshots: place fresh captures in docs/screenshots/ and uncomment:
![Datasets Dashboard](docs/screenshots/dashboard.png)
![Schema Viewer](docs/screenshots/schema-viewer.png)
![Live Tabular Preview](docs/screenshots/live-preview.png)
![Quality Recommendations](docs/screenshots/recommendations.png)
-->

---

## Key Capabilities

- **Streaming Multipart Ingestion (up to 500 MB):** Streamed via 64 KB buffers (`MinioStorageAdapter` `uploadFile` / `openStream`) without `readAllBytes()` heap buffering, with `max-file-size: 500MB`, `max-request-size: 510MB`, Tomcat `max-swallow-size: 512MB`, and structured `400`/`404`/`413` JSON errors (`GlobalExceptionHandler`).
- **Dual Ingestion Modes (`sync` & `async`):** Default synchronous ingestion infers schema immediately (`READY`); sending `X-Processing-Mode: async` persists `UPLOADED` and delegates processing asynchronously through the outbox and Kafka worker pipeline.
- **Transactional Outbox & Reliable Kafka Delivery:** Events are persisted atomically in `outbox_events`, dispatched `afterCommit` (500 ms fail-fast producer timeout on broker outage), and retried every 5s by `OutboxEventPoller` with stale `IN_FLIGHT` reclamation.
- **Idempotent Worker & Dead-Letter Queue:** `data-pulse-worker` consumes `datapulse.datasets.events`, executes atomic compare-and-set state transitions (`UPLOADED -> VALIDATING -> PROCESSING -> READY` / `FAILED`), retries transient failures 3 times (`1000ms` backoff), routes poison pills to `datapulse.datasets.events.DLT`, and runs a 60s stale-job watchdog (`StaleJobRecoveryService`).
- **Dynamic Schema Inference & Live Tabular Preview:** Infers 5 types (`STRING`, `INTEGER`, `DOUBLE`, `BOOLEAN`, `TIMESTAMP`) across up to 200 sampled rows (`DynamicSchemaInferenceService`), performs numeric widening (`INTEGER` + `DOUBLE` → `DOUBLE`), handles RFC-4180 CSV and JSON (arrays or single objects), and serves up to 10 live preview rows via `/preview`.
- **Hybrid Rule Engine + Gemini AI Recommendations:** Combines `DeterministicRuleEngine` (`UNIQUE`, `REGEX`, `NOT_NULL`) with `GeminiAiAdapter`, automatically falling back to `MockAiAdapter` when `GEMINI_API_KEY` is unset or unreachable.

---

## System Architecture

### Runtime Topology (4 Processes)

```mermaid
flowchart LR
    UI["Next.js 16 Frontend<br/>:3000"] -->|REST + X-Correlation-ID / X-Trace-ID| API["Spring Boot API<br/>data-pulse-api :8081"]
    API -->|Stream Write / Read| STG[("MinIO S3 (:9000)<br/>or .data/storage fallback")]
    API -->|Atomic Version + Outbox Write| DB[("Shared H2 (AUTO_SERVER=TRUE)<br/>or PostgreSQL :5432")]
    API -->|afterCommit + 5s OutboxEventPoller| KFK["Kafka Broker<br/>:9092<br/>datapulse.datasets.events"]
    KFK -->|Consume + 3x Retry| WRK["Spring Boot Worker<br/>data-pulse-worker :8082"]
    WRK -->|Poison Pills| DLT["Dead Letter Topic<br/>datapulse.datasets.events.DLT"]
    WRK -->|Read Payload Stream| STG
    WRK -->|CAS State Updates + Schema| DB
    API -->|Schema Prompt / Fallback| AI["Gemini AI API<br/>(or MockAiAdapter)"]
```

### 7-Module Maven Reactor (`backend/pom.xml`)

| Module | Responsibility |
| :--- | :--- |
| `data-pulse-parent` | Multi-module Maven parent, Spring Boot 3.3.0 BOM, Java 21 & MapStruct 1.5.5.Final compiler config |
| `data-pulse-shared` | Shared DTOs (`ApiErrorResponse`, `DatasetVersionResponse`, `RuleRecommendationResponse`), `EventEnvelope`, exceptions, `HeaderValidationUtils` |
| `data-pulse-core` | Hexagonal domain models, ports, `DatasetIngestionService`, `SparkOrchestrationService`, `DynamicSchemaInferenceService`, `DeterministicRuleEngine`, `DataQualityRecommendationService` |
| `data-pulse-security` | Security module dependency boundary |
| `data-pulse-infrastructure` | JPA entities & Spring Data repositories, `OutboxEventEntity` / `OutboxEventPoller`, `KafkaDatasetEventPublisher`, `MinioStorageAdapter`, `SparkDataProcessorAdapter`, `GeminiAiAdapter` / `MockAiAdapter`, `SharedStorageAndDatabaseInitializer`, Flyway migrations |
| `data-pulse-api` | REST controllers, `GlobalExceptionHandler`, Spring Security/CORS config, actuator endpoints (port `8081`) |
| `data-pulse-worker` | Kafka consumer + DLQ config (`KafkaConsumerConfig`), `SparkConfig`, `StaleJobRecoveryService`, `StandaloneKafkaBroker` test harness (port `8082`) |

### Reliability & Persistence Mechanics

- **Transactional Outbox (`outbox_events`):** `KafkaDatasetEventPublisher` requires `SpringDataOutboxEventRepository` via mandatory constructor injection, serializes envelopes eagerly (`EventSerializationException` on failure), writes `PENDING` rows inside the active transaction, and dispatches to Kafka only in `TransactionSynchronization.afterCommit()`. `OutboxEventPoller` polls every `5000ms` (batch `50`), claims rows atomically via native SQL CAS, and reclaims stale `IN_FLIGHT` rows.
- **Idempotent Worker State Machine:** `SparkOrchestrationService` guards duplicate deliveries (`READY` is a safe no-op) and executes conditional native SQL updates (`UPLOADED -> VALIDATING -> PROCESSING -> READY` / `FAILED`) in `SpringDataDatasetVersionRepository`. `StaleJobRecoveryService` checks every `60000ms` for jobs stuck in `VALIDATING`/`PROCESSING` beyond `10` minutes and resets them to `UPLOADED`.
- **Shared Standalone Storage & Database:** `SharedStorageAndDatabaseInitializer` configures both API (`8081`) and Worker (`8082`) to share `backend/data-pulse-api/.data/db/datapulse_db` (`MODE=PostgreSQL;AUTO_SERVER=TRUE` with stale `.lock.db` socket-liveness cleanup) and `backend/data-pulse-api/.data/storage` when `SPRING_DATASOURCE_URL` / MinIO are not provided.

---

## Tech Stack

| Layer | Technology & Verified Version |
| :--- | :--- |
| **Backend Language & Build** | Java 21, Maven Wrapper (`mvnw` / `mvnw.cmd`), MapStruct `1.5.5.Final` |
| **Backend Framework** | Spring Boot `3.3.0`, Spring Data JPA, Spring Security, Spring Validation, Spring Actuator |
| **Messaging & Processing** | Apache Kafka (`3.7.0` embedded / `confluentinc/cp-kafka:7.4.0` Docker), Spring Kafka, Apache Spark `3.5.1` (`spark-sql_2.13`, `antlr4-runtime` `4.9.3` in worker) |
| **Database & Storage** | H2 (`AUTO_SERVER=TRUE`, `MODE=PostgreSQL`), PostgreSQL (`15-alpine`), Flyway, AWS SDK v2 S3 (`2.25.60`) + MinIO + local filesystem fallback |
| **AI Integration** | Google Gemini REST API (`GeminiAiAdapter`) + `DeterministicRuleEngine` + `MockAiAdapter` fallback |
| **Frontend** | Next.js `16.2.10`, React `19.2.4`, TypeScript `5`, Tailwind CSS `4`, TanStack Query `5.101.4`, TanStack Table `8.21.3`, Axios `1.18.1`, Recharts `3.10.0`, React Hook Form `7.82.0`, Zod `4.4.3`, Lucide React, Sonner |

---

## Quick Start — 4-Terminal Standalone Setup (Windows PowerShell)

### Prerequisites
- **Java 21 (JDK 21)**
- **Node.js 18+ & npm**

### 0. Build & Install All 7 Backend Modules
```powershell
cd backend
.\mvnw.cmd clean install -B
```
*(Installing to the local Maven repository ensures `data-pulse-api` and `data-pulse-worker` resolve the latest `data-pulse-infrastructure` and `data-pulse-core` artifacts.)*

### Terminal 1 — Standalone Kafka Broker (`localhost:9092`)
```powershell
cd backend
.\mvnw.cmd exec:java -pl data-pulse-worker "-Dexec.mainClass=com.datapulse.ai.worker.StandaloneKafkaBroker" "-Dexec.classpathScope=test" "-Dexec.jvmArgs=-Xms128m -Xmx256m"
```
Wait for `EMBEDDED_KAFKA_READY_ON_PORT_9092` (auto-creates `datapulse.datasets.events` and `datapulse.datasets.events.DLT`).

### Terminal 2 — Spring Boot API (`http://localhost:8081`)
```powershell
cd backend
# Optional live Gemini AI key: $env:GEMINI_API_KEY="YOUR_API_KEY"
.\mvnw.cmd spring-boot:run -pl data-pulse-api "-Dspring-boot.run.main-class=com.datapulse.ai.api.DataPulseApplication" "-Dspring-boot.run.jvmArguments=-Xms256m -Xmx512m" "-Dspring-boot.run.arguments=--server.port=8081"
```

### Terminal 3 — Spring Boot Worker (`http://localhost:8082`)
```powershell
cd backend
.\mvnw.cmd spring-boot:run -pl data-pulse-worker "-Dspring-boot.run.main-class=com.datapulse.ai.worker.DataPulseWorkerApplication" "-Dspring-boot.run.jvmArguments=-Xms384m -Xmx768m" "-Dspring-boot.run.arguments=--server.port=8082"
```

### Terminal 4 — Next.js 16 Frontend (`http://localhost:3000`)
```powershell
cd frontend
npm install
npm run dev
```
Open **[http://localhost:3000](http://localhost:3000)**.

<details>
<summary>Optional: Full Docker Infrastructure Stack (PostgreSQL, MinIO, Kafka, Redis)</summary>

```powershell
cd docker
docker compose up -d
```
Set `SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/datapulse_db`, `SPRING_DATASOURCE_USERNAME=datapulse`, `SPRING_DATASOURCE_PASSWORD=datapulse_password`, and `SPRING_DATASOURCE_DRIVER_CLASS_NAME=org.postgresql.Driver` before starting `data-pulse-api` and `data-pulse-worker` so both services share PostgreSQL instead of H2.

</details>

---

## Key REST API Endpoints

| Method & Path | Description |
| :--- | :--- |
| `POST /api/v1/datasets` | Register a dataset |
| `GET /api/v1/datasets` | List datasets with latest version status |
| `GET /api/v1/datasets/{id}` | Retrieve dataset details |
| `PATCH /api/v1/datasets/{id}` | Update dataset name/description |
| `DELETE /api/v1/datasets/{id}` | Soft-delete dataset and cascade to versions |
| `POST /api/v1/datasets/{id}/versions` | Upload dataset file (`file` multipart; optional `X-Processing-Mode: async`, `X-Correlation-ID`, `X-Trace-ID`) |
| `GET /api/v1/datasets/{id}/versions` | List versions for a dataset |
| `GET /api/v1/datasets/{id}/versions/{versionId}` | Get a specific version (enforces dataset ownership) |
| `GET /api/v1/datasets/{id}/versions/{versionId}/schema` | Retrieve inferred schema columns, null counts, and samples |
| `GET /api/v1/datasets/{id}/versions/{versionId}/preview` | Retrieve live tabular preview (`columns` + up to 10 `rows` for CSV/JSON) |
| `GET /api/v1/datasets/{id}/versions/{versionId}/recommendations` | Generate deterministic + AI data-quality rules (`RuleRecommendationResponse[]`) |
| `GET /api/v1/datasets/{id}/quality` | Get dataset-level quality summary and rules |
| `GET /api/v1/datasets/active-jobs` | Active `UPLOADING` / `VALIDATING` / `PROCESSING` version count |
| `GET /api/v1/recommendations` | List recommendations across all schemas (or filter by `?versionId=`) |
| `GET /api/v1/dashboard/summary` | Dashboard KPIs and ingestion summary |
| `GET /api/v1/pipeline/jobs` & `/api/v1/pipeline/cluster` | Pipeline job registry and cluster summary |
| `GET /api/v1/quality/summary` | Catalog-wide quality summary |
| `GET /api/v1/system/info` & `GET /actuator/health` | Runtime configuration metadata and service health |

---

## Testing & Verification

### Backend Unit & Embedded Kafka Integration Suite (`55` tests)
```powershell
cd backend
.\mvnw.cmd test -B
```
- `data-pulse-core` (`17/17`): `DatasetIngestionModeTest` (2), `DynamicSchemaInferenceServiceTest` (15)
- `data-pulse-infrastructure` (`14/14`): `StringOrJsonSerializerTest` (4), `OutboxEventPublishingTest` (10)
- `data-pulse-worker` (`24/24`): `KafkaConsumerDlqTest` (7), `KafkaPipelineEmbeddedIntegrationTest` (4), `KafkaWorkerPipelineIntegrationTest` (4), `SparkOrchestrationServiceTest` (6), `WorkerSharedStorageAndDatabaseTest` (3)

### Frontend Checks
```powershell
cd frontend
npx tsc --noEmit
npm run lint
npm run build
```

### End-to-End PowerShell Verification Scripts (`testing/`)
- `testing\verify_phase_3.ps1` — Async/sync ingestion, schema inference, tabular preview, recommendations, and offline broker resilience
- `testing\verify_task_2_5.ps1` — Dynamic schema inference (`INTEGER`, `DOUBLE`, `BOOLEAN`, `TIMESTAMP`, `STRING`), type widening, nullability, and JSON edge cases
- `testing\validate_step4_reliability.ps1` — Kafka outage outbox retention, broker restart recovery, duplicate event idempotency, and API restart persistence
- `testing\validate_step5_frontend.ps1` — Live API + CORS + Next.js server route availability

---

## Known Limitations & Production Notes

- **Standalone Demonstration Formats:** CSV and JSON are the verified standalone formats for ingestion, dynamic schema inference, and `/preview`.
- **Parquet & Spark S3A:** `.parquet` processing in `SparkDataProcessorAdapter` routes through `SparkSession.read().parquet("s3a://...")`, which requires MinIO on port `9000` (via Docker) and Hadoop `winutils.exe` on Windows; `/preview` parses CSV and JSON only.
- **Standalone Security & Telemetry Defaults:** `SecurityConfig` permits local endpoints with wildcard CORS for standalone development, `flyway.enabled` is `false` with Hibernate `ddl-auto: update` on H2 `AUTO_SERVER=TRUE`, and `/api/v1/pipeline/cluster` reports static broker/storage status labels rather than live socket probes. Production deployments target PostgreSQL + Flyway (`V1`–`V4`) + MinIO/S3 + tightened auth/CORS.
- **Gemini AI Fallback:** When `GEMINI_API_KEY` is not set, `GeminiAiAdapter` delegates to `MockAiAdapter`, returning deterministic sample AI suggestions alongside `DeterministicRuleEngine` rules.
