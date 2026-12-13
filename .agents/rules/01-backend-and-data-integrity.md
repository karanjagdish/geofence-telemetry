# Backend & Data Integrity Rules

## Stack & Dependencies
- Use Java 21 (or 17) with Spring Boot 3 and PostgreSQL 15+ (PostGIS allowed).
- Pin all dependency, plugin, and container image versions explicitly. Never use `-SNAPSHOT` or `:latest`.
- Do not add external infrastructure (Redis, Kafka, RabbitMQ, etc.) unless explicitly requested and justified—prefer PostgreSQL-native primitives to minimize operational footprint.

## Fixed Contract & Error Handling
- `openapi.yaml` is the strict authority for all fixed endpoints, paths, status codes, and payload shapes. Do not alter fixed endpoints.
- Return all errors as RFC 9457 `application/problem+json` with error codes matching the `openapi.yaml` catalogue.
- Never expose stack traces, SQL errors, or internal class/table names in API responses.
- Every list endpoint must enforce bounded pagination (cursor or limit/offset per `openapi.yaml`). Never write unbounded `SELECT` queries for API list responses.

## Time, Migrations & Transactions
- Use UTC everywhere: `timestamptz` in PostgreSQL, ISO-8601 with milliseconds and `Z` in API responses.
- Never rewrite historical `observedAt` timestamps from ingested feeds.
- Manage schema strictly via versioned, forward-only Flyway (or Liquibase) migrations. Never edit an already-applied migration.
- Disable ORM schema generation (`spring.jpa.hibernate.ddl-auto=validate` or `none`).
- Place `@Transactional` boundaries strictly in the `@Service` layer. Controllers must perform zero database access.
- Never make network calls inside an open database transaction.

## Non-Negotiable Data Integrity Rules (2+ Instances Behind Load Balancer)
All six rules must hold under parallel, duplicate, and out-of-order requests across multiple backend instances sharing one PostgreSQL database. **Never rely on single-instance in-memory locks, maps, or caches to enforce correctness.**

1. **R1 (Exactly-once effect):** Re-delivering a `reportId` at any time on any instance must be a no-op (no duplicate track row, no current-position change, no new alert). Enforce with a database uniqueness constraint.
2. **R2 (Event-time order):** An asset's current position is always its accepted report with the newest `observedAt`. Late reports are stored in the track table only—they never overwrite current position and never trigger alerts.
3. **R3 (One active alert per asset + zone):** At most one `OPEN` or `CLAIMED` alert may exist per `(assetId, zoneId)` (enforce with a partial unique index in PostgreSQL).
   - Raise an alert only when an asset's current position transitions from outside (or no prior position) to inside a `RESTRICTED` zone.
   - Respect polygon outer rings, holes, multi-part geometries, and overlapping zones (each zone evaluates independently).
   - Never interpolate between reported positions. `ADVISORY` zones never raise alerts.
   - Staying inside a zone after an alert is `RESOLVED` must not raise a new alert until the asset exits and re-enters.
4. **R4 (Single alert owner):** Concurrent `claim` calls on the same alert must yield exactly one winner via atomic DB locking/conditional update; losers receive `409 ALERT_ALREADY_CLAIMED` (`409 INVALID_STATE` if already resolved).
   - `release`: allowed for current owner or `SUPERVISOR`; refuse non-owner with `403 NOT_ALERT_OWNER`, non-claimed with `409 INVALID_STATE`.
   - `resolve`: allowed for current owner or `SUPERVISOR` with note length 1–500 chars; refuse invalid note with `400 VALIDATION_FAILED`, non-owner with `403 NOT_ALERT_OWNER`, open or resolved-by-other with `409 INVALID_STATE`.
   - Repeated `claim` or `resolve` by the same owner/resolver returns `200` with no state change and no new audit row.
5. **R5 (Transactional audit trail):** Every alert state transition (`OPENED`, `CLAIMED`, `RELEASED`, `RESOLVED`) inserts an append-only audit entry in the **exact same database transaction** as the state change. No-op repeats add no entry.
6. **R6 (Bad input isolation):** Invalid lines in a batch never fail, block, delay, or corrupt valid lines in the same batch. Count and persist every rejected line (raw payload, rejection code, timestamp) for later inspection.
   - Enforce validation codes: `MALFORMED_JSON`, `MISSING_FIELD` (`reportId`, `assetId`, `observedAt`, `lat`, `lon`), `INVALID_COORDINATE` (`lat` in `[-90, 90]`, `lon` in `[-180, 180]`), `INVALID_TIMESTAMP` (ISO-8601 instant), `INVALID_FIELD` (`assetId` matches `^[A-Z0-9][A-Z0-9-]{2,31}$`, `reportId` <= 64 chars).

## Observability & Performance
- Output structured JSON logs to stdout containing `timestamp`, `level`, `logger`, `message`, and `requestId`. Accept and echo `X-Request-Id` headers. Never log credentials, bearer tokens, or secrets.
- Optimize batch ingestion for >= 2,000 lines/sec across 4 concurrent connections (use batch SQL/JDBC operations rather than per-row JPA round-trips) and viewport bbox queries for p95 <= 100 ms.
- Every rule R1–R6 must have automated integration tests against real PostgreSQL—including multi-threaded parallel tests—that fail if the DB guard is removed.

## Zero-Downtime Migrations (v1.1.0+)
- Design schema changes for a live 500M-row table with mixed-version instances (`v1.0.0` + `v1.1.0`) running concurrently.
- Use expand/contract steps: avoid long `ACCESS EXCLUSIVE` locks (add nullable column, dual-write/trigger, throttled batched backfill, add `CHECK ... NOT VALID` then `VALIDATE CONSTRAINT`).