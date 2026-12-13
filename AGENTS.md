# Repository Agent Guide (`geofence-telemetry`)

## Project Overview

Multi-instance geospatial asset-tracking and restricted-zone alerting platform with an offline React console and air-gapped Docker Compose delivery (`linux/amd64`).

Follow all conventions in `.agents/rules/` strictly. Keep all repository names, docs, code, and commit messages neutral, never commit secrets or user files, and keep commits small and incremental (never squash).

## Repository Layout

- `api/openapi.yaml` — Authoritative API contract (`1.0.0` for `v1.0.0`, updated to `1.1.0` for CR-1).
- `backend/` — Java 21, Spring Boot 3 (Maven), Flyway, Spring JDBC, JTS (`jts-core`), stateless HMAC-SHA256 bearer auth.
- `frontend/` — React 18 + TypeScript (`strict: true`) + Vite; zero runtime external requests; custom HTML5 `<canvas>` map in unwrapped `[0, 360)` Pacific coordinates.
- `deploy/` — `docker-compose.yml`, `nginx.conf`, `.env.example`, `users.example.json`, and `build-bundle.sh`.
- `docs/` — `CR-1.md` (<= 2 pages) and `RUNBOOK.md` (1 page).
- `INSTALL.md` — Air-gapped install and rolling-upgrade instructions (also copied into offline bundle).

## Locked Architectural Decisions

1. **No external broker/cache:** Use PostgreSQL 16 (`postgres:16-alpine`) for state, concurrency locks, and `LISTEN/NOTIFY` across 2 backend instances.
2. **No PostGIS:** Zones are static reference data (`zones.geojson`). Normalize clockwise exterior rings (e.g., `Z-02`) to CCW and split antimeridian-crossing polygons (e.g., `Z-08`) at ±180° at load time; store normalized GeoJSON in `zones` and evaluate containment in memory with JTS `PreparedGeometry`.
3. **Hot-path JDBC:** Use Spring `JdbcTemplate` with PostgreSQL `unnest(...)` bulk SQL (no per-row JPA saves) to sustain >= 2,000 lines/sec ingest across 4 parallel connections.
4. **Concurrency & Deadlock Safety:**
    - R1: `reports.report_id` PK + `INSERT ... ON CONFLICT (report_id) DO NOTHING RETURNING report_id` (first accepted wins, even on conflicting duplicate payloads).
    - R2: Deterministic ordering `(observed_at, report_id)` under sorted `pg_advisory_xact_lock(hashtext(asset_id))`.
    - R3: Partial unique index `ON alerts (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED')`.
    - R4/R5: `SELECT ... FOR UPDATE` on `alerts` + transactional `alert_audit` insert in `@Service`.
    - R6: Per-line validation before DB writes; bulk insert rejections into `rejected_reports` via parameterized SQL; sharded `ingest_stats_buckets` (16 rows) for `/api/v1/stats`.
5. **Strict NDJSON Validation & Upstream Data Rules:**
    - Parse every non-empty line to a raw Jackson `JsonNode` (never directly to a DTO/record) and validate in contract order:
        1. `!root.isObject()` (invalid/truncated JSON, HTML errors, strings like `"heartbeat"`, arrays `[1,2,3]`) -> `MALFORMED_JSON`.
        2. Required fields (`reportId`, `assetId`, `observedAt`, `lat`, `lon`) missing, `null`, or empty string `""` -> `MISSING_FIELD`.
        3. `lat`/`lon`: require `node.isNumber()` (reject strings like `"34.51601"`, booleans, objects, arrays), finite, `lat ∈ [-90, 90]`, `lon ∈ [-180, 180]` -> `INVALID_COORDINATE`.
        4. `observedAt`: require `node.isTextual()` (reject numeric epoch-ms values), parse strictly with `OffsetDateTime.parse()` (accept `Z` and offsets like `+04:00`; reject naive timestamps), normalize to UTC `Instant` -> `INVALID_TIMESTAMP`.
        5. `assetId`/`reportId`: require `node.isTextual()`, **do not `.trim()`**, `assetId` matches `^[A-Z0-9][A-Z0-9-]{2,31}$`, `reportId.length() <= 64` -> `INVALID_FIELD`.
    - Ignore unknown JSON fields (e.g., `altM`, `meta`).
    - Accept contract-valid anomalies (`(0,0)`, negative `speedKn`, `headingDeg >= 360`, `1970`/`2031` timestamps) to preserve exact API counts, emit structured anomaly warnings/metrics, and normalize heading (`((h % 360) + 360) % 360`) only when rendering on canvas.
    - Support antimeridian `bbox` queries (`minLon > maxLon`) on `GET /api/v1/assets`.
6. **Live Console Sync:** 500 ms delta polling for assets into an off-React `Map` rendered on `<canvas>` via `requestAnimationFrame` + SSE (`LISTEN/NOTIFY`) for alerts with full snapshot resync on reconnect.

## Standard Commands

- Backend build & tests: `cd backend && ./mvnw verify`
- Frontend typecheck, test & build: `cd frontend && npm ci && npm run typecheck && npm test && npm run build`
- Local full stack: `docker compose -f deploy/docker-compose.yml up --build`
- Offline bundle (`linux/amd64`): `./deploy/build-bundle.sh`

## Vertical Implementation Slices (Commit After Each Verified Slice)

1. Scaffold `backend/` (Maven, Flyway `V1__init.sql`, structured JSON logging + `X-Request-Id`, RFC 9457 global exception handler, `/health`, stateless JWT auth loading mounted users JSON).
2. Zones loader (normalize `Z-02` CCW, split `Z-08` at ±180°, JTS `PreparedGeometry` + `GET /api/v1/zones` + unit tests for holes/overlaps/antimeridian/MultiPolygon/concave).
3. Batch ingest (`POST /api/v1/reports/batch`), R1/R2/R3/R5/R6 enforcement, `GET /api/v1/stats`, and multi-threaded Testcontainers tests proving R1–R6.
4. Read & alert workflow endpoints (`GET /api/v1/assets` with antimeridian bbox, `/{assetId}`, `/track`, `GET /api/v1/alerts` keyset cursor, `/audit`, `/claim`, `/release`, `/resolve`) + parallel claim race test (R4/R5).
5. Live sync endpoints (`GET /api/v1/live/assets`, SSE `GET /api/v1/live/events` via PG `LISTEN/NOTIFY`) + Nginx load balancer across 2 backend instances.
6. Offline React + strict TypeScript console (`<canvas>` map, heading arrows, zones, asset detail/track, WCAG 2.1 AA alert panel + non-map zone table, `409` race messaging, 30s reconnect).
7. Benchmark with `replay.py` (4 connections max speed & 5x UI profile), verify zero external calls, **tag `v1.0.0`**.
8. CR-1 (`v1.1.0`): zero-downtime `sourceType` expand/contract migrations, track filter, UI badge, `openapi.yaml` `1.1.0`, `docs/CR-1.md`, `docs/RUNBOOK.md`, `INSTALL.md`, `README.md`, `linux/amd64` offline bundle + `SHA256SUMS`, **tag `v1.1.0`**.
