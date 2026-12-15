# Geofence Telemetry

Real-time geospatial asset tracking and restricted-area alerting system with an offline-first React console and air-gapped Docker Compose delivery.

## Architecture Overview

- **Backend (`backend/`):** Java 21, Spring Boot 3.3 (Virtual Threads), Spring `JdbcTemplate`, Flyway migrations, JTS `PreparedGeometry` zone engine, stateless HS256 JWT + RBAC, RFC 9457 `application/problem+json` errors, structured JSON MDC logging (`AsyncAppender`), and internal Actuator/Micrometer on `:8081`.
- **Database:** PostgreSQL 16 (`postgres:16.6-alpine`) enforcing idempotent ingest (`R1`), event-time ordering (`R2`), single active alert per `(asset_id, zone_id)` (`R3`), atomic `claim`/`release`/`resolve` (`R4`), transactional audit trail (`R5`), bad-input isolation (`R6`), and cross-instance `alert_outbox` SSE fan-out.
- **Frontend (`frontend/`):** React 18, TypeScript (`strict`), Vite, CSS Modules + WCAG 2.1 AA tokens, TanStack Query, pure HTML5 `<canvas>` map engine with bundled Natural Earth land data (zero external runtime network requests), and fetch-based SSE with `Last-Event-ID` reconnect.
- **Edge & Delivery (`deploy/`):** Unprivileged Nginx reverse proxy (`:8080`) load-balancing `backend-1` and `backend-2` with unbuffered SSE, hardened `linux/amd64` Docker Compose stack, and an air-gapped offline bundle builder.

See [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) and [`api/openapi.yaml`](api/openapi.yaml) for full design and contract details.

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
```

> Ensure `POSTGRES_PASSWORD` and a `JWT_SECRET` of at least 32 bytes are set in `deploy/.env`. The default `USERS_FILE=./users.example.json` mounts sample `INGEST`, `OPERATOR`, and `SUPERVISOR` accounts read-only into both backend containers.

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

Packages `geofence-backend:<ver>`, `geofence-frontend:<ver>`, and `postgres:16.6-alpine` as compressed `.tar.gz` archives alongside Compose/Nginx/config templates and `SHA256SUMS` into `dist-bundle/` (git-ignored):

```bash
./deploy/build-bundle.sh 1.0.0
```

On an air-gapped target host, load the archives and start the stack without building:

```bash
for archive in *.tar.gz; do docker load -i "$archive"; done
cp .env.example .env
# Edit .env with deployment credentials and USERS_FILE path
docker compose up -d --no-build
```

---

### 7. Teardown & Cleanup

```bash
# Stop containers and remove the local PostgreSQL volume
docker compose -f deploy/docker-compose.yml down -v

# Remove temporary local secrets file when finished
rm -f deploy/.env
```
