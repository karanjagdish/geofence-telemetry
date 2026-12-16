# Install and upgrade (air-gapped)

For a Linux x86_64 host with Docker Engine and the Compose plugin. Every command below uses only `docker`, `docker compose`, `cat` and `sha256sum`. Nothing is built or pulled, and nothing on the host is changed outside this directory.

Copy all release files into one directory and run every command from there.

- **Users file:** `./users.json` in this directory. It is a JSON array of `{"username", "role", "password"}` with the roles `INGEST`, `OPERATOR` and `SUPERVISOR`; `users.example.json` shows the format. Both backends mount it read-only and read it at start-up. It must stay readable by the container user, so don't make it `0600`.
- **Console:** `http://<host>:8080/`. Sign in with an `OPERATOR` or `SUPERVISOR` account. The API is on the same port under `/api/v1`.
- **Secrets:** generated into `.env` at install time and never stored in an image.

## (a) Start v1.1.0 on an empty database (5 commands)

```sh
sha256sum -c SHA256SUMS
for f in postgres-16.6-alpine.tar.gz geofence-backend-1.1.0.tar.gz geofence-frontend-1.1.0.tar.gz; do docker load -i "$f"; done
cat /path/to/your/users.json > users.json
docker run --rm --network none --entrypoint sh postgres:16.6-alpine -c 'for k in POSTGRES_PASSWORD JWT_SECRET; do echo "$k=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d " \n")"; done' | cat env.example - > .env
docker compose up -d --wait
```

- The fourth command builds `.env` from `env.example` and two random 64-character secrets, generated inside the bundled postgres image with no network.
- `--wait` returns once postgres, both backends and nginx report healthy.
- Check the state at any time with `docker compose ps`.
- Optional, any time later: `docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U geofence -d geofence < cr1-3-contract.sql` adds the database's NOT NULL constraint on `source_type` (milliseconds on a new database). v1.1.0 already writes a value on every row.

## (b) Start v1.0.0 on an empty database

```sh
sha256sum -c SHA256SUMS
for f in postgres-16.6-alpine.tar.gz geofence-backend-1.0.0.tar.gz geofence-frontend-1.0.0.tar.gz; do docker load -i "$f"; done
cat /path/to/your/users.json > users.json
docker run --rm --network none --entrypoint sh postgres:16.6-alpine -c 'for k in POSTGRES_PASSWORD JWT_SECRET; do echo "$k=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d " \n")"; done' | cat env.example - > .env
cat >> .env <<'EOF'
BACKEND_1_TAG=1.0.0
BACKEND_2_TAG=1.0.0
FRONTEND_TAG=1.0.0
EOF
docker compose up -d --wait
```

A setting is changed by appending a line to `.env`; the last value for a key wins.

## (c) Upgrade a running v1.0.0 to v1.1.0, one instance at a time

These are the steps of [docs/CR-1.md](docs/CR-1.md), in order. Traffic keeps flowing throughout: nginx retries a request on the other backend while one restarts, and it is never itself restarted. Every step can be stopped and rolled back with the command shown. The SQL steps run `psql` inside the postgres container; if you changed `POSTGRES_USER` or `POSTGRES_DB`, use those values instead of `geofence`.

**0. Load the v1.1.0 images.** This has no effect on the running system.

```sh
for f in geofence-backend-1.1.0.tar.gz geofence-frontend-1.1.0.tar.gz; do docker load -i "$f"; done
```

**1. Expand.** This adds the nullable `source_type` column and builds its index without blocking writes. It prints `expand complete`.

```sh
docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U geofence -d geofence < cr1-1-expand.sql
```

Rollback (only while both backends are still on 1.0.0):

```sh
docker compose exec -T postgres psql -U geofence -d geofence -c 'DROP INDEX CONCURRENTLY IF EXISTS idx_reports_asset_source_type_observed_report' -c 'ALTER TABLE reports DROP COLUMN IF EXISTS source_type' -c 'ALTER TABLE asset_current DROP COLUMN IF EXISTS source_type'
```

**2. Upgrade backend-1.** On start it applies migration V2, which adds two NOT VALID checks. Check with `docker compose ps`: backend-1 shows `geofence-backend:1.1.0` and `healthy`.

```sh
cat >> .env <<'EOF'
BACKEND_1_TAG=1.1.0
EOF
docker compose up -d --no-deps --wait backend-1
docker compose exec -T nginx nginx -s reload
```

The reload makes nginx resolve the new container's address; it drops no connections. To roll back, run the same three commands with `1.0.0`. Version 1.0.0 ignores the new column.

**3. Upgrade backend-2.** Same check and rollback as step 2.

```sh
cat >> .env <<'EOF'
BACKEND_2_TAG=1.1.0
EOF
docker compose up -d --no-deps --wait backend-2
docker compose exec -T nginx nginx -s reload
```

**4. Upgrade the console.** This copies the v1.1.0 console into the volume nginx serves and prints `console updated to geofence-frontend:1.1.0`. To roll back, run it again with `FRONTEND_TAG=1.0.0`.

```sh
cat >> .env <<'EOF'
FRONTEND_TAG=1.1.0
EOF
docker compose run --rm console-sync
```

**5. Backfill** `source_type` on rows written by v1.0.0.

- Run this only once both backends are on 1.1.0.
- It is throttled, and you can stop it at any time with Ctrl-C and run it again; finished rows are skipped.
- It ends by printing `reports_null` and `asset_current_null`; both must be `0`.
- There is nothing to roll back: the values are derived from `source`.

```sh
docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U geofence -d geofence < cr1-2-backfill.sql
```

**6. Contract.** This makes `source_type` mandatory. Run it only when both backends are on 1.1.0 and step 5 printed `0` and `0`, because a v1.0.0 write would fail after it. It prints `contract complete`.

```sh
docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U geofence -d geofence < cr1-3-contract.sql
```

Rollback: run the command below, then steps 4, 3 and 2 in reverse with `1.0.0`.

```sh
docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U geofence -d geofence < cr1-3-contract-rollback.sql
```

## Useful checks

```sh
docker compose ps                                                   # health of every service
docker compose exec -T nginx wget -qO- http://127.0.0.1:8080/health # API health through nginx
docker compose logs --tail 100 backend-1                            # JSON logs
```

Changing users: replace `users.json`, then for each backend in turn run `docker compose restart backend-1` (then `backend-2`), followed by `docker compose exec -T nginx nginx -s reload`. [docs/RUNBOOK.md](docs/RUNBOOK.md) covers diagnosis.
