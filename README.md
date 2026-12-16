# Geofence Telemetry

Real-time geospatial asset tracking and restricted-area alerting system with an offline-first React console and air-gapped Docker Compose delivery.

## Architecture Overview

- **Backend (`backend/`):** Java 21, Spring Boot 3.3 (Virtual Threads), Spring `JdbcTemplate`, Flyway migrations, JTS `PreparedGeometry` zone engine, stateless HS256 JWT + RBAC, RFC 9457 `application/problem+json` errors, structured JSON MDC logging (`AsyncAppender`), and internal Actuator/Micrometer on `:8081`.
- **Database:** PostgreSQL 16 (`postgres:16.6-alpine`) enforcing idempotent ingest (`R1`), event-time ordering (`R2`), single active alert per `(asset_id, zone_id)` (`R3`), atomic `claim`/`release`/`resolve` (`R4`), transactional audit trail (`R5`), bad-input isolation (`R6`), and cross-instance `alert_outbox` SSE fan-out.
- **Frontend (`frontend/`):** React 18, TypeScript (`strict`), Vite, CSS Modules + WCAG 2.1 AA tokens, TanStack Query, pure HTML5 `<canvas>` map engine with bundled Natural Earth land data (zero external runtime network requests), and fetch-based SSE with `Last-Event-ID` reconnect.
- **Edge & Delivery (`deploy/`):** Unprivileged Nginx reverse proxy (`:8080`) load-balancing `backend-1` and `backend-2` with unbuffered SSE and `non_idempotent` failover, hardened `linux/amd64` Docker Compose stack, and an air-gapped offline bundle builder.

See [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md), [`docs/CR-1.md`](docs/CR-1.md), [`docs/RUNBOOK.md`](docs/RUNBOOK.md), [`INSTALL.md`](INSTALL.md), and [`api/openapi.yaml`](api/openapi.yaml) for full design, operations, and contract details.

### Five Most Important Architectural Decisions & Trade-Offs

1. **PostgreSQL 16 as single stateful engine (rejected: Redis, Kafka, or PostGIS):** Keeps the air-gapped 2-vCPU / 6-GB host to 3 container images (`postgres`, `backend` x2, `nginx`), eliminates cross-system dual-write failure modes, and uses `pg_advisory_xact_lock` + `alert_outbox` (200 ms poller with `Last-Event-ID` replay) for durable cross-instance SSE fan-out.
2. **In-memory JTS `PreparedGeometry` over PostGIS:** The 12 static reference zones are normalized once at startup and evaluated in JVM memory (~1 ms/batch) prior to opening a DB transaction, keeping hot-path `JdbcTemplate` bulk SQL free of spatial extension dependencies and simplifying portability.
3. **Spring `JdbcTemplate` + `unnest(...)` over JPA/Hibernate:** Avoids ORM entity-lifecycle overhead on 1,000-line NDJSON batches and gives exact control over `INSERT ... ON CONFLICT DO NOTHING RETURNING`, `(observed_at, report_id)` event-time upserts, and `SELECT ... FOR UPDATE` alert locking.
4. **Two-lane frontend (`useRef` + `<canvas>` + React UI) over DOM/SVG markers or external map tiles:** Up to 3,000 live moving markers update off-React at 500 ms intervals and render via `requestAnimationFrame` on a `<canvas>` backed by bundled Natural Earth land geometry (zero external requests, `< 200 ms` tasks), while TanStack Query and CSS Modules drive alert workflows and WCAG 2.1 AA tables.
5. **Expand/contract schema evolution + Nginx `non_idempotent` failover over maintenance-window upgrades:** Adding nullable `source_type` with `CHECK (...) NOT VALID` allows `v1.0.0` and `v1.1.0` backends to run concurrently behind Nginx, while `proxy_next_upstream ... non_idempotent` (safe because ingest is `R1`-idempotent) lets rolling container restarts complete with zero dropped requests.

---

## Core Invariants (`R1`–`R6`) & Verification Matrix

| Rule | Guarantee | Enforcement Mechanism | Automated Proof |
| :--- | :--- | :--- | :--- |
| **R1** | Idempotent ingest (first-accepted wins) | `reports.report_id` primary key + `INSERT ... ON CONFLICT (report_id) DO NOTHING RETURNING report_id` inside `IngestService` | `IngestIntegrationTest` (duplicate + conflicting-payload & parallel batch race tests against PG 16) |
| **R2** | Event-time ordering (`asset_current` never regresses) | Sorted `pg_advisory_xact_lock(hashtext(asset_id))` + conditional upsert comparing `(observed_at, report_id)` | `IngestIntegrationTest` (out-of-order late pings + multi-threaded same-asset race tests) |
| **R3** | Single active alert per `(asset_id, zone_id)` & outside-to-inside re-entry | Partial unique index `uq_alerts_active (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED')` + previous-zone transition check under per-asset advisory lock | `IngestIntegrationTest` (duplicate-entry, stay-inside, resolve-then-re-enter, and concurrent entry tests) |
| **R4** | Atomic alert workflow (`claim` / `release` / `resolve`) & conflict handling | `SELECT ... FOR UPDATE` row lock on `alerts` + strict state/role guards returning `409 ALERT_ALREADY_CLAIMED` / `INVALID_TRANSITION` | `AssetAndAlertWorkflowIntegrationTest` (multi-threaded simultaneous claim race + role-gated release/resolve tests) & Playwright two-context `409` E2E test |
| **R5** | Transactional audit trail & cross-instance event durability | `alert_audit` and `alert_outbox` inserted in the exact same PostgreSQL transaction as every `alerts` state change | `AssetAndAlertWorkflowIntegrationTest` & `LiveSyncIntegrationTest` (verifies atomic audit rows + `Last-Event-ID` SSE replay) |
| **R6** | Bad-input isolation without aborting valid batch records | `StrictNdjsonReportValidator` parses each line via raw `JsonNode`, routes invalid lines to `rejected_reports`, and commits valid lines in the same `200 OK` batch | `StrictNdjsonReportValidatorTest` & `IngestIntegrationTest` (mixed valid/malformed/out-of-range/naive-timestamp NDJSON batches) |

---

## Upstream Telemetry & `zones.geojson` Data-Defect Audit

Both the zone dataset (`backend/src/main/resources/data/zones.geojson`) and telemetry ingest pipeline (`StrictNdjsonReportValidator` + R1–R6 persistence) explicitly handle real-world geospatial and feed defects:

- **Geospatial anomalies in `zones.geojson` (12 zones, `Z-01`..`Z-12`):**
  - **Reversed winding order (`Z-02` Bravo Corridor):** Clockwise exterior ring normalized to counter-clockwise (RFC 7946) by `ZoneGeoJsonNormalizer`.
  - **Interior hole (`Z-03` Charlie Basin):** Exterior ring oriented CCW and interior cutout preserved CW so coordinates inside the hole evaluate as *outside*.
  - **Antimeridian crossing (`Z-08` Hotel Line):** Spans `179.3°` to `-179.4°`; unwrapped to `[0, 360)` and split cleanly along `±180°` into a valid west/east `MultiPolygon` for planar JTS containment and `[0, 360)` canvas projection.
  - **Overlapping, concave, multi-part, small, and non-alerting zones:** Overlapping restricted zones (`Z-04` & `Z-05`), `MultiPolygon` (`Z-06`), concave L-shape (`Z-07`), small `0.03°` box (`Z-11`), and `ADVISORY` zones (`Z-09`, `Z-10`) are all evaluated independently—all occupied zones appear in `zoneIds`, while only `RESTRICTED` zones trigger alerts.
- **Telemetry feed defects enforced by R1–R6 & strict `JsonNode` validation:**
  - **Malformed / non-object lines (`MALFORMED_JSON`):** Truncated JSON, HTML error pages, arrays (`[1,2,3]`), and scalar strings (`"heartbeat"`) are isolated in `rejected_reports` (`R6`) while valid lines in the same batch return `200 OK`.
  - **Schema & type violations (`MISSING_FIELD`, `INVALID_COORDINATE`, `INVALID_TIMESTAMP`, `INVALID_FIELD`):** Rejects `null`/empty required fields, stringified/boolean/out-of-range coordinates, numeric epoch timestamps or naive ISO timestamps without offset/`Z`, and untrimmed or pattern-invalid `assetId`/`reportId` values.
  - **Duplicate & conflicting `reportId`s (`R1`):** `INSERT ... ON CONFLICT (report_id) DO NOTHING RETURNING report_id` guarantees first-accepted wins even when duplicate IDs carry altered coordinates.
  - **Out-of-order / late reports (`R2`) & re-entry semantics (`R3`):** Sorted `pg_advisory_xact_lock(hashtext(asset_id))` + `(observed_at, report_id)` comparison ensures late pings are archived in `reports` without regressing `asset_current` or raising false alerts; partial unique index `uq_alerts_active` + outside-to-inside transition check prevents duplicate or premature re-alerts after `RESOLVED`.
  - **Contract-valid anomalies:** `(0, 0)` coordinates, negative `speedKn`, `headingDeg >= 360`, and outlier years (`1970`/`2031`) are accepted to preserve exact API totals, flagged via `telemetry.ingest.anomalies` + structured warning logs, and headings are normalized only during `<canvas>` rendering.

---

## Developer Quickstart

### Prerequisites

- Docker Desktop / Docker Engine with Compose v2 and Buildx (`linux/amd64` target)
- Java 21 (for local Gradle runs)
- Node.js 22+ and npm (for local frontend & Playwright runs)
- Python 3 (stdlib only, for `scripts/bench.py`)

---

### 1. Run the Full 4-Container Stack Locally

1. Create a local environment file from the template (never commit `deploy/.env`):

```bash
cp deploy/.env.example deploy/.env
sed -i.bak "s/^JWT_SECRET=.*/JWT_SECRET=$(openssl rand -hex 32)/" deploy/.env && rm deploy/.env.bak
```

> The backends refuse to start while `JWT_SECRET` still holds the `CHANGE_ME` placeholder, so the second line replaces it with a random 64-character secret. Also set `POSTGRES_PASSWORD` in `deploy/.env`. The default `USERS_FILE=./users.example.json` mounts sample `INGEST`, `OPERATOR`, and `SUPERVISOR` accounts read-only into both backend containers.

2. Build and start `postgres`, `backend-1`, `backend-2`, and `nginx`:

```bash
docker compose -f deploy/docker-compose.yml build backend-1 nginx
docker compose -f deploy/docker-compose.yml up -d --no-build
```

> **Why build `backend-1` and `nginx` first?** Both `backend-1` and `backend-2` share the same `geofence-backend:${BACKEND_1_TAG}` image. Building `backend-1` once avoids running two identical parallel Gradle builds during `up --build`, while `up -d --no-build` starts all four services cleanly. Standard `docker compose -f deploy/docker-compose.yml up -d --build` also works when you want a single command.

3. Verify all 4 containers are healthy and reachable through Nginx:

```bash
docker compose -f deploy/docker-compose.yml ps
curl -i http://localhost:8080/health
```

4. Open the operator console at **`http://localhost:8080`** and sign in with `op01` / `CHANGE_ME_OPERATOR_1_PASSWORD` (or `sup01` / `CHANGE_ME_SUPERVISOR_PASSWORD` from `deploy/users.example.json`).

---

### 2. Rebuilding After Local Changes

- **After backend code changes** (rebuilds the shared backend image once, recreates both `backend-1` and `backend-2`, and refreshes Nginx upstream IPs):

```bash
docker compose -f deploy/docker-compose.yml build backend-1
docker compose -f deploy/docker-compose.yml up -d --no-build
docker compose -f deploy/docker-compose.yml exec -T nginx nginx -s reload
```

- **After `deploy/nginx.conf` changes only** (bind-mounted read-only, so reload Nginx directly):

```bash
docker compose -f deploy/docker-compose.yml exec -T nginx nginx -t
docker compose -f deploy/docker-compose.yml exec -T nginx nginx -s reload
```

- **After frontend code changes:**

```bash
docker compose -f deploy/docker-compose.yml build nginx
docker compose -f deploy/docker-compose.yml up -d --no-build
```

---

### 3. Local Test & Quality Gates

#### Backend (Spotless, ArchUnit, Unit Tests, Testcontainers PG 16)

```bash
cd backend && ./gradlew clean check
```

#### Frontend (TypeScript, ESLint, Vitest, Production Vite Build)

```bash
cd frontend && npm run verify
```

#### Frontend Dev Server (Hot Reload)

```bash
# Against a running local backend on :8080
cd frontend && npm run dev

# Standalone with dev-only in-browser mocks
cd frontend && VITE_USE_MOCKS=true npm run dev
```

---

### 4. End-to-End Verification & Benchmarking

Run these against the live 4-container Docker Compose stack on `http://localhost:8080`:

#### Throughput & Viewport Read Latency Benchmark

Uses Python 3 stdlib only (no `pip install` required). Sends 40 batches x 500 lines (20,000 lines) across 4 parallel connections while running 200 concurrent normal and antimeridian `GET /api/v1/assets?bbox=...` queries:

```bash
python3 scripts/bench.py \
  --base-url http://localhost:8080 \
  --ingest-pass CHANGE_ME_INGEST_PASSWORD \
  --operator-pass CHANGE_ME_OPERATOR_1_PASSWORD
```

> Tip: Close active browser tabs before recording benchmark numbers so the browser's 500 ms live feed polling does not contend with local Docker CPU limits.

#### Live Playwright + `@axe-core/playwright` E2E Suite

Run after `scripts/bench.py` (which seeds live assets and `OPEN` alerts for the workflow tests):

```bash
cd frontend && \
  E2E_BASE_URL=http://localhost:8080 \
  E2E_OP1_PASS=CHANGE_ME_OPERATOR_1_PASSWORD \
  E2E_SUP_PASS=CHANGE_ME_SUPERVISOR_PASSWORD \
  npm run test:e2e
```

---

### 5. Observability & Diagnostics

- **Follow structured JSON logs across services:**

```bash
docker compose -f deploy/docker-compose.yml logs -f backend-1 backend-2 nginx
```

- **Verify internal Prometheus metrics on `:8081` (blocked externally at `:8080`):**

```bash
# External access must return 404
curl -i http://localhost:8080/actuator/prometheus

# Internal container access returns Micrometer/Prometheus metrics
docker compose -f deploy/docker-compose.yml exec -T backend-1 \
  curl -fsS http://localhost:8081/actuator/prometheus | head -n 20
```

---

### 6. Build the Air-Gapped Offline Bundle (`linux/amd64`)

Packages `geofence-backend:<ver>`, `geofence-frontend:<ver>`, and `postgres:16.6-alpine` as compressed `.tar.gz` archives alongside `docker-compose.yml`, `nginx.conf`, `.env.example`, `users.example.json`, `INSTALL.md`, and `SHA256SUMS` into `dist-bundle/` (git-ignored):

```bash
# Build both v1.0.0 and v1.1.0 into dist-bundle/ for clean-room install & rolling upgrade
./deploy/build-bundle.sh 1.0.0
./deploy/build-bundle.sh 1.1.0

# Verify the offline bundle end-to-end (fresh v1.1.0 boot + v1.0.0 -> v1.1.0 rolling upgrade)
./scripts/offline_smoke.sh --bundle-dir dist-bundle --purge-images
```

See [`INSTALL.md`](INSTALL.md) for the step-by-step target-host installation and rolling-upgrade procedure.

---

### 7. Teardown & Cleanup

```bash
# Stop containers and remove the local PostgreSQL volume
docker compose -f deploy/docker-compose.yml down -v

# Remove temporary local secrets file when finished
rm -f deploy/.env
```

---

## Automated Test, Query-Plan & Performance Evidence

Verified against PostgreSQL 16 and the 4-container `linux/amd64` Docker Compose stack:

- **Backend (`cd backend && ./gradlew clean check`):** **93 tests, 0 failures** (Spotless formatting, ArchUnit architectural boundary rules, JUnit 5 unit tests for `ZoneGeoJsonNormalizer`/`JtsGeofenceEvaluator`/`StrictNdjsonReportValidator`, and Testcontainers PG 16 concurrency & integration suites covering multi-threaded R1–R6 races, `alert_outbox` `Last-Event-ID` replay, and `MixedVersionCr1IntegrationTest`).
- **Frontend (`cd frontend && npm run verify`):** **13 test files, 33 Vitest unit/hook/component tests passing**, strict `tsc --noEmit`, ESLint, and production Vite bundle build.
- **Playwright + `@axe-core/playwright` E2E (`npm run test:e2e`):** **6/6 E2E journeys passing** against the live Compose stack:
  1. Login & initial canvas rendering of all 12 zones and live assets.
  2. Alert workflow (`claim -> release -> claim -> resolve`) and two-context `409 ALERT_ALREADY_CLAIMED` conflict recovery.
  3. Live SSE outage/restore resilience (`/api/v1/live/events` drop + `Last-Event-ID` reconnect without page reload).
  4. Strict air-gap network audit (`0` external network requests).
  5. Runtime cleanliness (`0` console errors, `0` uncaught page errors, all main-thread long tasks `< 200 ms`).
  6. WCAG 2.1 AA `@axe-core/playwright` audit across login, alert queue, and accessible zone-occupancy table.
- **Throughput & Viewport Read Latency (`scripts/bench.py` on 4-container `linux/amd64` Compose):**
  - Warm steady-state (40 batches x 500 lines across 4 parallel connections + 200 concurrent normal/antimeridian `bbox` queries): **`12,406–15,021 lines/sec` sustained ingest** (target `>= 2,000 lines/sec`), **`p50 = 15.4–21.5 ms`**, **`p95 = 75.8–95.2 ms`** (target `<= 100 ms`).
  - Mixed-version `v1.0.0` (`backend-2`) + `v1.1.0` (`backend-1`) steady-state: **`p95 = 70–90 ms`** with **`0` ingest or read errors**.
- **Clean-Room Air-Gapped Smoke Test (`./scripts/offline_smoke.sh --bundle-dir dist-bundle --purge-images`, network disabled):** Verified all `linux/amd64` archives against `SHA256SUMS`, booted fresh `v1.1.0` with an alternate `users.json` (confirming external `/actuator/prometheus` `404`), and ran a live `v1.0.0 -> v1.1.0` rolling upgrade across **1,212 requests with 0 errors**, verifying **304 `SATELLITE` track rows** including legacy `v1.0.0` records.

### Hot-Path PostgreSQL Index & Query-Plan Design

All high-frequency read and write paths are backed by composite B-tree or partial unique indexes defined in `V1__init.sql` and `V2__add_source_type.sql` (avoiding `OFFSET` scans and full-table sorts):

| Hot Path | Supporting Index | Access Pattern |
| :--- | :--- | :--- |
| `GET /api/v1/assets?bbox=...` | `idx_asset_current_lat_lon (lat, lon)` | Index / Bitmap Index Scan on `lat BETWEEN ? AND ?` + `lon` range (or two `OR` ranges across `±180°` for antimeridian viewports); single `JdbcTemplate` SELECT without `@Transactional` wrapper |
| `GET /api/v1/live/assets?since=...` | `idx_asset_current_updated_at (updated_at)` | Index Range Scan on `updated_at >= ?` for 500 ms delta refreshes |
| `GET /api/v1/assets/{id}/track` | `idx_reports_asset_observed_report (asset_id, observed_at, report_id)` | Index Scan ordered by `(observed_at, report_id)` bounded by `LIMIT` |
| `GET /api/v1/assets/{id}/track?sourceType=...` | `idx_reports_asset_source_type_observed_report (asset_id, source_type, observed_at, report_id)` | Composite Index Scan for post-backfill `source_type` filtering (with `COALESCE`/prefix fallback during `v1.0.0 + v1.1.0` expand window) |
| `GET /api/v1/alerts` (cursor-paged) | `idx_alerts_opened_at_alert_id (opened_at, alert_id)` | Keyset seek `(opened_at, alert_id) < (?, ?)` — constant-time pagination regardless of depth |
| `alert_outbox` SSE poller & `Last-Event-ID` | `alert_outbox_pkey (seq)` + `idx_alert_outbox_created_at (created_at)` | Sequential primary-key range scan `WHERE seq > ? ORDER BY seq ASC LIMIT ?` |

---

## Building & Patching Inside an Air-Gapped Environment

In a disconnected production enclave with no public Docker Hub, Maven Central, or npmjs.org access, builds and security patches follow a one-way **high-side mirror promotion** pipeline:

1. **Curated Base Images & Private OCI Registry:** Pin all base images by immutable SHA-256 digest (`eclipse-temurin:21-jre-alpine`, `node:22-alpine`, `nginxinc/nginx-unprivileged:1.27-alpine`, `postgres:16.6-alpine`), scan them on the connected staging enclave (Trivy/Grype + SBOM via Syft), transfer signed OCI tarballs across the air-gap diode, and push into an internal Harbor/Nexus OCI registry.
2. **Mirrored Dependency Caches (Gradle & npm):**
   - **Backend:** Mirror the locked Gradle dependency graph (`gradle/verification-metadata.xml` + Gradle offline cache / internal Artifactory Maven proxy) and configure `init.gradle` to resolve exclusively from the internal repository with `--offline` or internal-only URLs.
   - **Frontend:** Commit `package-lock.json` and point `.npmrc` at an internal Verdaccio/Nexus npm proxy (or pre-seeded offline npm cache) so `npm ci --offline` builds deterministically with zero external calls.
3. **Repeatable Patching Workflow:** For OS or JVM CVEs (e.g., Alpine `musl`/`openssl` or JDK point release), update only the pinned digest in the internal registry, trigger CI on the air-gapped runner to rebuild `geofence-backend` and `geofence-frontend` (`--platform linux/amd64`), verify with `./gradlew clean check`, `npm run verify`, and `./scripts/offline_smoke.sh`, and roll out zero-downtime via `backend-1` -> `nginx -s reload` -> `backend-2`.

---

## MariaDB Portability Note

All core application logic (JTS `PreparedGeometry` evaluation, NDJSON validation, `alert_outbox` polling, keyset cursor pagination, and `SELECT ... FOR UPDATE` workflow locking) uses standard Java and SQL. Porting the persistence layer from PostgreSQL 16 to MariaDB requires replacing only these PostgreSQL-specific constructs:

| PostgreSQL 16 Construct | MariaDB Equivalent |
| :--- | :--- |
| `pg_advisory_xact_lock(hashtext(asset_id))` | Ordered `SELECT ... FOR UPDATE` on `asset_current` (or `GET_LOCK` session locks) |
| `unnest(?::text[], ...)` bulk array binding | Batched multi-row `INSERT IGNORE INTO reports ...` / `INSERT ... ON DUPLICATE KEY UPDATE` |
| `RETURNING report_id` on `INSERT ... ON CONFLICT DO NOTHING` | `ROW_COUNT()` / affected-row count per batched statement |
| Partial unique index `uq_alerts_active ... WHERE status IN ('OPEN', 'CLAIMED')` | Virtual/stored generated nullable column (e.g., `active_key`) with a standard `UNIQUE` index |
| `TIMESTAMPTZ` | `DATETIME(3)` stored strictly in UTC with application-level `Instant` normalization |
| `ADD CONSTRAINT ... CHECK (...) NOT VALID` + `VALIDATE CONSTRAINT` | Online `ALGORITHM=INPLACE, LOCK=NONE` `ALTER TABLE` or trigger/application validation during expand |

---

## Effort, Known Limitations & Deliberate Omissions

- **Actual Effort:** ~12–15 hours end-to-end across discovery, architecture, `v1.0.0` backend/frontend/tests, benchmarking, CR-1 `v1.1.0` zero-downtime evolution, operational docs, and clean-room air-gapped verification.
- **Single-node PostgreSQL 16:** Sized for the single-host 2-vCPU / 6-GB deployment model; multi-node HA (Patroni/streaming replication) and automated backup/PITR shipping are left to host operations.
- **Docker Compose over Kubernetes:** Delivered as hardened Docker Compose with explicit CPU/memory limits and `linux/amd64` tarballs rather than Helm/Kubernetes manifests to keep air-gap bootstrap dependent only on standard Linux tools (`docker`, `docker compose`, `sha256sum`).
- **Offline Vector Coastline vs. Raster Tile Server:** The `<canvas>` map renders bundled Natural Earth vector land polygons instead of shipping multi-gigabyte MBTiles/raster tiles, keeping the frontend image at ~21 MB and strictly offline.
- **Static `users.json` & In-Memory Zones:** User credentials are mounted read-only from an external file (never baked into images) rather than backed by LDAP/OIDC, and the 12 reference zones are loaded from `zones.geojson` at startup without a runtime zone-editing API.

---

## AI-Assisted Workflow & Mistake Log

### Tools Used & Spec-First Guardrails

- **Tools used:** **Gemini**, **Gemini Hydrogen**, and **Gemini Neon** — used for upfront architecture review, task decomposition, code/test generation, and PR review under human-led engineering gates.
- **Plan and commit architecture first:** High-level design trade-offs, invariants (`R1`–`R6`), and non-goals were agreed before writing application code and committed into the repository as [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md), [`AGENTS.md`](AGENTS.md), and [`.agents/rules/`](.agents/rules/) (`01-backend-and-data-integrity.md`, `02-frontend-console.md`, `03-delivery-security-and-git.md`, `04-coding-standards.md`) so every session operated against the same explicit rules.
- **Vertically testable task slicing:** Work was decomposed into small GitHub issues where every PR required automated verification (real PostgreSQL concurrency tests, Vitest/Playwright E2E, `scripts/bench.py`, or `scripts/offline_smoke.sh`) before merge.

### Concrete AI Mistakes Caught & Resolved

1. **Architecture — Missed transactional outbox for cross-instance SSE fan-out:** Initial AI design proposals skipped a transactional outbox and suggested more complex or non-durable cross-instance propagation mechanisms (such as an external broker or stateless pub/sub) that either violated the 2-vCPU / 6-GB 3-container air-gap footprint or failed `Last-Event-ID` replay durability across restarts. Overrode the proposal before implementation by locking PostgreSQL `alert_outbox` (written atomically in the alert transaction, polled every 200 ms with `Last-Event-ID` replay) in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).
2. **Planning — Initial task breakdown lacked verifiable test gates:** The first AI-generated delivery breakdown grouped tasks broadly without per-slice verification criteria, risking late integration failures across multi-instance `R1`–`R6` concurrency rules and offline UI constraints. Replaced it with vertically sliced issues tied to the 5-tier verification matrix (`./gradlew clean check`, Testcontainers concurrency races, `npm run verify`, `scripts/bench.py`, live Playwright + `@axe-core/playwright`, and `scripts/offline_smoke.sh`).
3. **Backend performance — Reflexive `@Transactional(readOnly = true)` and Jackson `"[]"` parsing on hot `bbox` reads (`4ffdf77`):** AI-generated read services wrapped single-`SELECT` `JdbcTemplate` queries in `@Transactional(readOnly = true)` and parsed `"[]"` through Jackson on every unzoned asset, pushing concurrent `GET /api/v1/assets?bbox=...` `p95` above the `100 ms` target under `scripts/bench.py`. Removing `@Transactional(readOnly = true)` from single-SELECT reads (`AssetService.listAssets`/`getAsset`, `LiveAssetService.queryViewport`) and adding a zero-allocation fast-path for `null`/blank/`"[]"` `zone_ids` reduced steady-state `bbox` `p95` to `75.8–95.2 ms`.
4. **Frontend state — Async `useEffect` bearer-token race in `AuthContext` (`a48f788`):** AI-generated `AuthContext` wired `apiClient` authentication inside `useEffect` and mutated React state inside the `401` handler, creating a startup race where initial TanStack Query requests could fire before token attachment and risking render loops. Caught during PR review and fixed by wiring the token callback synchronously and keeping the `401` handler pure.
5. **Operational resilience — Happy-path outbox poller and Nginx SSE/gzip edge cases (`a10540f`, `ae9f867`):** AI-generated `AlertOutboxSseService.pollOutbox()` lacked shutdown guards and transient `DataAccessException` handling during container restarts (`a10540f`), while enabling Nginx gzip compression risked buffering `text/event-stream` (`ae9f867`). Added a `DisposableBean` `active` flag, bounded error logging, explicit `gzip off; proxy_buffering off;` on `/api/v1/live/events`, and `nginx -s reload` after backend container recreations.
6. **Live rolling upgrade & schema drift — Missing Nginx `non_idempotent` failover (`HTTP 502`) and hallucinated `points` track key (`1bcefa7`):** Running the clean-room `scripts/offline_smoke.sh` exposed two AI-authored defects: (a) the smoke test asserted `track_res["points"]` instead of `items` from `api/openapi.yaml` (`AssetTrackResponse`), failing with `KeyError: 'points'`; and (b) `deploy/nginx.conf` omitted `non_idempotent` from `proxy_next_upstream`, causing Nginx to skip failover on idempotent `POST /api/v1/reports/batch` when a backend stopped during rolling upgrades (`HTTP 502`). Aligning the key to `items` and adding `max_fails=1 fail_timeout=5s`, `non_idempotent`, and `proxy_next_upstream_tries 2` yielded `1,212` rolling-upgrade requests with `0` errors.
