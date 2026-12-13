#!/usr/bin/env bash
set -euo pipefail

VERSION="${1:-1.0.0}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
BUNDLE_DIR="${REPO_ROOT}/dist-bundle"

POSTGRES_IMAGE="postgres:16.6-alpine"
BACKEND_IMAGE="geofence-backend:${VERSION}"
FRONTEND_IMAGE="geofence-frontend:${VERSION}"

# Strict 2 GB (2,000,000,000 bytes) per-file cap for air-gapped transfer media.
MAX_FILE_BYTES=2000000000

require_cmd() {
    if ! command -v "$1" >/dev/null 2>&1; then
        echo "ERROR: required command not found: $1" >&2
        exit 1
    fi
}

verify_amd64_image() {
    local image="$1"
    local arch
    arch="$(docker image inspect --format '{{.Architecture}}' "$image")"
    if [ "$arch" != "amd64" ]; then
        echo "ERROR: image '$image' has architecture '$arch', expected 'amd64'" >&2
        exit 1
    fi
}

require_cmd docker
require_cmd gzip
require_cmd sha256sum
require_cmd tar

if ! docker buildx version >/dev/null 2>&1; then
    echo "ERROR: docker buildx is required to build linux/amd64 images" >&2
    exit 1
fi

SAVE_PLATFORM_ARGS=()
if docker save --help 2>&1 | grep -q -- '--platform'; then
    SAVE_PLATFORM_ARGS=(--platform linux/amd64)
fi

save_image_archive() {
    local image="$1"
    local out_file="$2"
    if [ "${#SAVE_PLATFORM_ARGS[@]}" -gt 0 ]; then
        docker save "${SAVE_PLATFORM_ARGS[@]}" "$image" | gzip -c > "$out_file"
    else
        docker save "$image" | gzip -c > "$out_file"
    fi
}

echo "==> Preparing bundle directory: ${BUNDLE_DIR}"
mkdir -p "${BUNDLE_DIR}"
rm -f "${BUNDLE_DIR}/SHA256SUMS"

echo "==> Building ${BACKEND_IMAGE} (linux/amd64)"
docker buildx build \
    --platform linux/amd64 \
    --provenance=false \
    --load \
    -t "${BACKEND_IMAGE}" \
    -f "${REPO_ROOT}/backend/Dockerfile" \
    "${REPO_ROOT}/backend"
verify_amd64_image "${BACKEND_IMAGE}"

echo "==> Building ${FRONTEND_IMAGE} (linux/amd64)"
docker buildx build \
    --platform linux/amd64 \
    --provenance=false \
    --load \
    -t "${FRONTEND_IMAGE}" \
    -f "${REPO_ROOT}/frontend/Dockerfile" \
    "${REPO_ROOT}/frontend"
verify_amd64_image "${FRONTEND_IMAGE}"

echo "==> Pulling ${POSTGRES_IMAGE} (linux/amd64)"
docker pull --platform linux/amd64 "${POSTGRES_IMAGE}"
verify_amd64_image "${POSTGRES_IMAGE}"

echo "==> Exporting compressed image archives to ${BUNDLE_DIR}"
save_image_archive "${BACKEND_IMAGE}" "${BUNDLE_DIR}/geofence-backend-${VERSION}.tar.gz"
save_image_archive "${FRONTEND_IMAGE}" "${BUNDLE_DIR}/geofence-frontend-${VERSION}.tar.gz"
save_image_archive "${POSTGRES_IMAGE}" "${BUNDLE_DIR}/postgres-16.6-alpine.tar.gz"

echo "==> Copying deployment manifests"
cp "${SCRIPT_DIR}/docker-compose.yml" "${BUNDLE_DIR}/docker-compose.yml"
cp "${SCRIPT_DIR}/nginx.conf" "${BUNDLE_DIR}/nginx.conf"
cp "${SCRIPT_DIR}/.env.example" "${BUNDLE_DIR}/.env.example"
cp "${SCRIPT_DIR}/users.example.json" "${BUNDLE_DIR}/users.example.json"

if [ -f "${REPO_ROOT}/INSTALL.md" ]; then
    cp "${REPO_ROOT}/INSTALL.md" "${BUNDLE_DIR}/INSTALL.md"
fi

echo "==> Checking per-file size limit (< ${MAX_FILE_BYTES} bytes)"
while IFS= read -r rel_file; do
    size_bytes="$(wc -c < "${BUNDLE_DIR}/${rel_file}" | tr -d '[:space:]')"
    if [ "${size_bytes}" -ge "${MAX_FILE_BYTES}" ]; then
        echo "ERROR: ${rel_file} is ${size_bytes} bytes (>= ${MAX_FILE_BYTES} bytes)" >&2
        exit 1
    fi
    printf '    %-42s %12s bytes\n' "${rel_file}" "${size_bytes}"
done < <(cd "${BUNDLE_DIR}" && find . -maxdepth 1 -type f ! -name 'SHA256SUMS' | sed 's|^\./||' | LC_ALL=C sort)

echo "==> Generating and verifying SHA256SUMS"
(
    cd "${BUNDLE_DIR}"
    find . -maxdepth 1 -type f ! -name 'SHA256SUMS' | sed 's|^\./||' | LC_ALL=C sort | while IFS= read -r rel_file; do
        sha256sum "${rel_file}"
    done > SHA256SUMS
    sha256sum -c SHA256SUMS
)

echo "==> Offline bundle ready in ${BUNDLE_DIR}"
