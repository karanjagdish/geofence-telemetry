-- CR-1 step 5, backfill. Run when every instance is v1.1.0 (v1.0.0 keeps writing NULLs).
-- reports: fills NULL source_type in key order, 5,000 rows per transaction with a 50 ms
-- pause, so locks are short, WAL is spread out and autovacuum keeps up.
-- asset_current: recomputes every row that differs, one row per transaction, because a
-- v1.0.0 update can leave a stale non-NULL value there.
-- Safe to stop at any time (Ctrl-C) and re-run: finished rows are skipped.
\set ON_ERROR_STOP on
SET lock_timeout = '2s';

DO $$
DECLARE
    last_id text := '';
    ids text[];
    batches bigint := 0;
    filled bigint := 0;
    n bigint;
BEGIN
    LOOP
        SELECT array_agg(report_id ORDER BY report_id) INTO ids
        FROM (SELECT report_id FROM reports WHERE report_id > last_id ORDER BY report_id LIMIT 5000) page;
        EXIT WHEN ids IS NULL;

        UPDATE reports
        SET source_type = CASE
            WHEN starts_with(source, 'SAT') THEN 'SATELLITE'
            WHEN starts_with(source, 'GND') THEN 'GROUND'
            WHEN starts_with(source, 'MOB') THEN 'MOBILE'
            ELSE 'UNKNOWN'
        END
        WHERE report_id = ANY (ids) AND source_type IS NULL;
        GET DIAGNOSTICS n = ROW_COUNT;

        filled := filled + n;
        batches := batches + 1;
        last_id := ids[array_upper(ids, 1)];
        COMMIT;
        IF batches % 100 = 0 THEN
            RAISE NOTICE 'reports: % rows scanned, % filled', batches * 5000, filled;
        END IF;
        PERFORM pg_sleep(0.05);
    END LOOP;
    RAISE NOTICE 'reports: done, % rows filled', filled;
END $$;

DO $$
DECLARE
    a record;
    fixed bigint := 0;
BEGIN
    FOR a IN
        SELECT asset_id FROM asset_current ORDER BY asset_id
    LOOP
        -- Re-derive under the row lock: ingest may have moved the asset since the scan.
        UPDATE asset_current
        SET source_type = CASE
            WHEN starts_with(source, 'SAT') THEN 'SATELLITE'
            WHEN starts_with(source, 'GND') THEN 'GROUND'
            WHEN starts_with(source, 'MOB') THEN 'MOBILE'
            ELSE 'UNKNOWN'
        END
        WHERE asset_id = a.asset_id
          AND source_type IS DISTINCT FROM CASE
            WHEN starts_with(source, 'SAT') THEN 'SATELLITE'
            WHEN starts_with(source, 'GND') THEN 'GROUND'
            WHEN starts_with(source, 'MOB') THEN 'MOBILE'
            ELSE 'UNKNOWN'
          END;
        IF FOUND THEN
            fixed := fixed + 1;
        END IF;
        COMMIT;
    END LOOP;
    RAISE NOTICE 'asset_current: done, % rows fixed', fixed;
END $$;

SELECT
    (SELECT count(*) FROM reports WHERE source_type IS NULL) AS reports_null,
    (SELECT count(*) FROM asset_current WHERE source_type IS NULL) AS asset_current_null;
