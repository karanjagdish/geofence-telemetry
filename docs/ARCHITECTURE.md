# System Architecture (`geofence-telemetry`)

## 1. Overview & Operational Targets

`geofence-telemetry` is a multi-instance geospatial asset-tracking and restricted-zone alerting platform engineered for constrained, air-gapped deployments (`linux/amd64`, 2 vCPU / 6 GB RAM host, 20 GB disk, zero external runtime network access).

Core operational targets:
- **High-throughput ingest:** Sustain `>= 2,000` NDJSON position reports/sec across 4 parallel HTTP connections while enforcing strict validation, idempotency, and event-time ordering.
- **Low-latency reads:** Viewport bounding-box queries (`GET /api/v1/assets`) at `p95 <= 100 ms` while ingest runs at load.
- **Horizontal correctness:** Run 2 stateless backend instances behind Nginx with deterministic conflict handling (`409`) and live cross-instance alert propagation.
- **Smooth operator UI:** Render up to 3,000 moving assets at 5x replay speed (~1,500 reports/sec) with zero main-thread tasks longer than `200 ms`, WCAG 2.1 AA alert accessibility, and automatic reconnect after a 30-second outage without page reload.
- **Zero-downtime evolution:** Support expand/contract schema migrations across rolling `v1.0.0 -> v1.1.0` upgrades with mixed-version backend instances.

---

## 2. Deployment Topology

```text
                        ┌───────────────────────────────────────┐
   External Feed        │             Nginx (:8080)             │       Operator Browser
  (4 parallel HTTP) ───►│  • Serves static React SPA bundle     │◄──── (HTTP + fetch SSE)
                        │  • Injects X-Request-Id               │
                        │  • Load-balances /api/* & /health     │
                        │  • Disables proxy buffering on SSE    │
                        │  • Blocks internal /actuator/* (:8081)│
                        └───────────┬───────────────┬───────────┘
                                    │               │
                        ┌───────────▼───┐       ┌───▼───────────┐
                        │  backend-1    │       │  backend-2    │
                        │  Spring Boot  │       │  Spring Boot  │
                        │  Java 21 VT   │       │  Java 21 VT   │
                        │  JTS in-RAM   │       │  JTS in-RAM   │
                        └───────┬───────┘       └───────┬───────┘
                                │                       │
                                └───────────┬───────────┘
                                            ▼
                                ┌───────────────────────┐
                                │    PostgreSQL 16      │
                                │  (Source of Truth +   │
                                │   Locks + Outbox)     │
                                └───────────────────────┘
```

**Deliberate infrastructure constraint (No Redis / Kafka / PostGIS):** On a 2-CPU / 6-GB air-gapped host, PostgreSQL 16 owns durable state, transactional concurrency locks, and a lightweight `alert_outbox` table for cross-instance SSE fan-out. Static restricted/advisory zones are evaluated in JVM memory via JTS `PreparedGeometry`. Keeping the runtime stack to 3 container types (`postgres`, `backend` x2, `nginx`) minimizes offline bundle size, operational failure modes, and dual-write complexity.

---

## 3. Core Data Flows

### 3.1 Write Path — Batch Telemetry Ingest (`POST /api/v1/reports/batch`)
1. **HTTP guardrails:** Require `INGEST` role (`401`/`403`), `Content-Type: application/x-ndjson` (`415`), max `1,000` non-empty lines, and max `5 MB` payload (`413`). Return `200 OK` with per-line counts (`received`, `accepted`, `duplicates`, `rejected`, `rejections`) even when individual lines fail validation.
2. **Strict per-line validation (Java, pre-DB):** Parse every non-empty line into a raw Jackson `JsonNode` (never directly to a typed DTO/record) and validate in strict contract order:
   1. `!root.isObject()` -> `MALFORMED_JSON`
   2. Required fields (`reportId`, `assetId`, `observedAt`, `lat`, `lon`) missing, `null`, or `""` -> `MISSING_FIELD`
   3. `lat`/`lon` must be JSON numbers (`isNumber()`), finite, `lat in [-90, 90]`, `lon in [-180, 180]` -> `INVALID_COORDINATE`
   4. `observedAt` must be textual ISO-8601 with offset or `Z` (`OffsetDateTime.parse`, normalized to UTC `Instant`) -> `INVALID_TIMESTAMP`
   5. `assetId`/`reportId` textual, **no `.trim()`**, `assetId` matches `^[A-Z0-9][A-Z0-9-]{2,31}$`, `reportId.length() <= 64` -> `INVALID_FIELD`
   - Ignore unknown JSON fields (e.g., `altM`, `meta`).
   - Accept contract-valid anomalies (`(0,0)`, negative `speedKn`, `headingDeg >= 360`, outlier dates such as `1970`/`2031`) to preserve exact API counts, emit structured anomaly warnings/metrics, and normalize heading only on canvas render.
3. **Inline in-memory geofence evaluation (~1 ms/batch):** Before opening a database transaction, evaluate all valid points against the 12 pre-compiled JTS `PreparedGeometry` polygons in JVM memory.
4. **Single atomic DB transaction (Spring `JdbcTemplate`):**
   - Acquire sorted `pg_advisory_xact_lock(hashtext(asset_id))` across distinct `asset_id`s in the batch (guarantees deadlock-free serialization under concurrent batches).
   - **R1 (Idempotency):** Bulk-insert valid reports via PostgreSQL `unnest(...)` with `INSERT INTO reports ... ON CONFLICT (report_id) DO NOTHING RETURNING report_id`. First accepted payload wins; remainder counted as `duplicates`.
   - **R2 (Event-time order):** Bulk-upsert `asset_current` using deterministic `(observed_at, report_id)` ordering. Late reports are stored in `reports` only—they never regress `asset_current` and never trigger alerts.
   - **R3 & R5 (Zone breach alerts & audit):** Evaluate transitions only on reports that advance `asset_current`. Raise an alert only when an asset's current position transitions from outside (or no prior position) to inside a `RESTRICTED` zone (`ADVISORY` zones never raise alerts; staying inside after `RESOLVED` must not re-alert until the asset exits and re-enters). Enforce at most one `OPEN` or `CLAIMED` alert per `(asset_id, zone_id)` via partial unique index `uq_alerts_active`. Insert `OPENED` into `alert_audit` and append a lightweight notification row to `alert_outbox` in the same transaction.
   - **R6 (Bad input isolation & sharded stats):** Bulk-insert invalid lines into `rejected_reports` via parameterized SQL (safely truncated raw line) and increment one of 16 `ingest_stats_buckets` rows to eliminate single-row lock contention on `GET /api/v1/stats`.

### 3.2 Read Path — Map, Track & Alert Queries
- **Viewport snapshots & deltas:** `GET /api/v1/assets` and `GET /api/v1/live/assets` read from `asset_current` (~3,000 rows, indexed on `(lat, lon)` and `updated_at`). Antimeridian bounding boxes (`minLon > maxLon`) translate to `(lon >= :minLon OR lon <= :maxLon)`. Bounded limits (`1..5000`) use a `limit + 1` fetch to compute `truncated` accurately.
- **Asset detail & track history:** `GET /api/v1/assets/{assetId}` reads `asset_current`; `GET /api/v1/assets/{assetId}/track` scans `reports` using composite index `(asset_id, observed_at, report_id)` oldest-first.
- **Alert listing & audit:** `GET /api/v1/alerts` uses keyset cursor pagination over `(opened_at, alert_id)` so traversing `nextCursor` visits every alert exactly once even under concurrent inserts. `GET /api/v1/alerts/{alertId}/audit` returns the chronological audit trail.

### 3.3 Alert Workflow & Cross-Instance Live Push
- **Atomic workflow commands (`claim`, `release`, `resolve`):** Each command locks the alert row via `SELECT ... FOR UPDATE`, validates caller role (`OPERATOR` vs `SUPERVISOR`) and state (`OPEN`/`CLAIMED`/`RESOLVED`), preserves idempotent self-claim/self-resolve (`200` with no new audit or outbox entry), rejects conflicts (`409 ALERT_ALREADY_CLAIMED`, `409 INVALID_STATE`, `403 NOT_ALERT_OWNER`, `400 VALIDATION_FAILED`), writes `alert_audit`, and appends to `alert_outbox` in the same transaction.
- **Cross-instance SSE (`GET /api/v1/live/events`):**
  - Each backend instance polls `alert_outbox` every `200 ms`:
    `SELECT seq, alert_id, event_type FROM alert_outbox WHERE seq > :lastSeq ORDER BY seq LIMIT 500`
  - Matching events are pushed with SSE `id: <seq>` to all local `SseEmitter` connections, accompanied by periodic keep-alive heartbeats.
  - Reconnecting clients send `Last-Event-ID` to replay missed outbox rows (and trigger a TanStack Query `['alerts']` invalidation as a safety net).
  - A periodic cleanup job prunes `alert_outbox` rows older than 24 hours.
  - Because `alert_outbox` uses standard SQL, it is transactional with alert mutations, requires zero extra containers, and is 100% portable to MariaDB.

---

## 4. Locked Technology Stack & Non-Goals

| Layer | Locked Choice | Deliberate Non-Goals |
| :--- | :--- | :--- |
| **Backend Runtime** | Java 21, Spring Boot 3.3 MVC (Tomcat) + Virtual Threads (`spring.threads.virtual.enabled=true`) | No WebFlux / R2DBC, no Spring Cloud, no Spring Batch |
| **Build & Migrations** | Gradle (`./gradlew`), Flyway (`db/migration/V1__init.sql`, `V2__...`) | No Maven, no Hibernate `ddl-auto` |
| **Data Access** | Spring `JdbcTemplate` / `NamedParameterJdbcTemplate` + PostgreSQL 16 | No Spring Data JPA / Hibernate |
| **Geospatial** | JTS (`jts-core`) `PreparedGeometry` in JVM memory from `zones.geojson` | No PostGIS extension |
| **Live Fan-Out** | `alert_outbox` SQL table (200 ms poller) + Spring MVC `SseEmitter` + `Last-Event-ID` | No Redis, no Kafka, no PostgreSQL `LISTEN/NOTIFY` |
| **Auth & Errors** | Spring Security 6 stateless `SecurityFilterChain`, HS256 JWT (`APP_USERS_FILE`), RFC 9457 `ProblemDetail` | No server sessions, no external IdP |
| **Frontend** | React 18, TypeScript (`strict: true`), Vite, CSS Modules (`*.module.css`) + `tokens.css`, `AuthContext`, TanStack Query | No Redux, no runtime CDNs / Google Fonts / external tiles |
| **Map Engine** | Pure HTML5 `<canvas>` (`useRef` + `requestAnimationFrame`), bundled static Natural Earth world land GeoJSON (~100 KB) | No MapLibre / Mapbox / Leaflet, no 3k live markers in React state |

---

## 5. Geospatial Normalization Rules

Zones are static reference polygons loaded from `backend/src/main/resources/data/zones.geojson` at startup and idempotently persisted in `zones`:
- **Winding order:** Normalize clockwise exterior rings (e.g., `Z-02`) to counter-clockwise (RFC 7946 right-hand rule) and interior holes to clockwise.
- **Holes & MultiPolygons:** Preserve interior rings (`Z-03` points inside the hole evaluate as *outside*) and multi-part/concave polygons accurately in JTS `PreparedGeometry`.
- **Antimeridian crossing:** Split polygons crossing `±180°` (e.g., `Z-08`) cleanly along `±180°` into west/east sub-polygons so planar JTS evaluation and `[0, 360)` canvas projection agree with zero wrap artifacts.
- **Zone classification & overlaps:** Evaluate all candidate zones independently and return every matching zone ID. Track all occupied zones for visibility, while raising alerts strictly for `RESTRICTED` zones (`ADVISORY` zones never trigger alerts).

---

## 6. Database Schema & MariaDB Portability Boundary

Core tables (`V1__init.sql`):
- `zones`: `zone_id` PK, `name`, `zone_class` (`RESTRICTED`/`ADVISORY`), normalized GeoJSON.
- `reports`: `report_id` PK, `asset_id`, `kind`, `observed_at` (`timestamptz`), `lat`, `lon`, `speed_kn`, `heading_deg`, `source`, `received_at`; index `(asset_id, observed_at, report_id)`.
- `asset_current`: `asset_id` PK, `report_id`, `observed_at`, `lat`, `lon`, `kind`, `speed_kn`, `heading_deg`, `source`, `zone_ids`, `updated_at`; indexes `(lat, lon)` and `updated_at`.
- `alerts`: `alert_id` PK, `asset_id`, `zone_id`, `status` (`OPEN`/`CLAIMED`/`RESOLVED`), `opened_at`, `trigger_report_id`, `trigger_observed_at`, `claimed_by`, `claimed_at`, `resolved_by`, `resolved_at`, `resolution_note`; partial unique index `uq_alerts_active ON alerts (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED')`; cursor index `(opened_at, alert_id)`.
- `alert_audit`: `id` BIGSERIAL PK, `alert_id` FK, `at`, `actor`, `action`, `from_status`, `to_status`.
- `alert_outbox`: `seq` BIGSERIAL PK, `alert_id`, `event_type`, `created_at`.
- `rejected_reports`: `id` BIGSERIAL PK, `received_at`, `code`, `detail`, `raw_line`.
- `ingest_stats_buckets`: `bucket_id` SMALLINT PK (`0..15`), `received`, `accepted`, `duplicates`, `rejected`.

**MariaDB Portability Boundary:** Only three PostgreSQL-specific constructs are used: `unnest(...)` array binding, `pg_advisory_xact_lock`, and partial unique indexes (`WHERE status IN (...)`). All other components—including `alert_outbox`, keyset cursor pagination, `SELECT ... FOR UPDATE`, and in-memory JTS evaluation—are standard SQL / JVM logic. Porting to MariaDB replaces `unnest` with batched multi-row `INSERT IGNORE`, advisory locks with `GET_LOCK` or ordered `SELECT ... FOR UPDATE` on `asset_current`, and the partial unique index with a generated nullable `active_key` column under a standard unique index.

---

## 7. Frontend Two-Lane Architecture

```text
  Lane 1: Imperative Map Loop (Off-React)          Lane 2: Standard React UI
  ───────────────────────────────────────          ─────────────────────────
  useAssetFeed (500 ms delta poll)                 AuthContext (JWT + role)
    └─► mutable Map in useRef                      TanStack Query (zones, alerts, tracks)
          └─► requestAnimationFrame                useAlertStream (fetch SSE + Last-Event-ID)
                └─► HTML5 <canvas>                 CSS Modules + tokens.css (WCAG 2.1 AA)
```

- **Pure TS Canvas Engine (`frontend/src/map/` — zero React imports):**
  - `projection.ts`: `(lon, lat) <-> (x, y)` camera math in unwrapped `[0, 360)` / `±180°` coordinates + antimeridian `bbox` generation.
  - `renderer.ts`: 4 layers drawn only when dirty: (1) ocean + lat/lon graticule + bundled static Natural Earth land GeoJSON, (2) 12 zones with `'evenodd'` fill for holes and `lon ± 360°` copies, (3) selected asset track polyline, (4) up to 3,000 live directional markers (~2–4 ms/frame).
  - `hitTest.ts`: Fast pointer selection (`< 0.5 ms` across 3,000 assets).
- **SSE & Auth:** Use a lightweight `fetch()` ReadableStream SSE client sending `Authorization: Bearer <token>` and `Last-Event-ID` headers so tokens never appear in URLs or access logs.
- **Conflict & Reconnect UX:** `409` claim/release/resolve responses display an explicit human-readable conflict notice and invalidate `['alerts']`. Stream interruptions show `Reconnecting…`, back off cleanly, and resync alerts + viewport snapshot automatically without page reload.
- **Accessibility (WCAG 2.1 AA):** Keyboard-operable map controls, accessible non-map zone-occupancy & alert tables, throttled `aria-live="polite"` announcements, and high-contrast tokens in `tokens.css`.

---

## 8. Observability, Logging & Performance Measurement

### 8.1 Server Logging (Stdout Only, Non-Blocking)
- Every container logs to stdout/stderr (no local log files inside containers); `deploy/docker-compose.yml` configures Docker log rotation (`max-size: "10m"`, `max-file: "3"`).
- **Inspecting logs:** Use `docker compose -f deploy/docker-compose.yml logs -f` (or target `backend-1 backend-2`, `nginx`, `postgres`).
- **Structured JSON & MDC:** `logstash-logback-encoder` wrapped in Logback `AsyncAppender` (`neverBlock="true"`, `queueSize="1024"`). Nginx injects and logs `X-Request-Id: $request_id`; the first Spring Servlet filter binds `requestId`, `instanceId` (`HOSTNAME`), and post-auth `user` to MDC and always clears MDC in `finally`. Never log tokens, passwords, or `users.json`.
- **Hot-path discipline:** Never log per ping inside ingest loops—emit one batch summary log (`batchSize`, `accepted`, `duplicates`, `rejected`, `alertsOpened`, `durationMs`, `requestId`).

### 8.2 Internal Micrometer Metrics vs. Client Benchmark Harness
- **Official performance proof (End-to-End):** A zero-dependency Python benchmark script (`scripts/bench.py` working alongside 4-connection parallel ingest) measures true client-observed throughput (`>= 2,000 lines/sec`) and viewport bbox latency (`p50`/`p95`/`p99`, target `p95 <= 100 ms`) across Nginx -> Backends -> PostgreSQL.
- **Internal live diagnostics (Server-Side):** Spring Boot Actuator + Micrometer (`micrometer-registry-prometheus`) runs in memory on internal management port `:8081` (blocked at Nginx `:8080`, queried on demand via `docker compose exec backend-1 curl -s http://localhost:8081/actuator/prometheus`). No Prometheus/Grafana containers are deployed.
  - Built-in metrics: `http.server.requests` (`0.5, 0.95, 0.99` percentiles), HikariCP pool gauges (`hikaricp.connections.active`, `pending`).
  - Custom metrics: `telemetry.ingest.lines` (`outcome=accepted|duplicate|rejected`), `telemetry.ingest.batch.duration`, `alerts.transitions` (`action=opened|claimed|released|resolved|conflict`), `alerts.outbox.lag`, `sse.connections.active`, `geofence.eval.duration`.

### 8.3 Dev-Gated Frontend Logging
- Browser logging goes through `frontend/src/utils/logger.ts`:
  - `logger.debug` / `logger.info` execute **only** when `import.meta.env.DEV || import.meta.env.VITE_DEBUG_LOGS === 'true'` and are silenced in production builds.
  - `logger.warn` / `logger.error` are reserved strictly for unexpected runtime failures and never emit credentials, JWTs, or per-frame ticks.

---

## 9. 5-Tier Verification & Testability Matrix

| Tier | Tooling | What It Proves | Required Gate |
| :--- | :--- | :--- | :--- |
| **1. Unit** | JUnit 5, Vitest, ArchUnit, Spotless | JTS edge cases (`Z-02`/`Z-03`/`Z-08`/overlaps), NDJSON validator, canvas projection/hit-test, RFC 9457 parser, strict SOLID package boundaries | Every PR (`< 5 s`) |
| **2. Real-DB Integration & Concurrency** | Spring Boot Test + Testcontainers (`postgres:16-alpine`) + `CountDownLatch` | Flyway migrations, falsifiable parallel R1–R6 race suites (8-thread batch ingest, 10-thread `/claim` race), `alert_outbox` `Last-Event-ID` replay, CR-1 mixed-version schema safety | Every backend PR (`15–45 s`) |
| **3. Multi-Instance & Load** | Docker Compose + 4-stream ingest + `scripts/bench.py` (Python stdlib) | Cross-instance SSE delivery (`backend-1` write -> `backend-2` SSE), `>= 2,000 lines/sec` sustained ingest, `p95 <= 100 ms` bbox queries under live ingest, live rolling upgrade | Track A+C integration & release tags |
| **4. E2E, A11y & Air-Gap** | Playwright + `@axe-core/playwright` | Login, live `<canvas>` rendering, `409` conflict UX, SSE reconnect after backend stop/start without reload, zero external network requests, zero uncaught console errors, `< 200 ms` long tasks, WCAG 2.1 AA | Track B integration & release tags |
| **5. Clean-Room Offline Smoke** | `scripts/offline_smoke.sh` + `docker load` (network disabled) | Purged local images, alternate `users.json`, fresh `v1.1.0` boot, `v1.0.0 -> v1.1.0` rolling upgrade, `SHA256SUMS` & `< 2 GB` file check | Final release gate |
