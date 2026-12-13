-- Geofence Telemetry initial schema (PostgreSQL 16)

CREATE TABLE zones (
    zone_id    VARCHAR(64) PRIMARY KEY,
    name       VARCHAR(255) NOT NULL,
    zone_class VARCHAR(32) NOT NULL CHECK (zone_class IN ('RESTRICTED', 'ADVISORY')),
    geojson    TEXT NOT NULL
);

CREATE TABLE reports (
    report_id   VARCHAR(64) PRIMARY KEY,
    asset_id    VARCHAR(32) NOT NULL,
    kind        VARCHAR(32),
    observed_at TIMESTAMPTZ NOT NULL,
    lat         DOUBLE PRECISION NOT NULL,
    lon         DOUBLE PRECISION NOT NULL,
    speed_kn    DOUBLE PRECISION,
    heading_deg DOUBLE PRECISION,
    source      VARCHAR(128),
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_reports_asset_observed_report
    ON reports (asset_id, observed_at, report_id);

CREATE TABLE asset_current (
    asset_id    VARCHAR(32) PRIMARY KEY,
    report_id   VARCHAR(64) NOT NULL,
    observed_at TIMESTAMPTZ NOT NULL,
    lat         DOUBLE PRECISION NOT NULL,
    lon         DOUBLE PRECISION NOT NULL,
    kind        VARCHAR(32),
    speed_kn    DOUBLE PRECISION,
    heading_deg DOUBLE PRECISION,
    source      VARCHAR(128),
    zone_ids    TEXT NOT NULL DEFAULT '[]',
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_asset_current_lat_lon
    ON asset_current (lat, lon);

CREATE INDEX idx_asset_current_updated_at
    ON asset_current (updated_at);

CREATE TABLE alerts (
    alert_id            VARCHAR(64) PRIMARY KEY,
    asset_id            VARCHAR(32) NOT NULL,
    zone_id             VARCHAR(64) NOT NULL,
    status              VARCHAR(16) NOT NULL CHECK (status IN ('OPEN', 'CLAIMED', 'RESOLVED')),
    opened_at           TIMESTAMPTZ NOT NULL,
    trigger_report_id   VARCHAR(64) NOT NULL,
    trigger_observed_at TIMESTAMPTZ NOT NULL,
    claimed_by          VARCHAR(128),
    claimed_at          TIMESTAMPTZ,
    resolved_by         VARCHAR(128),
    resolved_at         TIMESTAMPTZ,
    resolution_note     VARCHAR(500)
);

CREATE UNIQUE INDEX uq_alerts_active
    ON alerts (asset_id, zone_id)
    WHERE status IN ('OPEN', 'CLAIMED');

CREATE INDEX idx_alerts_opened_at_alert_id
    ON alerts (opened_at, alert_id);

CREATE TABLE alert_audit (
    id          BIGSERIAL PRIMARY KEY,
    alert_id    VARCHAR(64) NOT NULL REFERENCES alerts (alert_id),
    at          TIMESTAMPTZ NOT NULL,
    actor       VARCHAR(128) NOT NULL,
    action      VARCHAR(16) NOT NULL CHECK (action IN ('OPENED', 'CLAIMED', 'RELEASED', 'RESOLVED')),
    from_status VARCHAR(16),
    to_status   VARCHAR(16) NOT NULL CHECK (to_status IN ('OPEN', 'CLAIMED', 'RESOLVED'))
);

CREATE INDEX idx_alert_audit_alert_id_id
    ON alert_audit (alert_id, id);

CREATE TABLE alert_outbox (
    seq        BIGSERIAL PRIMARY KEY,
    alert_id   VARCHAR(64) NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_alert_outbox_created_at
    ON alert_outbox (created_at);

CREATE TABLE rejected_reports (
    id          BIGSERIAL PRIMARY KEY,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    code        VARCHAR(32) NOT NULL,
    detail      TEXT,
    raw_line    TEXT NOT NULL
);

CREATE TABLE ingest_stats_buckets (
    bucket_id  SMALLINT PRIMARY KEY CHECK (bucket_id BETWEEN 0 AND 15),
    received   BIGINT NOT NULL DEFAULT 0,
    accepted   BIGINT NOT NULL DEFAULT 0,
    duplicates BIGINT NOT NULL DEFAULT 0,
    rejected   BIGINT NOT NULL DEFAULT 0
);

INSERT INTO ingest_stats_buckets (bucket_id, received, accepted, duplicates, rejected)
SELECT i, 0, 0, 0, 0
FROM generate_series(0, 15) AS s(i);
