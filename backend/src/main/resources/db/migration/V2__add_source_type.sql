-- Geofence Telemetry CR-1 (v1.1.0) zero-downtime expand migration (PostgreSQL 16)
--
-- Mixed-version compatibility (v1.0.0 + v1.1.0 running concurrently):
--   * Nullable source_type TEXT columns are metadata-only operations in PostgreSQL 16
--     (no table rewrite, no long ACCESS EXCLUSIVE lock).
--   * v1.0.0 instances omit source_type on INSERT/UPDATE and write NULL without error.
--   * CHECK constraints are added as NOT VALID (metadata-only, no full-table scan lock);
--     NULL satisfies SQL CHECK semantics during the mixed-version expand window.
--   * Production 500M-row rollout procedure (documented in docs/CR-1.md):
--       1. Create the supporting track index out-of-band before/during expand using
--          CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reports_asset_source_type_observed_report
--          (Flyway runs migrations inside a transaction where CONCURRENTLY is disallowed;
--          IF NOT EXISTS makes the statement below a fast no-op when already created).
--       2. Roll out v1.1.0 instances one by one so all new writes populate source_type.
--       3. Run throttled batched backfill on rows WHERE source_type IS NULL.
--       4. Run VALIDATE CONSTRAINT (SHARE UPDATE EXCLUSIVE) and SET NOT NULL in contract phase.

ALTER TABLE reports
    ADD COLUMN IF NOT EXISTS source_type TEXT;

ALTER TABLE asset_current
    ADD COLUMN IF NOT EXISTS source_type TEXT;

ALTER TABLE reports
    ADD CONSTRAINT chk_reports_source_type
        CHECK (source_type IN ('SATELLITE', 'GROUND', 'MOBILE', 'UNKNOWN')) NOT VALID;

ALTER TABLE asset_current
    ADD CONSTRAINT chk_asset_current_source_type
        CHECK (source_type IN ('SATELLITE', 'GROUND', 'MOBILE', 'UNKNOWN')) NOT VALID;

CREATE INDEX IF NOT EXISTS idx_reports_asset_source_type_observed_report
    ON reports (asset_id, source_type, observed_at, report_id);
