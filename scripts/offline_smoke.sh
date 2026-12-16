#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

BUNDLE_DIR="${REPO_ROOT}/dist-bundle"
PURGE_IMAGES=false
HTTP_PORT=18080
MAX_FILE_BYTES=2000000000

usage() {
    cat <<'EOF'
Usage: scripts/offline_smoke.sh [options]

Clean-room verification of an air-gapped geofence-telemetry bundle containing
both v1.0.0 and v1.1.0 archives:
  1. Verifies SHA256SUMS and < 2 GB per-file size limits.
  2. Copies bundle to an isolated temp directory with an alternate users.json.
  3. Optionally purges local geofence-* images (--purge-images) and loads *.tar.gz.
  4. Fresh v1.1.0 start as in INSTALL.md (a): auth, ingest, sourceType filter, 404 /actuator.
  5. v1.0.0 start as in INSTALL.md (b), then every CR-1 step of INSTALL.md (c) (expand,
     backend-1, a rollback and re-upgrade, backend-2, console, backfill, contract)
     under continuous ingest, read and console traffic, asserting 0 failed requests.

Options:
  --bundle-dir <path>   Path to offline bundle directory (default: ./dist-bundle)
  --purge-images        Remove existing local geofence-* images before docker load
  --port <port>         Host HTTP port for smoke stack (default: 18080)
  -h, --help            Show this help message
EOF
}

while [ "$#" -gt 0 ]; do
    case "$1" in
        --bundle-dir)
            BUNDLE_DIR="${2:?--bundle-dir requires a path}"
            shift 2
            ;;
        --purge-images)
            PURGE_IMAGES=true
            shift
            ;;
        --port)
            HTTP_PORT="${2:?--port requires a port number}"
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "ERROR: unknown option: $1" >&2
            usage >&2
            exit 2
            ;;
    esac
done

require_cmd() {
    if ! command -v "$1" >/dev/null 2>&1; then
        echo "ERROR: required command not found: $1" >&2
        exit 1
    fi
}

require_cmd docker
require_cmd curl
require_cmd python3

if ! docker compose version >/dev/null 2>&1; then
    echo "ERROR: docker compose v2 is required" >&2
    exit 1
fi

verify_sha256sums() {
    local dir="$1"
    if command -v sha256sum >/dev/null 2>&1; then
        (cd "$dir" && sha256sum -c SHA256SUMS)
    elif command -v shasum >/dev/null 2>&1; then
        (cd "$dir" && shasum -a 256 -c SHA256SUMS)
    else
        echo "ERROR: neither sha256sum nor shasum found" >&2
        exit 1
    fi
}

if [ ! -d "$BUNDLE_DIR" ]; then
    echo "ERROR: bundle directory does not exist: $BUNDLE_DIR" >&2
    exit 1
fi

REQUIRED_FILES=(
    "SHA256SUMS"
    "docker-compose.yml"
    "nginx.conf"
    "env.example"
    "cr1-1-expand.sql"
    "cr1-2-backfill.sql"
    "cr1-3-contract.sql"
    "cr1-3-contract-rollback.sql"
    "users.example.json"
    "INSTALL.md"
    "postgres-16.6-alpine.tar.gz"
    "geofence-backend-1.0.0.tar.gz"
    "geofence-frontend-1.0.0.tar.gz"
    "geofence-backend-1.1.0.tar.gz"
    "geofence-frontend-1.1.0.tar.gz"
)

echo "==> Step 1: Checking required bundle files, <2GB cap, and SHA256SUMS in ${BUNDLE_DIR}"
for rel_file in "${REQUIRED_FILES[@]}"; do
    if [ ! -f "${BUNDLE_DIR}/${rel_file}" ]; then
        echo "ERROR: missing required bundle file: ${BUNDLE_DIR}/${rel_file}" >&2
        exit 1
    fi
done

while IFS= read -r rel_file; do
    size_bytes="$(wc -c < "${BUNDLE_DIR}/${rel_file}" | tr -d '[:space:]')"
    if [ "${size_bytes}" -ge "${MAX_FILE_BYTES}" ]; then
        echo "ERROR: ${rel_file} is ${size_bytes} bytes (>= ${MAX_FILE_BYTES} bytes)" >&2
        exit 1
    fi
done < <(cd "${BUNDLE_DIR}" && find . -maxdepth 1 -type f | sed 's|^\./||' | LC_ALL=C sort)

verify_sha256sums "${BUNDLE_DIR}"

WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/geofence-offline-smoke.XXXXXX")"
TRAFFIC_PID=""
PROJECT_NAME="geofence-smoke-$$"

cleanup() {
    local exit_code=$?
    if [ -n "${TRAFFIC_PID}" ] && kill -0 "${TRAFFIC_PID}" >/dev/null 2>&1; then
        kill "${TRAFFIC_PID}" >/dev/null 2>&1 || true
        wait "${TRAFFIC_PID}" >/dev/null 2>&1 || true
    fi
    if [ -f "${WORK_DIR}/docker-compose.yml" ] && [ -f "${WORK_DIR}/.env" ]; then
        docker compose -f "${WORK_DIR}/docker-compose.yml" --env-file "${WORK_DIR}/.env" \
            down -v --remove-orphans >/dev/null 2>&1 || true
    fi
    rm -rf "${WORK_DIR}"
    exit "${exit_code}"
}
trap cleanup EXIT

echo "==> Step 2: Staging isolated bundle copy in ${WORK_DIR}"
cp -R "${BUNDLE_DIR}/." "${WORK_DIR}/"

# Alternate users.json completely distinct from users.example.json
ALT_INGEST_USER="smoke_ingest"
ALT_INGEST_PASS="SmokeIngest!2026#91"
ALT_SUP_USER="smoke_sup"
ALT_SUP_PASS="SmokeSup!2026#92"
ALT_OP_USER="smoke_op"
ALT_OP_PASS="SmokeOp!2026#93"

cat > "${WORK_DIR}/users.json" <<EOF
[
    {
        "username": "${ALT_INGEST_USER}",
        "role": "INGEST",
        "password": "${ALT_INGEST_PASS}"
    },
    {
        "username": "${ALT_SUP_USER}",
        "role": "SUPERVISOR",
        "password": "${ALT_SUP_PASS}"
    },
    {
        "username": "${ALT_OP_USER}",
        "role": "OPERATOR",
        "password": "${ALT_OP_PASS}"
    }
]
EOF

# The helpers below run the same commands INSTALL.md gives an operator.

# .env = env.example + two secrets generated inside the bundled postgres image.
make_env() {
    docker run --rm --network none --entrypoint sh postgres:16.6-alpine -c \
        'for k in POSTGRES_PASSWORD JWT_SECRET; do echo "$k=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d " \n")"; done' \
        | cat "${WORK_DIR}/env.example" - > "${WORK_DIR}/.env"
    # Harness-only overrides; the last value for a key wins.
    append_env "COMPOSE_PROJECT_NAME=${PROJECT_NAME}" "HTTP_PORT=${HTTP_PORT}"
}

append_env() {
    printf '%s\n' "$@" >> "${WORK_DIR}/.env"
}

compose_cmd() {
    (cd "${WORK_DIR}" && docker compose "$@")
}

run_sql() {
    compose_cmd exec -T postgres psql -v ON_ERROR_STOP=1 -U geofence -d geofence < "${WORK_DIR}/$1"
}

upgrade_backend() {
    local service="$1" tag="$2" key="$3"
    append_env "${key}=${tag}"
    compose_cmd up -d --no-deps --wait "${service}"
    compose_cmd exec -T nginx nginx -s reload
}

wait_for_external_health() {
    local url="http://127.0.0.1:${HTTP_PORT}/health"
    for _ in $(seq 1 60); do
        if curl -fsS "$url" | grep -q '"status":"UP"'; then
            return 0
        fi
        sleep 2
    done
    echo "ERROR: timed out waiting for ${url}" >&2
    compose_cmd logs --tail=50 >&2 || true
    return 1
}

if [ "${PURGE_IMAGES}" = "true" ]; then
    echo "==> Step 3a: Purging existing local geofence-* images (--purge-images)"
    existing_images="$(docker images --format '{{.Repository}}:{{.Tag}}' 'geofence-*' | sort -u || true)"
    if [ -n "${existing_images}" ]; then
        while IFS= read -r img; do
            [ -n "$img" ] && docker rmi -f "$img" >/dev/null
        done <<< "${existing_images}"
    fi
fi

echo "==> Step 3b: Loading container archives from ${WORK_DIR}"
for archive in "${WORK_DIR}"/*.tar.gz; do
    echo "    docker load -i $(basename "$archive")"
    docker load -i "$archive" >/dev/null
done

BASE_URL="http://127.0.0.1:${HTTP_PORT}"

echo "==> Step 4: Phase A — fresh v1.1.0 start (INSTALL.md a) and functional checks"
make_env
compose_cmd up -d --wait
wait_for_external_health

actuator_status="$(curl -s -o /dev/null -w '%{http_code}' "${BASE_URL}/actuator/prometheus")"
if [ "${actuator_status}" != "404" ]; then
    echo "ERROR: expected 404 for external /actuator/prometheus, got ${actuator_status}" >&2
    exit 1
fi
echo "    External /actuator/prometheus returned HTTP 404 (blocked at Nginx)"

compose_cmd exec -T backend-1 wget -qO- http://127.0.0.1:8081/actuator/prometheus | grep -q "telemetry_ingest_lines"
echo "    Internal backend-1:8081/actuator/prometheus reachable"

curl -fsS "${BASE_URL}/" | grep -qi "<title>"
echo "    Frontend console HTML served at ${BASE_URL}/"

python3 - "${BASE_URL}" "${ALT_INGEST_USER}" "${ALT_INGEST_PASS}" "${ALT_OP_USER}" "${ALT_OP_PASS}" <<'PY'
import json
import sys
import urllib.error
import urllib.request

base_url, ingest_user, ingest_pass, op_user, op_pass = sys.argv[1:6]

def post_json(path, payload):
    req = urllib.request.Request(
        f"{base_url}{path}",
        data=json.dumps(payload).encode("utf-8"),
        method="POST",
        headers={"Content-Type": "application/json", "Accept": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return resp.status, json.loads(resp.read().decode("utf-8"))

# Default users.example.json credentials must be rejected when alternate users.json is mounted
try:
    post_json("/api/v1/auth/login", {"username": "feed", "password": "CHANGE_ME_INGEST_PASSWORD"})
    raise AssertionError("Default 'feed' account unexpectedly succeeded")
except urllib.error.HTTPError as exc:
    assert exc.code == 401, f"Expected 401 for default user, got {exc.code}"

_, ingest_login = post_json("/api/v1/auth/login", {"username": ingest_user, "password": ingest_pass})
_, op_login = post_json("/api/v1/auth/login", {"username": op_user, "password": op_pass})
ingest_tok = ingest_login["accessToken"]
op_tok = op_login["accessToken"]

ndjson = "\n".join([
    json.dumps({
        "reportId": "smk-sat-01",
        "assetId": "AST-SMK-01",
        "kind": "SURFACE",
        "observedAt": "2026-11-02T06:00:01.000Z",
        "lat": 38.30,
        "lon": 168.40,
        "speedKn": 12.0,
        "headingDeg": 90.0,
        "source": "SAT-SMK",
    }),
    json.dumps({
        "reportId": "smk-gnd-01",
        "assetId": "AST-SMK-01",
        "kind": "SURFACE",
        "observedAt": "2026-11-02T06:01:01.000Z",
        "lat": 38.31,
        "lon": 168.41,
        "speedKn": 12.5,
        "headingDeg": 92.0,
        "source": "GND-SMK",
    }),
    json.dumps({
        "reportId": "smk-mob-01",
        "assetId": "AST-SMK-01",
        "kind": "SURFACE",
        "observedAt": "2026-11-02T06:02:01.000Z",
        "lat": 38.32,
        "lon": 168.42,
        "speedKn": 13.0,
        "headingDeg": 95.0,
        "source": "MOB-SMK",
    }),
]) + "\n"

batch_req = urllib.request.Request(
    f"{base_url}/api/v1/reports/batch",
    data=ndjson.encode("utf-8"),
    method="POST",
    headers={
        "Authorization": f"Bearer {ingest_tok}",
        "Content-Type": "application/x-ndjson",
        "Accept": "application/json",
    },
)
with urllib.request.urlopen(batch_req, timeout=15) as resp:
    batch_res = json.loads(resp.read().decode("utf-8"))
assert batch_res["accepted"] == 3, f"Expected accepted=3, got {batch_res}"

track_req = urllib.request.Request(
    f"{base_url}/api/v1/assets/AST-SMK-01/track?sourceType=SATELLITE",
    method="GET",
    headers={"Authorization": f"Bearer {op_tok}", "Accept": "application/json"},
)
with urllib.request.urlopen(track_req, timeout=15) as resp:
    track_res = json.loads(resp.read().decode("utf-8"))
points = track_res["items"]
assert len(points) == 1 and points[0]["reportId"] == "smk-sat-01" and points[0]["sourceType"] == "SATELLITE", (
    f"Unexpected SATELLITE track filter result: {track_res}"
)
print("    Fresh v1.1.0 auth, ingest, and sourceType track filter verified")
PY

compose_cmd down -v --remove-orphans

echo "==> Step 5: Phase B — v1.0.0 start (INSTALL.md b), then the CR-1 upgrade (INSTALL.md c) under traffic"
make_env
append_env BACKEND_1_TAG=1.0.0 BACKEND_2_TAG=1.0.0 FRONTEND_TAG=1.0.0
compose_cmd up -d --wait
wait_for_external_health

# Seed a legacy v1.0.0 report (persisted with source_type = NULL after V2 expand)
python3 - "${BASE_URL}" "${ALT_INGEST_USER}" "${ALT_INGEST_PASS}" <<'PY'
import json
import sys
import urllib.request

base_url, ingest_user, ingest_pass = sys.argv[1:4]
login_req = urllib.request.Request(
    f"{base_url}/api/v1/auth/login",
    data=json.dumps({"username": ingest_user, "password": ingest_pass}).encode("utf-8"),
    method="POST",
    headers={"Content-Type": "application/json"},
)
with urllib.request.urlopen(login_req, timeout=15) as resp:
    tok = json.loads(resp.read().decode("utf-8"))["accessToken"]

legacy_line = json.dumps({
    "reportId": "roll-v100-legacy",
    "assetId": "AST-ROLL-01",
    "kind": "AIR",
    "observedAt": "2026-11-02T05:59:00.000Z",
    "lat": 35.40,
    "lon": 171.00,
    "speedKn": 220.0,
    "headingDeg": 180.0,
    "source": "SAT-V100",
}) + "\n"
req = urllib.request.Request(
    f"{base_url}/api/v1/reports/batch",
    data=legacy_line.encode("utf-8"),
    method="POST",
    headers={"Authorization": f"Bearer {tok}", "Content-Type": "application/x-ndjson"},
)
with urllib.request.urlopen(req, timeout=15) as resp:
    res = json.loads(resp.read().decode("utf-8"))
assert res["accepted"] == 1, f"Expected accepted=1 on v1.0.0 seed, got {res}"
PY

STOP_TRAFFIC_FILE="${WORK_DIR}/stop-traffic"
TRAFFIC_STATUS_FILE="${WORK_DIR}/traffic-status.json"

python3 - "${BASE_URL}" "${ALT_INGEST_USER}" "${ALT_INGEST_PASS}" "${ALT_OP_USER}" "${ALT_OP_PASS}" "${STOP_TRAFFIC_FILE}" "${TRAFFIC_STATUS_FILE}" <<'PY' &
import json
import os
import sys
import time
import urllib.request

base_url, ingest_user, ingest_pass, op_user, op_pass, stop_file, status_file = sys.argv[1:8]

def login(u, p):
    req = urllib.request.Request(
        f"{base_url}/api/v1/auth/login",
        data=json.dumps({"username": u, "password": p}).encode("utf-8"),
        method="POST",
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))["accessToken"]

ingest_tok = login(ingest_user, ingest_pass)
op_tok = login(op_user, op_pass)

ok_requests = 0
errors = []
seq = 0

while not os.path.exists(stop_file):
    seq += 1
    try:
        line = json.dumps({
            "reportId": f"roll-live-{seq:06d}",
            "assetId": "AST-ROLL-01",
            "kind": "AIR",
            "observedAt": f"2026-11-02T06:{(seq // 60) % 60:02d}:{seq % 60:02d}.000Z",
            "lat": 35.40 + (seq % 10) * 0.001,
            "lon": 171.00 + (seq % 10) * 0.001,
            "speedKn": 225.0,
            "headingDeg": 185.0,
            "source": "SAT-LIVE" if seq % 2 == 0 else "GND-LIVE",
        }) + "\n"
        ireq = urllib.request.Request(
            f"{base_url}/api/v1/reports/batch",
            data=line.encode("utf-8"),
            method="POST",
            headers={"Authorization": f"Bearer {ingest_tok}", "Content-Type": "application/x-ndjson"},
        )
        with urllib.request.urlopen(ireq, timeout=10) as resp:
            if resp.status != 200:
                errors.append(f"ingest status={resp.status}")
            else:
                ok_requests += 1

        rreq = urllib.request.Request(
            f"{base_url}/api/v1/assets?bbox=170.0,34.0,172.0,36.0",
            method="GET",
            headers={"Authorization": f"Bearer {op_tok}"},
        )
        with urllib.request.urlopen(rreq, timeout=10) as resp:
            if resp.status != 200:
                errors.append(f"read status={resp.status}")
            else:
                ok_requests += 1

        with urllib.request.urlopen(f"{base_url}/", timeout=10) as resp:
            if resp.status != 200 or b"<title>" not in resp.read():
                errors.append(f"console status={resp.status}")
            else:
                ok_requests += 1
    except Exception as exc:
        errors.append(str(exc))
    time.sleep(0.05)

with open(status_file, "w", encoding="utf-8") as fh:
    json.dump({"ok_requests": ok_requests, "errors": errors}, fh)
PY
TRAFFIC_PID=$!

# Allow steady v1.0.0 traffic to start
sleep 2

echo "    CR-1 step 1: expand (column + concurrent index) while all instances run v1.0.0"
run_sql cr1-1-expand.sql

echo "    CR-1 step 2: backend-1 -> v1.1.0 (V2 adds NOT VALID checks)"
upgrade_backend backend-1 1.1.0 BACKEND_1_TAG
sleep 4

echo "    Rollback rehearsal: backend-1 -> v1.0.0 and back to v1.1.0"
upgrade_backend backend-1 1.0.0 BACKEND_1_TAG
sleep 4
upgrade_backend backend-1 1.1.0 BACKEND_1_TAG
sleep 4

echo "    CR-1 step 3: backend-2 -> v1.1.0"
upgrade_backend backend-2 1.1.0 BACKEND_2_TAG
sleep 2

echo "    CR-1 step 4: console -> v1.1.0 (console-sync, nginx keeps running)"
append_env FRONTEND_TAG=1.1.0
compose_cmd run --rm console-sync
served_index="$(curl -fsS "${BASE_URL}/")"
expected_index="$(docker run --rm --entrypoint cat geofence-frontend:1.1.0 /usr/share/nginx/html/index.html)"
if [ "${served_index}" != "${expected_index}" ]; then
    echo "ERROR: console is not serving the v1.1.0 index.html after console-sync" >&2
    exit 1
fi
echo "    Console now serves the v1.1.0 build"

echo "    CR-1 step 5: backfill"
run_sql cr1-2-backfill.sql

echo "    CR-1 step 6: contract (source_type NOT NULL)"
run_sql cr1-3-contract.sql
not_null="$(compose_cmd exec -T postgres psql -At -U geofence -d geofence -c \
    "SELECT string_agg(table_name || '=' || is_nullable, ',' ORDER BY table_name) FROM information_schema.columns WHERE column_name = 'source_type'")"
if [ "${not_null}" != "asset_current=NO,reports=NO" ]; then
    echo "ERROR: expected source_type NOT NULL on both tables, got ${not_null}" >&2
    exit 1
fi

sleep 2
touch "${STOP_TRAFFIC_FILE}"
wait "${TRAFFIC_PID}"
TRAFFIC_PID=""

python3 - "${TRAFFIC_STATUS_FILE}" <<'PY'
import json
import sys

status = json.load(open(sys.argv[1], "r", encoding="utf-8"))
assert status["ok_requests"] > 100, f"Expected >100 live requests during upgrade, got {status}"
assert len(status["errors"]) == 0, f"Upgrade traffic errors: {status['errors'][:5]}"
print(f"    CR-1 upgrade traffic passed ({status['ok_requests']} requests, 0 errors)")
PY

python3 - "${BASE_URL}" "${ALT_OP_USER}" "${ALT_OP_PASS}" <<'PY'
import json
import sys
import urllib.request

base_url, op_user, op_pass = sys.argv[1:4]
login_req = urllib.request.Request(
    f"{base_url}/api/v1/auth/login",
    data=json.dumps({"username": op_user, "password": op_pass}).encode("utf-8"),
    method="POST",
    headers={"Content-Type": "application/json"},
)
with urllib.request.urlopen(login_req, timeout=15) as resp:
    tok = json.loads(resp.read().decode("utf-8"))["accessToken"]

track_req = urllib.request.Request(
    f"{base_url}/api/v1/assets/AST-ROLL-01/track?sourceType=SATELLITE",
    method="GET",
    headers={"Authorization": f"Bearer {tok}", "Accept": "application/json"},
)
with urllib.request.urlopen(track_req, timeout=15) as resp:
    points = json.loads(resp.read().decode("utf-8"))["items"]

ids = [p["reportId"] for p in points]
assert "roll-v100-legacy" in ids, f"Legacy v1.0.0 SATELLITE row missing after upgrade: {ids}"
assert all(p["sourceType"] == "SATELLITE" for p in points), f"Non-SATELLITE row leaked: {points}"
print(f"    Post-upgrade SATELLITE track query verified ({len(points)} rows including legacy v1.0.0)")
PY

echo "==> CLEAN-ROOM OFFLINE SMOKE TEST PASSED."
