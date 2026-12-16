-- CR-1 step 1, expand. Run while every instance is still v1.0.0; safe under live traffic.
-- Adds the nullable column (a catalog-only change) and builds the track index without
-- blocking writes. The V2 migration that v1.1.0 runs at startup then finds both and only
-- adds two NOT VALID checks, so no v1.1.0 start ever holds a long lock.
-- Re-runnable. Rollback, only before any v1.1.0 instance has started:
--   DROP INDEX CONCURRENTLY IF EXISTS idx_reports_asset_source_type_observed_report;
--   ALTER TABLE reports DROP COLUMN IF EXISTS source_type;
--   ALTER TABLE asset_current DROP COLUMN IF EXISTS source_type;
\set ON_ERROR_STOP on

-- Waiting for an exclusive lock would queue live queries behind us; give up fast instead.
SET lock_timeout = '2s';
ALTER TABLE reports ADD COLUMN IF NOT EXISTS source_type TEXT;
ALTER TABLE asset_current ADD COLUMN IF NOT EXISTS source_type TEXT;
RESET lock_timeout;

-- An interrupted earlier run leaves an INVALID index that IF NOT EXISTS would keep.
SELECT format('DROP INDEX CONCURRENTLY %I', c.relname)
FROM pg_index i
JOIN pg_class c ON c.oid = i.indexrelid
WHERE c.relname = 'idx_reports_asset_source_type_observed_report' AND NOT i.indisvalid
\gexec

-- SHARE UPDATE EXCLUSIVE: reads and writes continue while the index builds.
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_reports_asset_source_type_observed_report
    ON reports (asset_id, source_type, observed_at, report_id);

SELECT 'expand complete' AS status;
