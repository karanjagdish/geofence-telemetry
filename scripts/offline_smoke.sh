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
  2. Copies bundle to an isolated temp directory with alternate users.json & .env.
  3. Optionally purges local geofence-* images (--purge-images) and loads *.tar.gz.
  4. Tests fresh v1.1.0 boot (/health, alternate auth, ingest, sourceType filter, 404 /actuator).
  5. Tests live v1.0.0 -> v1.1.0 rolling upgrade under active ingest/read traffic (0 errors).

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
    ".env.example"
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
chmod 600 "${WORK_DIR}/users.json"

write_env_file() {
    local b1_tag="$1"
    local b2_tag="$2"
    local fe_tag="$3"
    cat > "${WORK_DIR}/.env" <<EOF
COMPOSE_PROJECT_NAME=${PROJECT_NAME}
BACKEND_1_TAG=${b1_tag}
BACKEND_2_TAG=${b2_tag}
FRONTEND_TAG=${fe_tag}
HTTP_PORT=${HTTP_PORT}
POSTGRES_DB=geofence
POSTGRES_USER=geofence
POSTGRES_PASSWORD=SmokePgPass!2026#99
JWT_SECRET=smoke-test-jwt-secret-key-at-least-64-bytes-long-0123456789abcdef
JWT_EXPIRES_IN_SEC=28800
USERS_FILE=./users.json
DB_POOL_MAX_SIZE=15
JAVA_OPTS=-Xms256m -Xmx768m
LOG_LEVEL=INFO
EOF
}

set_env_var() {
    local key="$1"
    local val="$2"
    python3 - "${WORK_DIR}/.env" "$key" "$val" <<'PY'
import sys
path, key, val = sys.argv[1], sys.argv[2], sys.argv[3]
lines = open(path, "r", encoding="utf-8").read().splitlines()
out = []
found = False
for line in lines:
    if line.startswith(f"{key}="):
        out.append(f"{key}={val}")
        found = True
    else:
        out.append(line)
if not found:
    out.append(f"{key}={val}")
with open(path, "w", encoding="utf-8") as fh:
    fh.write("\n".join(out) + "\n")
PY
}

compose_cmd() {
    docker compose -f "${WORK_DIR}/docker-compose.yml" --env-file "${WORK_DIR}/.env" "$@"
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

wait_for_service_health() {
    local service="$1"
    for _ in $(seq 1 60); do
        if compose_cmd exec -T "$service" curl -fsS http://localhost:8080/health >/dev/null 2>&1; then
            return 0
        fi
        sleep 2
    done
    echo "ERROR: timed out waiting for service '${service}' health" >&2
    compose_cmd logs --tail=50 "$service" >&2 || true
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

echo "==> Step 4: Phase A — Fresh v1.1.0 air-gapped boot & functional verification"
write_env_file "1.1.0" "1.1.0" "1.1.0"
compose_cmd up -d --no-build
wait_for_external_health
wait_for_service_health backend-1
wait_for_service_health backend-2

actuator_status="$(curl -s -o /dev/null -w '%{http_code}' "${BASE_URL}/actuator/prometheus")"
if [ "${actuator_status}" != "404" ]; then
    echo "ERROR: expected 404 for external /actuator/prometheus, got ${actuator_status}" >&2
    exit 1
fi
echo "    External /actuator/prometheus returned HTTP 404 (blocked at Nginx)"

compose_cmd exec -T backend-1 curl -fsS http://localhost:8081/actuator/prometheus | grep -q "telemetry_ingest_lines"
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
        "source": "CUSTOM-SRC",
        "sourceType": "MOBILE",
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
points = track_res["points"]
assert len(points) == 1 and points[0]["reportId"] == "smk-sat-01" and points[0]["sourceType"] == "SATELLITE", (
    f"Unexpected SATELLITE track filter result: {track_res}"
)
print("    Fresh v1.1.0 auth, ingest, and sourceType track filter verified")
PY

compose_cmd down -v --remove-orphans

echo "==> Step 5: Phase B — Live v1.0.0 -> v1.1.0 rolling upgrade under active traffic"
write_env_file "1.0.0" "1.0.0" "1.0.0"
compose_cmd up -d --no-build
wait_for_external_health
wait_for_service_health backend-1
wait_for_service_health backend-2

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
    except Exception as exc:
        errors.append(str(exc))
    time.sleep(0.05)

with open(status_file, "w", encoding="utf-8") as fh:
    json.dump({"ok_requests": ok_requests, "errors": errors}, fh)
PY
TRAFFIC_PID=$!

# Allow steady v1.0.0 traffic to start
sleep 2

echo "    Upgrading backend-1 -> v1.1.0 (triggers V2 expand migration)"
set_env_var BACKEND_1_TAG 1.1.0
compose_cmd up -d --no-build --no-deps backend-1
wait_for_service_health backend-1
compose_cmd exec -T nginx nginx -s reload

# Let mixed v1.1.0 (backend-1) + v1.0.0 (backend-2) run under traffic
sleep 4

echo "    Upgrading backend-2 -> v1.1.0"
set_env_var BACKEND_2_TAG 1.1.0
compose_cmd up -d --no-build --no-deps backend-2
wait_for_service_health backend-2
compose_cmd exec -T nginx nginx -s reload

sleep 2
touch "${STOP_TRAFFIC_FILE}"
wait "${TRAFFIC_PID}"
TRAFFIC_PID=""

python3 - "${TRAFFIC_STATUS_FILE}" <<'PY'
import json
import sys

status = json.load(open(sys.argv[1], "r", encoding="utf-8"))
assert status["ok_requests"] > 20, f"Expected >20 live requests during upgrade, got {status}"
assert len(status["errors"]) == 0, f"Rolling upgrade traffic errors: {status['errors'][:5]}"
print(f"    Rolling backend upgrade traffic passed ({status['ok_requests']} requests, 0 errors)")
PY

echo "    Upgrading nginx -> v1.1.0"
set_env_var FRONTEND_TAG 1.1.0
compose_cmd up -d --no-build --no-deps nginx
wait_for_external_health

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
    points = json.loads(resp.read().decode("utf-8"))["points"]

ids = [p["reportId"] for p in points]
assert "roll-v100-legacy" in ids, f"Legacy v1.0.0 SATELLITE row missing after upgrade: {ids}"
assert all(p["sourceType"] == "SATELLITE" for p in points), f"Non-SATELLITE row leaked: {points}"
print(f"    Post-upgrade SATELLITE track query verified ({len(points)} rows including legacy v1.0.0)")
PY

echo "==> CLEAN-ROOM OFFLINE SMOKE TEST PASSED."
