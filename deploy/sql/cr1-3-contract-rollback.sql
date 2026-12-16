-- Rolls back CR-1 step 6 so v1.0.0 instances (which write NULL source_type) can run again.
-- Catalog-only changes, milliseconds each. Re-runnable. The validated value checks stay:
-- they accept NULL.
\set ON_ERROR_STOP on
SET lock_timeout = '2s';
ALTER TABLE reports ALTER COLUMN source_type DROP NOT NULL;
ALTER TABLE asset_current ALTER COLUMN source_type DROP NOT NULL;
ALTER TABLE reports DROP CONSTRAINT IF EXISTS chk_reports_source_type_not_null;
ALTER TABLE asset_current DROP CONSTRAINT IF EXISTS chk_asset_current_source_type_not_null;
SELECT 'contract rolled back' AS status;
