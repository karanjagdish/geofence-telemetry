#!/usr/bin/env python3
"""Zero-dependency end-to-end ingest & read latency benchmark harness."""

from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timedelta, timezone
import gzip
import http.client
import json
import math
import random
import statistics
import sys
import threading
import time
import urllib.parse
import urllib.request
import uuid

BATCH_SIZE = 500
SYNTHETIC_ASSET_COUNT = 3000

# Pacific bounding boxes: normal and antimeridian-crossing (minLon > maxLon)
NORMAL_BBOXES = (
    "167.0,30.0,178.0,42.0",
    "168.0,34.0,175.0,40.0",
    "170.0,31.0,177.5,39.0",
    "167.5,37.5,174.0,41.5",
)
ANTIMERIDIAN_BBOXES = (
    "175.0,32.0,-175.0,38.0",
    "178.0,33.0,-177.0,39.0",
    "176.0,30.0,-176.0,41.0",
)

# Representative Pacific coordinates including restricted-zone crossings
RESTRICTED_ZONES_POINTS = (
    (38.30, 168.40),   # Z-01 Alpha Range
    (35.40, 171.00),   # Z-02 Bravo Corridor
    (39.20, 172.70),   # Z-03 Charlie Basin (outer ring, outside hole)
    (32.40, 174.50),   # Z-04 Delta Field
    (32.80, 175.10),   # Z-05 Echo Field
    (36.50, 176.30),   # Z-07 Golf Sector
    (34.50, 179.60),   # Z-08 Hotel Line (west of antimeridian)
    (34.50, -179.70),  # Z-08 Hotel Line (east of antimeridian)
    (37.40, -178.00),  # Z-12 Lima Bank
)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Benchmark parallel NDJSON ingest throughput and concurrent bbox read latency."
    )
    parser.add_argument(
        "--base-url",
        default="http://localhost:8080",
        help="Target API base URL (default: http://localhost:8080)",
    )
    parser.add_argument(
        "--ingest-user",
        default="feed",
        help="Username with INGEST role (default: feed)",
    )
    parser.add_argument(
        "--ingest-pass",
        default="CHANGE_ME_INGEST_PASSWORD",
        help="Password for INGEST user",
    )
    parser.add_argument(
        "--operator-user",
        default="op01",
        help="Username with OPERATOR or SUPERVISOR role (default: op01)",
    )
    parser.add_argument(
        "--operator-pass",
        default="CHANGE_ME_OPERATOR_1_PASSWORD",
        help="Password for OPERATOR user",
    )
    parser.add_argument(
        "--feed",
        default=None,
        help="Optional path to .ndjson or .ndjson.gz telemetry feed",
    )
    parser.add_argument(
        "--connections",
        type=int,
        default=4,
        help="Parallel ingest worker connections (default: 4)",
    )
    parser.add_argument(
        "--batches",
        type=int,
        default=40,
        help=f"Number of {BATCH_SIZE}-line ingest batches to send (default: 40)",
    )
    parser.add_argument(
        "--bbox-queries",
        type=int,
        default=200,
        help="Number of concurrent GET /api/v1/assets?bbox=... queries (default: 200)",
    )
    parser.add_argument(
        "--min-lps",
        type=float,
        default=2000.0,
        help="Minimum required sustained ingest lines/sec (default: 2000)",
    )
    parser.add_argument(
        "--max-p95-ms",
        type=float,
        default=100.0,
        help="Maximum allowed bbox read p95 latency in ms (default: 100)",
    )
    return parser.parse_args()


def login(base_url: str, username: str, password: str) -> str:
    login_url = urllib.parse.urljoin(base_url.rstrip("/") + "/", "api/v1/auth/login")
    payload = json.dumps({"username": username, "password": password}).encode("utf-8")
    req = urllib.request.Request(
        login_url,
        data=payload,
        method="POST",
        headers={"Content-Type": "application/json", "Accept": "application/json"},
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            body = json.loads(resp.read().decode("utf-8"))
            return str(body["accessToken"])
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")
        raise RuntimeError(
            f"Login failed for user '{username}' (HTTP {exc.code}): {detail}"
        ) from exc


def load_feed_batches(feed_path: str, max_batches: int) -> list[bytes]:
    opener = gzip.open if feed_path.endswith(".gz") else open
    batches: list[bytes] = []
    current: list[str] = []
    with opener(feed_path, "rt", encoding="utf-8") as handle:
        for raw_line in handle:
            stripped = raw_line.strip()
            if not stripped:
                continue
            current.append(stripped)
            if len(current) >= BATCH_SIZE:
                batches.append(("\n".join(current) + "\n").encode("utf-8"))
                current.clear()
                if len(batches) >= max_batches:
                    break
    if current and len(batches) < max_batches:
        batches.append(("\n".join(current) + "\n").encode("utf-8"))
    return batches


def generate_synthetic_batches(num_batches: int) -> list[bytes]:
    run_id = uuid.uuid4().hex[:10]
    base_ts = datetime.now(timezone.utc) - timedelta(minutes=10)
    rng = random.Random(42)
    batches: list[bytes] = []
    seq = 0

    for _ in range(num_batches):
        lines: list[str] = []
        for _ in range(BATCH_SIZE):
            seq += 1
            asset_num = (seq % SYNTHETIC_ASSET_COUNT) + 1
            asset_id = f"AST-{asset_num:05d}"
            observed_at = (base_ts + timedelta(milliseconds=seq)).strftime(
                "%Y-%m-%dT%H:%M:%S.%f"
            )[:-3] + "Z"

            # ~5% of reports step into restricted zones; remainder roam Pacific waters
            if seq % 20 == 0:
                base_lat, base_lon = RESTRICTED_ZONES_POINTS[
                    (seq // 20) % len(RESTRICTED_ZONES_POINTS)
                ]
                lat = round(base_lat + rng.uniform(-0.02, 0.02), 5)
                lon = round(base_lon + rng.uniform(-0.02, 0.02), 5)
                if lon > 180.0:
                    lon -= 360.0
                elif lon < -180.0:
                    lon += 360.0
            else:
                lat = round(rng.uniform(30.5, 41.5), 5)
                raw_lon = rng.uniform(167.0, 184.0)
                lon = round(raw_lon - 360.0 if raw_lon > 180.0 else raw_lon, 5)

            record = {
                "reportId": f"b-{run_id}-{seq:07d}",
                "assetId": asset_id,
                "kind": "SURFACE" if asset_num % 5 != 0 else "AIR",
                "observedAt": observed_at,
                "lat": lat,
                "lon": lon,
                "speedKn": round(rng.uniform(4.0, 28.0), 1),
                "headingDeg": round(rng.uniform(0.0, 359.9), 1),
                "source": "SAT-BENCH",
            }
            lines.append(json.dumps(record, separators=(",", ":")))
        batches.append(("\n".join(lines) + "\n").encode("utf-8"))
    return batches


class ThreadLocalHttpPool:
    """Maintains one persistent HTTP(S) connection per worker thread."""

    def __init__(self, base_url: str, timeout_sec: float = 30.0) -> None:
        parsed = urllib.parse.urlsplit(base_url)
        if parsed.scheme not in ("http", "https") or not parsed.netloc:
            raise ValueError(f"Invalid --base-url: {base_url}")
        self.scheme = parsed.scheme
        self.host = parsed.hostname or "localhost"
        self.port = parsed.port or (443 if self.scheme == "https" else 80)
        self.base_path = parsed.path.rstrip("/")
        self.timeout_sec = timeout_sec
        self._local = threading.local()

    def _get_conn(self) -> http.client.HTTPConnection:
        conn = getattr(self._local, "conn", None)
        if conn is None:
            if self.scheme == "https":
                conn = http.client.HTTPSConnection(
                    self.host, self.port, timeout=self.timeout_sec
                )
            else:
                conn = http.client.HTTPConnection(
                    self.host, self.port, timeout=self.timeout_sec
                )
            self._local.conn = conn
        return conn

    def _reset_conn(self) -> None:
        conn = getattr(self._local, "conn", None)
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass
            self._local.conn = None

    def request(
        self,
        method: str,
        path: str,
        body: bytes | None = None,
        headers: dict[str, str] | None = None,
    ) -> tuple[int, bytes]:
        full_path = f"{self.base_path}{path}"
        req_headers = dict(headers or {})
        req_headers.setdefault("Connection", "keep-alive")

        for attempt in range(2):
            conn = self._get_conn()
            try:
                conn.request(method, full_path, body=body, headers=req_headers)
                resp = conn.getresponse()
                data = resp.read()
                return resp.status, data
            except (
                http.client.HTTPException,
                BrokenPipeError,
                ConnectionResetError,
                OSError,
            ):
                self._reset_conn()
                if attempt == 1:
                    raise
        raise RuntimeError("Unreachable HTTP retry state")


def percentile(sorted_values: list[float], pct: float) -> float:
    if not sorted_values:
        return 0.0
    idx = min(len(sorted_values) - 1, max(0, math.ceil(pct * len(sorted_values)) - 1))
    return sorted_values[idx]


def build_bbox_queries(count: int) -> list[str]:
    rng = random.Random(1337)
    queries: list[str] = []
    for idx in range(count):
        if idx % 3 == 0:
            bbox = rng.choice(ANTIMERIDIAN_BBOXES)
        else:
            bbox = rng.choice(NORMAL_BBOXES)
        queries.append(bbox)
    return queries


def main() -> int:
    args = parse_args()
    if args.connections < 1:
        print("--connections must be >= 1", file=sys.stderr)
        return 2
    if args.batches < 1:
        print("--batches must be >= 1", file=sys.stderr)
        return 2
    if args.bbox_queries < 0:
        print("--bbox-queries must be >= 0", file=sys.stderr)
        return 2

    print(f"Target: {args.base_url}")
    print("Authenticating INGEST and OPERATOR accounts...")
    ingest_token = login(args.base_url, args.ingest_user, args.ingest_pass)
    operator_token = login(args.base_url, args.operator_user, args.operator_pass)

    if args.feed:
        print(f"Loading telemetry batches from {args.feed}...")
        batches = load_feed_batches(args.feed, args.batches)
        if not batches:
            print(f"No non-empty lines found in feed: {args.feed}", file=sys.stderr)
            return 2
    else:
        print(
            f"Generating {args.batches} synthetic batches x {BATCH_SIZE} lines "
            f"across {SYNTHETIC_ASSET_COUNT} Pacific assets..."
        )
        batches = generate_synthetic_batches(args.batches)

    bbox_list = build_bbox_queries(args.bbox_queries)
    ingest_pool = ThreadLocalHttpPool(args.base_url)
    read_pool = ThreadLocalHttpPool(args.base_url)

    ingest_headers = {
        "Authorization": f"Bearer {ingest_token}",
        "Content-Type": "application/x-ndjson",
        "Accept": "application/json",
    }
    read_headers = {
        "Authorization": f"Bearer {operator_token}",
        "Accept": "application/json",
    }

    start_barrier = threading.Event()
    ingest_errors: list[str] = []
    read_errors: list[str] = []
    read_latencies_ms: list[float] = []

    def send_batch(batch_payload: bytes) -> dict[str, int]:
        start_barrier.wait()
        status, body = ingest_pool.request(
            "POST", "/api/v1/reports/batch", body=batch_payload, headers=ingest_headers
        )
        if status != 200:
            raise RuntimeError(
                f"POST /api/v1/reports/batch returned HTTP {status}: "
                f"{body.decode('utf-8', errors='replace')}"
            )
        parsed = json.loads(body.decode("utf-8"))
        return {
            "received": int(parsed.get("received", 0)),
            "accepted": int(parsed.get("accepted", 0)),
            "duplicates": int(parsed.get("duplicates", 0)),
            "rejected": int(parsed.get("rejected", 0)),
        }

    def run_bbox_query(bbox: str) -> float:
        start_barrier.wait()
        encoded_bbox = urllib.parse.quote(bbox, safe=",.-")
        t0 = time.perf_counter()
        status, body = read_pool.request(
            "GET", f"/api/v1/assets?bbox={encoded_bbox}", headers=read_headers
        )
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        if status != 200:
            raise RuntimeError(
                f"GET /api/v1/assets?bbox={bbox} returned HTTP {status}: "
                f"{body.decode('utf-8', errors='replace')}"
            )
        return elapsed_ms

    total_received = 0
    total_accepted = 0
    total_duplicates = 0
    total_rejected = 0

    read_workers = min(4, max(1, len(bbox_list))) if bbox_list else 1
    with (
        ThreadPoolExecutor(max_workers=args.connections) as ingest_exec,
        ThreadPoolExecutor(max_workers=read_workers) as read_exec,
    ):
        ingest_futures = [ingest_exec.submit(send_batch, b) for b in batches]
        read_futures = [read_exec.submit(run_bbox_query, bbox) for bbox in bbox_list]

        ingest_start = time.perf_counter()
        start_barrier.set()

        for fut in as_completed(ingest_futures):
            try:
                res = fut.result()
                total_received += res["received"]
                total_accepted += res["accepted"]
                total_duplicates += res["duplicates"]
                total_rejected += res["rejected"]
            except Exception as exc:
                ingest_errors.append(str(exc))

        ingest_elapsed_sec = max(1e-6, time.perf_counter() - ingest_start)

        for fut in as_completed(read_futures):
            try:
                read_latencies_ms.append(fut.result())
            except Exception as exc:
                read_errors.append(str(exc))

    lps = total_received / ingest_elapsed_sec
    sorted_lat = sorted(read_latencies_ms)
    p50_ms = statistics.median(sorted_lat) if sorted_lat else 0.0
    p95_ms = percentile(sorted_lat, 0.95)
    p99_ms = percentile(sorted_lat, 0.99)
    max_ms = sorted_lat[-1] if sorted_lat else 0.0

    print("\n=== Benchmark Results ===")
    print(f"Batches sent       : {len(batches)} (connections={args.connections})")
    print(f"Ingest duration    : {ingest_elapsed_sec:.3f} s")
    print(f"Sustained ingest   : {lps:.1f} lines/sec (threshold >= {args.min_lps:.1f})")
    print(
        f"Lines summary      : received={total_received}, accepted={total_accepted}, "
        f"duplicates={total_duplicates}, rejected={total_rejected}"
    )
    print(
        f"BBox reads ({len(read_latencies_ms)}/{len(bbox_list)}) : "
        f"p50={p50_ms:.2f} ms, p95={p95_ms:.2f} ms, p99={p99_ms:.2f} ms, max={max_ms:.2f} ms "
        f"(threshold p95 <= {args.max_p95_ms:.1f} ms)"
    )

    if ingest_errors:
        print(f"\nIngest errors ({len(ingest_errors)}): {ingest_errors[:3]}", file=sys.stderr)
        return 1
    if read_errors:
        print(f"\nBBox read errors ({len(read_errors)}): {read_errors[:3]}", file=sys.stderr)
        return 1

    passed = lps >= args.min_lps and (not sorted_lat or p95_ms <= args.max_p95_ms)
    if not passed:
        print("\nBENCHMARK FAILED: threshold(s) missed.", file=sys.stderr)
        return 1

    print("\nBENCHMARK PASSED.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
