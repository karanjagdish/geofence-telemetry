# Repository Agent Guide (`geofence-telemetry`)

## Project Overview

Multi-instance geospatial asset-tracking and restricted-zone alerting platform with an offline React console and air-gapped Docker Compose delivery (`linux/amd64`).

Read `docs/ARCHITECTURE.md` and follow all conventions in `.agents/rules/` (including `.agents/rules/04-coding-standards.md`) strictly before writing code or opening a pull request. Keep all repository names, docs, code, and commit messages neutral, never commit secrets or live user files, and keep commits small and incremental (never squash).

## Repository Layout

- `api/openapi.yaml` — Authoritative API contract (`1.0.0` for `v1.0.0`, updated to `1.1.0` for CR-1).
- `docs/` — `ARCHITECTURE.md` (authoritative design spec), `CR-1.md` (<= 2 pages), and `RUNBOOK.md` (1 page).
- `.agents/rules/` — Mandatory backend, frontend, delivery/security, and SOLID coding rules.
- `backend/` — Java 21, Spring Boot 3.3 MVC + Virtual Threads, Gradle (`./gradlew`), Flyway, Spring `JdbcTemplate` (zero JPA/Hibernate), JTS (`jts-core`), stateless HMAC-SHA256 bearer auth, internal Actuator/Micrometer (`:8081`).
- `frontend/` — React 18 + TypeScript (`strict: true`) + Vite + CSS Modules (`*.module.css`) + `tokens.css` + TanStack Query; zero runtime external requests; pure HTML5 `<canvas>` map with bundled static Natural Earth land GeoJSON in unwrapped `[0, 360)` Pacific coordinates; dev-gated `src/utils/logger.ts`.
- `deploy/` — `docker-compose.yml`, `nginx.conf`, `env.example`, `users.example.json`, `sql/cr1-*.sql` (CR-1 operator scripts), and `build-bundle.sh`.
- `scripts/` — Zero-dependency Python benchmark harness (`bench.py`) and clean-room offline smoke script (`offline_smoke.sh`).
- `INSTALL.md` — Air-gapped install and rolling-upgrade instructions (also copied into offline bundle).

## Locked Architectural Decisions

1. **No external broker/cache:** Use PostgreSQL 16 (`postgres:16-alpine`) for durable state, transactional locks, and a DB-agnostic `alert_outbox` table polled every 200 ms across 2 backend instances for cross-instance SSE fan-out with `Last-Event-ID` replay.
2. **No PostGIS:** Zones are static reference data (`backend/src/main/resources/data/zones.geojson`). Normalize clockwise exterior rings (e.g., `Z-02`) to CCW, preserve holes (e.g., `Z-03`), and split antimeridian-crossing polygons (e.g., `Z-08`) at ±180° at load time; persist normalized GeoJSON in `zones` and evaluate containment in memory with JTS `PreparedGeometry`. Only `RESTRICTED` zones raise alerts (`ADVISORY` zones never raise alerts).
3. **Hot-path JDBC (zero JPA/Hibernate):** Use Spring `JdbcTemplate` / `NamedParameterJdbcTemplate` with PostgreSQL `unnest(...)` bulk SQL to sustain >= 2,000 lines/sec ingest across 4 parallel connections.
4. **Concurrency & Deadlock Safety (R1–R6):**
   - R1: `reports.report_id` PK + `INSERT ... ON CONFLICT (report_id) DO NOTHING RETURNING report_id` (first accepted wins, even on conflicting duplicate payloads).
   - R2: Deterministic ordering `(observed_at, report_id)` under sorted `pg_advisory_xact_lock(hashtext(asset_id))`.
   - R3: Partial unique index `uq_alerts_active ON alerts (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED')`; alert only on outside-to-inside transition into a `RESTRICTED` zone (staying inside after `RESOLVED` does not re-alert until exit + re-entry).
   - R4/R5: `SELECT ... FOR UPDATE` on `alerts` + transactional `alert_audit` and `alert_outbox` writes in `@Service`.
   - R6: Strict per-line validation before DB writes; bulk insert rejections into `rejected_reports` via parameterized SQL; sharded `ingest_stats_buckets` (16 rows) for `/api/v1/stats`.
5. **Strict NDJSON Validation & Upstream Data Rules:**
   - Parse every non-empty line to a raw Jackson `JsonNode` (never directly to a DTO/record) and validate in contract order:
     1. `!root.isObject()` (invalid/truncated JSON, HTML errors, strings like `"heartbeat"`, arrays `[1,2,3]`) -> `MALFORMED_JSON`.
     2. Required fields (`reportId`, `assetId`, `observedAt`, `lat`, `lon`) missing, `null`, or empty string `""` -> `MISSING_FIELD`.
     3. `lat`/`lon`: require `node.isNumber()` (reject strings like `"34.51601"`, booleans, objects, arrays), finite, `lat in [-90, 90]`, `lon in [-180, 180]` -> `INVALID_COORDINATE`.
     4. `observedAt`: require `node.isTextual()` (reject numeric epoch-ms values), parse strictly with `OffsetDateTime.parse()` (accept `Z` and offsets like `+04:00`; reject naive timestamps), normalize to UTC `Instant` -> `INVALID_TIMESTAMP`.
     5. `assetId`/`reportId`: require `node.isTextual()`, **do not `.trim()`**, `assetId` matches `^[A-Z0-9][A-Z0-9-]{2,31}$`, `reportId.length() <= 64` -> `INVALID_FIELD`.
   - Ignore unknown JSON fields (e.g., `altM`, `meta`).
   - Accept contract-valid anomalies (`(0,0)`, negative `speedKn`, `headingDeg >= 360`, `1970`/`2031` timestamps) to preserve exact API counts, emit structured anomaly warnings/metrics, and normalize heading (`((h % 360) + 360) % 360`) only when rendering on canvas.
   - Support antimeridian `bbox` queries (`minLon > maxLon`) on `GET /api/v1/assets` and `GET /api/v1/live/assets`.
6. **Live Console Sync & Air-Gap:** 500 ms delta polling (`GET /api/v1/live/assets`) into an off-React `useRef` `Map` rendered on pure `<canvas>` via `requestAnimationFrame` + `fetch()` streaming SSE (`GET /api/v1/live/events`) carrying `Authorization: Bearer` and `Last-Event-ID` with TanStack Query snapshot resync on reconnect. Zero external runtime network calls.
7. **Observability & Logging:** Structured JSON stdout logs via Logback `AsyncAppender` (`neverBlock="true"`) with `X-Request-Id` / `instanceId` MDC correlation (log once per batch, never per ping); internal Actuator + Micrometer (`/actuator/prometheus`) on port `8081` blocked at Nginx; zero-dependency Python `scripts/bench.py` for end-to-end throughput/p95 proof; dev-gated `frontend/src/utils/logger.ts`.

## Standard Commands

- Backend build, ArchUnit, Spotless & Testcontainers tests: `cd backend && ./gradlew check`
- Frontend typecheck, lint, unit tests & production build: `cd frontend && npm ci && npm run verify`
- Local full stack: `docker compose -f deploy/docker-compose.yml up --build`
- End-to-end ingest & read p95 benchmark: `python3 scripts/bench.py`
- Offline bundle (`linux/amd64`): `./deploy/build-bundle.sh`

## Delivery Sequence (Tracked via GitHub Issues)

1. Lock architecture spec (`docs/ARCHITECTURE.md`), sync guides, and add SOLID standards (`.agents/rules/04-coding-standards.md`).
2. Backend scaffold: Gradle, Flyway `V1__init.sql`, `AsyncAppender` JSON MDC logging, Actuator/Micrometer (`:8081`), RFC 9457 global exception handler, `/health`, stateless JWT auth (`APP_USERS_FILE`), ArchUnit & Spotless.
3. Zones loader: normalize `Z-02` CCW, preserve `Z-03` holes, split `Z-08` at ±180°, JTS `PreparedGeometry`, `GET /api/v1/zones` + unit/integration tests.
4. Batch ingest (`POST /api/v1/reports/batch`), R1/R2/R3/R5/R6 enforcement, `GET /api/v1/stats`, and parallel Testcontainers concurrency suite.
5. Read & alert workflow endpoints (`GET /api/v1/assets` with antimeridian bbox, `/{assetId}`, `/track`, `GET /api/v1/alerts` keyset cursor, `/audit`, `/claim`, `/release`, `/resolve`) + parallel claim race test (R4/R5).
6. Cross-instance live sync (`GET /api/v1/live/assets`, `GET /api/v1/live/events` via `alert_outbox` 200 ms poller + `Last-Event-ID`) + Python `scripts/bench.py` harness.
7. Frontend Track (parallel): Vite React 18 + strict TS + CSS Modules + TanStack Query + pure `<canvas>` map (Natural Earth landmass, 3k assets, 12 zones) -> Alert workflow (`409` UX), asset inspector, `fetch` SSE reconnect, WCAG 2.1 AA, and Playwright + `axe-core` E2E.
8. Infrastructure Track (parallel after scaffold): `linux/amd64` Dockerfiles, hardened `deploy/docker-compose.yml`, SSE-safe `nginx.conf`, and `deploy/build-bundle.sh`. Tag **`v1.0.0`** once all tiers pass.
9. CR-1 (`v1.1.0`): zero-downtime `sourceType` expand/contract migration (`V2__add_source_type.sql`), mixed-version compatibility, `openapi.yaml` `1.1.0`, track filter & UI badge, live rolling-upgrade verification.
10. Operational docs (`docs/CR-1.md`, `docs/RUNBOOK.md`, `INSTALL.md`, `README.md`), clean-room air-gapped smoke test, and **`v1.1.0`** release bundle + `SHA256SUMS`.
