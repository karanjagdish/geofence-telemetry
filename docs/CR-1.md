# CR-1 Zero-Downtime Migration Plan (`sourceType`)

**Change:** Introduce canonical `sourceType` (`SATELLITE | GROUND | MOBILE | UNKNOWN`) across telemetry ingest (`POST /api/v1/reports/batch`), current state (`asset_current`), track history (`GET /api/v1/assets/{assetId}/track?sourceType=...`), and the operator console (`v1.0.0 -> v1.1.0`).

---

## 1. Expand / Contract Sequence

| Phase | Action | Schema / Runtime State |
| :--- | :--- | :--- |
| **1. Pre-Expand (Prod 500M+ rows)** | Out-of-band `CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reports_asset_source_type_observed_report ON reports (asset_id, source_type, observed_at, report_id);` | No write blocking; Flyway `V2` skips index creation via `IF NOT EXISTS`. |
| **2. Expand (`V2__add_source_type.sql`)** | Add nullable `source_type TEXT` to `reports` and `asset_current`; add `CHECK (...) NOT VALID` constraints (`chk_reports_source_type`, `chk_asset_current_source_type`). | Metadata-only DDL; `v1.0.0` and `v1.1.0` run side by side safely. |
| **3. Rolling App Rollout (`v1.1.0`)** | Upgrade `backend-1` -> `nginx -s reload` -> `backend-2` + `nginx`. `v1.1.0` writes `source_type` on all new rows and resolves legacy `NULL` rows on read. | All new writes populate `source_type`; zero downtime. |
| **4. Throttled Backfill** | Keyset-batched `UPDATE` of `source_type` where `source_type IS NULL` on `reports` and `asset_current` (see Section 4). | Controlled I/O and WAL; autovacuum keeps up. |
| **5. Contract (Post-Backfill)** | `ALTER TABLE ... VALIDATE CONSTRAINT ...` followed by `SET NOT NULL` (optional `NOT NULL` check pattern for zero table-scan lock). | Constraints validated across 100% of rows without blocking traffic. |

---

## 2. PostgreSQL 16 Lock Impact Analysis

Flyway wraps migrations in a transaction, where `CREATE INDEX CONCURRENTLY` is forbidden by PostgreSQL. On large production tables (`500M` rows), `idx_reports_asset_source_type_observed_report` must be created out-of-band before `V2` runs so the `CREATE INDEX IF NOT EXISTS` inside `V2__add_source_type.sql` becomes an instant metadata check.

| DDL Statement | Lock Acquired | Table Scan / Rewrite? | Production Safety Notes |
| :--- | :--- | :--- | :--- |
| `ALTER TABLE ... ADD COLUMN source_type TEXT` (nullable, no default) | `ACCESS EXCLUSIVE` (brief metadata update) | No | Safe with `lock_timeout = '2s'` and retry loop; completes in `< 5 ms`. |
| `ADD CONSTRAINT ... CHECK (...) NOT VALID` | `SHARE ROW EXCLUSIVE` (blocks concurrent writes briefly for catalog check, allows reads) | No | Safe; `NOT VALID` skips full-table scan while enforcing new/updated rows immediately. |
| `CREATE INDEX CONCURRENTLY IF NOT EXISTS ...` (out-of-band) | `SHARE UPDATE EXCLUSIVE` (allows concurrent reads and writes) | Yes (2 passes, non-blocking) | Safe for 500M rows; requires 2–3x maintenance work mem and monitoring for invalid indexes. |
| `ALTER TABLE ... VALIDATE CONSTRAINT ...` | `SHARE UPDATE EXCLUSIVE` (allows concurrent reads and writes) | Yes (read-only scan) | Safe after backfill completes; never blocks `SELECT`, `INSERT`, or `UPDATE`. |
| `ALTER TABLE ... ALTER COLUMN source_type SET NOT NULL` | `ACCESS EXCLUSIVE` (full scan unless PG proves not-null via valid `CHECK (source_type IS NOT NULL)`) | Yes unless backed by validated `IS NOT NULL` check | Add `CHECK (source_type IS NOT NULL) NOT VALID`, validate with `SHARE UPDATE EXCLUSIVE`, then `SET NOT NULL` (or keep validated check). |

---

## 3. Mixed-Version Compatibility (`v1.0.0` + `v1.1.0`)

During a rolling upgrade, `backend-1` (`v1.1.0`) and `backend-2` (`v1.0.0`) process requests concurrently against the `V2` schema:

1. **`v1.0.0` writes to `V2` schema:** `v1.0.0` `INSERT` / `UPSERT` statements omit `source_type`, so PostgreSQL stores `NULL`. Because `source_type` is nullable and SQL `CHECK (source_type IN (...))` evaluates `NULL` as `UNKNOWN` (permitted), `v1.0.0` ingest succeeds without error.
2. **`v1.1.0` reads legacy or `v1.0.0`-written rows:** `SourceType.resolve(persistedSourceType, rawSource)` returns the persisted enum when valid and falls back to `SourceType.fromSource(rawSource)` (`SAT* -> SATELLITE`, `GND* -> GROUND`, `MOB* -> MOBILE`, else `UNKNOWN`) whenever `source_type IS NULL`.
3. **`v1.1.0` track filtering (`AssetRepository.findTrack`):** SQL predicates match `(source_type = :sourceType OR (source_type IS NULL AND starts_with(source, ...)))` (and negated prefix check for `UNKNOWN`), ensuring identical query results regardless of whether a row was written by `v1.0.0` or `v1.1.0`.
4. **R2 event-time safety:** `asset_current` upserts in both versions guard updates with `WHERE (EXCLUDED.observed_at, EXCLUDED.report_id) > (asset_current.observed_at, asset_current.report_id)`, so out-of-order `v1.0.0` writes never overwrite newer `v1.1.0` positions.

---

## 4. Throttled Backfill Strategy (500M-Row `reports` Table)

Never run a single unbounded `UPDATE reports SET source_type = ... WHERE source_type IS NULL`: on 500M rows it causes massive WAL spikes, replication lag, vacuum bloat, and lock contention.

- **Session guardrails per worker:**
  ```sql
  SET lock_timeout = '2s';
  SET statement_timeout = '10s';
  SET synchronous_commit = local;
  ```
- **Keyset pagination by `(observed_at, report_id)`** (uses existing `idx_reports_asset_observed_report` or `ctid` physical page-range scans `WHERE ctid >= '(start_page,0)'::tid AND ctid < '(end_page,0)'::tid` for zero index overhead across full-table backfill):
  - **Batch size:** `5,000` rows per transaction (or `256`–`512` heap pages per `ctid` slice).
  - **Idempotent classification:**
    ```sql
    UPDATE reports
    SET source_type = CASE
        WHEN starts_with(source, 'SAT') THEN 'SATELLITE'
        WHEN starts_with(source, 'GND') THEN 'GROUND'
        WHEN starts_with(source, 'MOB') THEN 'MOBILE'
        ELSE 'UNKNOWN'
    END
    WHERE ctid = ANY($1::tid[]) AND source_type IS NULL;
    ```
  - **Pacing & autovacuum safety:** Sleep `50–150 ms` between batches; pause automatically if `pg_stat_activity` shows active wait events (`Lock`) or `n_dead_tup` exceeds `5%` of table rows until autovacuum clears dead tuples; run `VACUUM (ANALYZE) reports` periodically during off-peak windows.
- **Small table (`asset_current`, ~3,000 rows):** Backfill in a single keyset loop of `500` rows/tx (`< 100 ms` total).

---

## 5. Per-Step Rollback Procedures

| Stage | Trigger | Rollback Procedure |
| :--- | :--- | :--- |
| **Before app rollout** (`V2` failed or aborted) | `CREATE INDEX CONCURRENTLY` failed (`pg_index.indisvalid = false`) or `V2` lock timeout | Drop invalid index (`DROP INDEX CONCURRENTLY IF EXISTS idx_reports_asset_source_type_observed_report;`). If `V2` failed before committing, no schema cleanup is needed; `v1.0.0` remains untouched. |
| **During `backend-1` canary** (`backend-1` at `v1.1.0`, `backend-2` at `v1.0.0`) | Elevated `5xx`, unexpected rejection spikes, or regression on `backend-1` | Set `BACKEND_1_TAG=1.0.0` in `.env`, run `docker compose up -d --no-build --no-deps backend-1`, wait for `/health`, then `docker compose exec -T nginx nginx -s reload`. Leave `V2` nullable columns in place—`v1.0.0` ignores them safely. |
| **After full `v1.1.0` rollout** (`backend-1`, `backend-2`, `nginx` at `v1.1.0`) | Post-cutover application regression before contract phase | Revert `BACKEND_1_TAG=1.0.0`, `BACKEND_2_TAG=1.0.0`, `FRONTEND_TAG=1.0.0`, recreate `backend-1` -> reload nginx -> recreate `backend-2` and `nginx`. Do **not** drop `source_type` columns under load; `v1.0.0` remains 100% compatible with the expanded `V2` schema. |
| **During backfill** | Replication/I/O lag or autovacuum saturation | Stop the backfill runner (`Ctrl-C` / cancel PID); partial progress is safe and resumable because `source_type IS NULL` rows remain valid under `NOT VALID` constraints and `v1.1.0` read fallback. |
