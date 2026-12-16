-- CR-1 step 6, contract: makes source_type mandatory.
-- Before running: every instance is v1.1.0 (a v1.0.0 write would now fail) and the backfill
-- reported 0 NULL rows. Each statement is its own short transaction. Re-runnable.
-- Rollback: cr1-3-contract-rollback.sql, then v1.0.0 instances can run again.
\set ON_ERROR_STOP on

-- ACCESS EXCLUSIVE, catalog only (milliseconds). Give up fast rather than queue traffic.
SET lock_timeout = '2s';
DO $$ BEGIN
    ALTER TABLE reports ADD CONSTRAINT chk_reports_source_type_not_null
        CHECK (source_type IS NOT NULL) NOT VALID;
EXCEPTION WHEN duplicate_object THEN NULL;
END $$;
DO $$ BEGIN
    ALTER TABLE asset_current ADD CONSTRAINT chk_asset_current_source_type_not_null
        CHECK (source_type IS NOT NULL) NOT VALID;
EXCEPTION WHEN duplicate_object THEN NULL;
END $$;

-- SHARE UPDATE EXCLUSIVE: a full scan that does not block reads or writes, so waiting for
-- the lock (e.g. behind autovacuum) is harmless.
SET lock_timeout = 0;
ALTER TABLE reports VALIDATE CONSTRAINT chk_reports_source_type_not_null;
ALTER TABLE reports VALIDATE CONSTRAINT chk_reports_source_type;
ALTER TABLE asset_current VALIDATE CONSTRAINT chk_asset_current_source_type_not_null;
ALTER TABLE asset_current VALIDATE CONSTRAINT chk_asset_current_source_type;

-- ACCESS EXCLUSIVE, but no scan: the validated IS NOT NULL check already proves it.
SET lock_timeout = '2s';
ALTER TABLE reports ALTER COLUMN source_type SET NOT NULL;
ALTER TABLE asset_current ALTER COLUMN source_type SET NOT NULL;
ALTER TABLE reports DROP CONSTRAINT IF EXISTS chk_reports_source_type_not_null;
ALTER TABLE asset_current DROP CONSTRAINT IF EXISTS chk_asset_current_source_type_not_null;

SELECT 'contract complete' AS status;
