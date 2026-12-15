# Air-Gapped Installation & Rolling Upgrade Guide

This guide covers deploying `geofence-telemetry` on an isolated Linux `x86_64` (`linux/amd64`) host using only standard host tools (`docker`, `docker compose`, `tar`, `gzip`, `cat`, `sha256sum`). Every file in the offline release bundle is under `2 GB`, and zero external network access is required at install or runtime.

---

## Target Host Requirements

- **OS / Arch:** Linux `x86_64` (`linux/amd64`)
- **Resources:** 2 CPU cores, 6 GB RAM, 20 GB free disk
- **Software:** Docker Engine with Compose v2 (`docker compose`), `tar`, `gzip`, `cat`, `sha256sum`

---

## 1. Verify Bundle Integrity (`SHA256SUMS`)

Unpack or copy the offline bundle directory onto the target host and verify all checksums before loading images:

```bash
cd /opt/geofence-telemetry-bundle
sha256sum -c SHA256SUMS
```

All `.tar.gz` image archives, `docker-compose.yml`, `nginx.conf`, `.env.example`, `users.example.json`, and `INSTALL.md` must report `OK`.

---

## 2. Load `linux/amd64` Container Images

Load all compressed container archives into the local Docker daemon (works with both `1.0.0` and `1.1.0` bundles):

```bash
for archive in *.tar.gz; do
  docker load -i "$archive"
done

# Confirm loaded images and tags
docker images 'geofence-*'
docker images 'postgres'
```

*(Note: `docker load -i` reads gzip-compressed `docker save` tarballs directly; if needed on older Docker versions, pipe `gzip -dc "$archive" | docker load`.)*

---

## 3. Configure `.env` and External `users.json`

Credentials and user accounts are **never baked into container images**. Supply them at deploy time inside the bundle directory:

```bash
cp .env.example .env
cp users.example.json users.json
chmod 600 .env users.json
```

1. Edit `users.json` with your deployment's `INGEST`, `OPERATOR`, and `SUPERVISOR` accounts and passwords.
2. Edit `.env` and set strong values for:
   - `POSTGRES_PASSWORD` — PostgreSQL password
   - `JWT_SECRET` — random secret of at least 32 bytes (e.g., 64 hex chars)
   - `USERS_FILE=./users.json` (mounted read-only as `/config/users.json` in both backends; keep inside the bundle directory)
   - Image tags (`BACKEND_1_TAG`, `BACKEND_2_TAG`, `FRONTEND_TAG` — set to `1.1.0` for a fresh install, or `1.0.0` if staging a `v1.0.0 -> v1.1.0` upgrade)

---

## 4. Fresh `v1.1.0` Boot & Verification

With `BACKEND_1_TAG=1.1.0`, `BACKEND_2_TAG=1.1.0`, and `FRONTEND_TAG=1.1.0` in `.env`:

```bash
docker compose up -d --no-build
docker compose ps
```

Verify service health, external metric isolation, and UI readiness:

```bash
# 1. API & DB readiness via Nginx (:8080)
curl -fsS http://localhost:8080/health

# 2. Internal Actuator/Prometheus must NOT be exposed externally (expect HTTP 404)
curl -i http://localhost:8080/actuator/prometheus

# 3. Internal metrics accessible only inside backend containers (:8081)
docker compose exec -T backend-1 curl -fsS http://localhost:8081/actuator/prometheus | head -n 10

# 4. Console HTML loads offline
curl -fsS http://localhost:8080/ | grep -i "<title>"
```

Open `http://<HOST_IP>:8080` in a browser and sign in with an `OPERATOR` or `SUPERVISOR` user from `users.json`.

---

## 5. Live Zero-Downtime Rolling Upgrade (`v1.0.0` -> `v1.1.0`)

Both `geofence-backend:1.0.0` and `geofence-backend:1.1.0` archives must be loaded (`Step 2`). When `backend-1` (`v1.1.0`) starts, Flyway applies the non-blocking `V2__add_source_type.sql` expand migration (`source_type` nullable + `CHECK ... NOT VALID`), which remains 100% compatible with `backend-2` (`v1.0.0`) while traffic continues.

1. **Upgrade `backend-1` to `v1.1.0`:**
   Update `BACKEND_1_TAG=1.1.0` in `.env` (keep `BACKEND_2_TAG=1.0.0`, `FRONTEND_TAG=1.0.0`), then recreate only `backend-1`:
   ```bash
   docker compose up -d --no-build --no-deps backend-1
   until docker compose exec -T backend-1 curl -fsS http://localhost:8080/health >/dev/null; do sleep 2; done
   ```

2. **Reload Nginx** so its upstream pool picks up `backend-1`'s new container IP immediately:
   ```bash
   docker compose exec -T nginx nginx -s reload
   ```
   *(At this stage, `v1.0.0` and `v1.1.0` are serving live requests concurrently against the expanded `V2` schema.)*

3. **Upgrade `backend-2` and `nginx` (frontend console) to `v1.1.0`:**
   Update `BACKEND_2_TAG=1.1.0` and `FRONTEND_TAG=1.1.0` in `.env`:
   ```bash
   docker compose up -d --no-build --no-deps backend-2
   until docker compose exec -T backend-2 curl -fsS http://localhost:8080/health >/dev/null; do sleep 2; done
   docker compose exec -T nginx nginx -s reload

   docker compose up -d --no-build --no-deps nginx
   curl -fsS http://localhost:8080/health
   ```

To roll back during or after cutover, revert the image tags in `.env` to `1.0.0` and repeat the one-by-one `up -d --no-build --no-deps` + `nginx -s reload` sequence (do not drop the `source_type` columns). See [docs/CR-1.md](docs/CR-1.md) for full lock-impact and production backfill details.
