# CR-1: `sourceType` (v1.0.0 → v1.1.0)

**Change:** every report gets a mandatory `source_type`, derived from `source`. `SAT…` maps to `SATELLITE`, `GND…` to `GROUND` and `MOB…` to `MOBILE`; anything else, or no source, maps to `UNKNOWN`. The track endpoint returns it and filters on it.

**Constraints:** 500M rows under constant writes, and instances upgraded one at a time. No downtime, no failed requests, no long lock, and every step reversible.

**Approach:** expand → instances → backfill → contract. Flyway runs in a transaction at every instance start, before the instance serves traffic. It therefore keeps only the short expand (V2), run with `lock_timeout 5s`: on a lock wait it fails and the container retries, rather than queueing traffic. Three kinds of work stay out of Flyway and go into operator scripts in `deploy/sql`:

- `CREATE INDEX CONCURRENTLY`, which can't run in a transaction;
- an hours-long backfill;
- the contract, which may only run once no v1.0.0 instance remains, something an instance cannot know.

INSTALL.md (c) has the exact commands. `scripts/offline_smoke.sh` runs all of them, plus a rollback and re-upgrade of backend-1, under continuous ingest, read and console traffic, and asserts zero failed requests.

## Steps

| # | Step | Locks, duration | Verify | Roll back |
|---|---|---|---|---|
| 1 | **Expand** (`cr1-1-expand.sql`, all on v1.0.0): `ADD COLUMN IF NOT EXISTS source_type` on both tables; `CREATE INDEX CONCURRENTLY` on `(asset_id, source_type, observed_at, report_id)`. | ADD COLUMN: `ACCESS EXCLUSIVE`, catalog only, about 1 ms. Index: `SHARE UPDATE EXCLUSIVE`, so reads and writes go on. 3.5 s per 2M rows measured; at 500M about 15 min if linear, up to 1 h with the sort spilling to disk. | `expand complete`; index `indisvalid`. A re-run drops an invalid index left by an interrupted run. | `DROP INDEX CONCURRENTLY` and `DROP COLUMN` (catalog only). Only before step 2. |
| 2 | **backend-1 → 1.1.0**: V2 adds `CHECK (source_type IN (…)) NOT VALID` to both tables; its index and column statements are no-ops after step 1. Then reload nginx. | Two catalog-only `ACCESS EXCLUSIVE` locks and a momentary `SHARE` lock for the index-exists check; milliseconds. During the restart nginx retries on backend-2. | `docker compose ps`: healthy on 1.1.0; V2 successful in `flyway_schema_history`; ingest counts rising. | Tag back to 1.0.0, recreate, reload nginx. v1.0.0 ignores the column, and its Flyway ignores the newer V2. |
| 3 | **backend-2 → 1.1.0**, then reload nginx. | None; V2 is already applied. | As step 2. | As step 2. |
| 4 | **Console**: `console-sync` copies the 1.1.0 build into nginx's volume: new hashed assets first, then `index.html`. nginx keeps running. | None. | `/` serves the 1.1.0 `index.html`. | `console-sync` with `FRONTEND_TAG=1.0.0`. |
| 5 | **Backfill** (`cr1-2-backfill.sql`, all on 1.1.0): fills NULL `reports` rows in `report_id` order; recomputes `asset_current` rows a v1.0.0 in-place update left stale. | Row locks only: at most 5,000 `reports` rows per transaction (about 0.3 s each) and one `asset_current` row at a time. Ingest never updates `reports`, so the two cannot deadlock. | Ends with `reports_null 0` and `asset_current_null 0`. | Nothing to undo (values are derived). Ctrl-C stops it; a re-run resumes. |
| 6 | **Contract** (`cr1-3-contract.sql`): `CHECK (source_type IS NOT NULL) NOT VALID`, validate it and the V2 checks, `SET NOT NULL`, drop the helper. | ADD, SET NOT NULL and DROP: catalog only, milliseconds. The validated check spares SET NOT NULL its scan. VALIDATE: `SHARE UPDATE EXCLUSIVE` scans that block nothing; 0.4 s per 2M rows, roughly 10–30 min at 500M. | `contract complete`; `is_nullable = NO` on both tables. | `cr1-3-contract-rollback.sql` (`DROP NOT NULL`, catalog only), then steps 4, 3 and 2 back to 1.0.0. |

Every exclusive lock is catalog-only and taken with `lock_timeout 2s`, so it fails fast rather than queue live queries behind a long transaction. All scripts are safe to re-run.

## Before the final step

- Both backends run 1.1.0. After step 6 a v1.0.0 insert fails, because it writes no `source_type`.
- The backfill has reported `0`/`0`.
- No v1.0.0 instance starts again until `cr1-3-contract-rollback.sql` has run.

## Backfill at 500 million rows

The script as shipped ran at **about 13,400 rows/s**, pauses included: PostgreSQL 16 in a laptop Docker VM, on 2M rows, with the new index in place. That puts **500M rows at about 10–11 hours**. Commit latency dominates, so faster server storage shortens it. Because the script resumes where it stopped, it can also run off-peak over several nights.

How it stays out of the way of live traffic:

- Batches of 5,000 rows, each in its own short transaction. Locks stay brief, WAL is spread out, and autovacuum keeps up.
- A 50 ms pause between batches. Raise it, or run off-peak, to throttle further.
- `lock_timeout 2s`: the script gives up rather than wait in a lock queue.
- `asset_current` is updated one row per transaction, so the backfill never holds a lock that ingest's ordered multi-row upsert needs.
- Progress notices every 500k rows. `pg_stat_activity` and the ingest rate and p95 on `/actuator/prometheus` show its impact.

## Mixed versions (steps 2–4)

- v1.0.0 writes NULL, which the NOT VALID checks accept.
- v1.1.0 always derives the type from `source` and ignores a client-sent `sourceType`, so both versions accept the same input.
- The track filter classifies NULL rows by their `source` prefix.
- The current position (`asset_current`) is updated in place, and v1.0.0 leaves `source_type` unchanged there. v1.1.0 therefore derives the current position's type from `source` and never serves that column; step 5 corrects the stored value.

## Notes

- A **fresh v1.1.0 install** starts at V1 plus V2, so the column stays nullable until `cr1-3-contract.sql` runs (milliseconds on a new database; optional in INSTALL.md (a)). Every row v1.1.0 writes has a value regardless.
- **Without step 1**, V2 would build the index without `CONCURRENTLY` inside its transaction and block writes for the length of the build: about 1 s at demo scale, hours at 500M.
- **Bloat:** with the index built first, the backfill also writes index entries. On packed pages its updates are rarely HOT anyway; `REINDEX CONCURRENTLY` afterwards reclaims the space.
