# Backend & Data Integrity Rules

Read `docs/ARCHITECTURE.md` and `.agents/rules/04-coding-standards.md` before modifying `backend/`.

## Stack & Dependencies
- Use Java 21, Spring Boot 3.3 MVC (Servlet stack + Virtual Threads enabled), Gradle (`./gradlew`), Spring `JdbcTemplate` / `NamedParameterJdbcTemplate`, Flyway, JTS (`jts-core`), and PostgreSQL 16 (`postgres:16-alpine`).
- **Do not introduce JPA/Hibernate or PostGIS.** Keep all hot-path data access in explicit parameterized SQL and evaluate static zones in JVM memory with JTS `PreparedGeometry`.
- Pin all dependency, plugin, and container image versions explicitly. Never use `-SNAPSHOT` or `:latest`.
- Do not add external infrastructure (Redis, Kafka, RabbitMQ, Prometheus/Grafana containers) — use PostgreSQL-native primitives and the standard-SQL `alert_outbox` table to minimize operational footprint and maximize MariaDB portability.

## Fixed Contract & Error Handling
- `api/openapi.yaml` is the strict authority for all fixed endpoints, paths, status codes, and payload shapes. Do not alter fixed endpoints.
- Return all errors as RFC 9457 `application/problem+json` with error codes matching the `api/openapi.yaml` catalogue.
- Never expose stack traces, SQL errors, or internal class/table names in API responses.
- Every list endpoint must enforce bounded pagination (cursor or limit per `api/openapi.yaml`). Never write unbounded `SELECT` queries for API list responses.

## Time, Migrations & Transactions
- Use UTC everywhere: `timestamptz` in PostgreSQL, ISO-8601 with milliseconds and `Z` in API responses.
- Never rewrite historical `observedAt` timestamps from ingested feeds.
- Manage schema strictly via versioned, forward-only Flyway migrations (`db/migration/V1__init.sql`, `V2__...`). Never edit an already-applied migration.
- Place `@Transactional` boundaries strictly in the `@Service` layer. Controllers must perform zero database access and never import repositories (enforced by ArchUnit).
- Never make network calls inside an open database transaction.

## Non-Negotiable Data Integrity Rules (2+ Instances Behind Load Balancer)
All six rules must hold under parallel, duplicate, and out-of-order requests across multiple backend instances sharing one PostgreSQL database. **Never rely on single-instance in-memory locks, maps, or caches to enforce correctness.**

1. **R1 (Exactly-once effect):** Re-delivering a `reportId` at any time on any instance must be a no-op (no duplicate track row, no current-position change, no new alert). Enforce with `reports.report_id` PK and `INSERT ... ON CONFLICT (report_id) DO NOTHING RETURNING report_id`.
2. **R2 (Event-time order):** An asset's current position is always its accepted report with the newest `(observed_at, report_id)` under sorted `pg_advisory_xact_lock(hashtext(asset_id))`. Late reports are stored in `reports` only—they never overwrite `asset_current` and never trigger alerts.
3. **R3 (One active alert per asset + zone):** At most one `OPEN` or `CLAIMED` alert may exist per `(asset_id, zone_id)` (enforce with partial unique index `uq_alerts_active` in PostgreSQL).
   - Raise an alert only when an asset's current position transitions from outside (or no prior position) to inside a `RESTRICTED` zone.
   - Respect polygon outer rings (normalize CW rings like `Z-02` to CCW), interior holes (`Z-03`), antimeridian splits (`Z-08`), multi-part/concave geometries, and overlapping zones (each zone evaluates independently).
   - Never interpolate between reported positions. `ADVISORY` zones never raise alerts.
   - Staying inside a zone after an alert is `RESOLVED` must not raise a new alert until the asset exits and re-enters.
4. **R4 (Single alert owner):** Concurrent `claim` calls on the same alert must yield exactly one winner via `SELECT ... FOR UPDATE`; losers receive `409 ALERT_ALREADY_CLAIMED` (`409 INVALID_STATE` if already resolved).
   - `release`: allowed for current owner or `SUPERVISOR`; refuse non-owner with `403 NOT_ALERT_OWNER`, non-claimed with `409 INVALID_STATE`.
   - `resolve`: allowed for current owner or `SUPERVISOR` with non-blank note length 1–500 chars; refuse invalid note with `400 VALIDATION_FAILED`, non-owner with `403 NOT_ALERT_OWNER`, open or resolved-by-other with `409 INVALID_STATE`.
   - Repeated `claim` or `resolve` by the same owner/resolver returns `200` with no state change and no new audit or outbox row.
5. **R5 (Transactional audit trail & outbox):** Every alert state transition (`OPENED`, `CLAIMED`, `RELEASED`, `RESOLVED`) inserts an append-only row into `alert_audit` and a lightweight notification row into `alert_outbox` in the **exact same database transaction** as the state change. No-op repeats add neither row.
6. **R6 (Bad input isolation):** Invalid lines in a batch never fail, block, delay, or corrupt valid lines in the same batch. Count and persist every rejected line (safely truncated raw payload, rejection code, timestamp) via parameterized SQL.
   - Parse every non-empty line to raw Jackson `JsonNode` and enforce strict validation codes in contract order: `MALFORMED_JSON`, `MISSING_FIELD` (`reportId`, `assetId`, `observedAt`, `lat`, `lon`), `INVALID_COORDINATE` (`lat` in `[-90, 90]`, `lon` in `[-180, 180]`, JSON numbers only), `INVALID_TIMESTAMP` (ISO-8601 instant with offset/`Z`), `INVALID_FIELD` (`assetId` matches `^[A-Z0-9][A-Z0-9-]{2,31}$` without `.trim()`, `reportId` <= 64 chars).

## Observability & Performance
- Output structured JSON logs to stdout via Logback `AsyncAppender` (`neverBlock="true"`, `queueSize="1024"`) containing `timestamp`, `level`, `logger`, `message`, `requestId`, and `instanceId`. Accept and echo `X-Request-Id` headers and clear MDC in `finally`. Never log credentials, bearer tokens, secrets, or per-ping messages inside hot ingest loops (emit one summary log per batch).
- Expose Actuator + Micrometer (`/actuator/metrics`, `/actuator/prometheus`) strictly on internal management port `8081` (blocked at Nginx `:8080`).
- Optimize batch ingestion for `>= 2,000 lines/sec` across 4 concurrent connections using PostgreSQL `unnest(...)` bulk SQL and viewport bbox queries for `p95 <= 100 ms`.
- Every rule R1–R6 must have falsifiable automated integration tests against real PostgreSQL (Testcontainers `postgres:16-alpine`)—including multi-threaded parallel tests—that fail if the DB guard is removed.

## Zero-Downtime Migrations (v1.1.0+)
- Design schema changes for a live 500M-row table with mixed-version instances (`v1.0.0` + `v1.1.0`) running concurrently.
- Use expand/contract steps: avoid long `ACCESS EXCLUSIVE` locks (add nullable column, dual-write/backward-compatible SQL, throttled batched backfill, add `CHECK ... NOT VALID` then `VALIDATE CONSTRAINT`, non-blocking index strategy).
