# Runbook

Run everything from the install directory; nothing beyond Docker is needed. Two shortcuts:

- `MET` = `docker compose exec -T backend-1 sh -c 'wget -qO- 127.0.0.1:8081/actuator/prometheus'`. This reads the internal metrics port; use `backend-2` for the other instance. nginx returns 404 for `/actuator`.
- `SQL` = `docker compose exec -T postgres psql -U geofence -d geofence -c`.

Logs are JSON (`docker compose logs --since 10m backend-1`). Each line carries `requestId`, which equals the `X-Request-Id` response header and appears in nginx's access log, so a request can be followed end to end.

## Slow ingest

1. Run `docker compose ps`. With one backend down, the other carries all traffic at half the capacity.
2. Read `MET` and check:
   - `hikaricp_connections_pending > 0`: all 15 connections are busy, so go to step 3.
   - A rising `telemetry_ingest_batch_duration_seconds_max`: the database is slow.
   - Many `telemetry_ingest_lines_total{outcome="rejected"}`: the upstream data is bad; nothing is slow. `SQL "SELECT code, count(*) FROM rejected_reports WHERE received_at > now() - interval '10 min' GROUP BY 1"` shows why.
3. Find what sessions are waiting on:
   `SQL "SELECT pid, pg_blocking_pids(pid) blocked_by, wait_event_type, wait_event, now()-xact_start age, left(query,60) FROM pg_stat_activity WHERE state <> 'idle' ORDER BY age DESC LIMIT 20"`
   - `advisory` waits: batches for the same assets serialise by design (R2).
   - `relation` waits with a `blocked_by`: DDL or a long transaction is in the way. End it with `SQL "SELECT pg_terminate_backend(<pid>)"`.
   - `IO` waits, or a running `cr1-2-backfill`: the disk is the limit. Stop the backfill with Ctrl-C; it resumes later.
4. Run `docker stats --no-stream` to check CPU and memory.

## Console stops updating

Positions come from a 500 ms poll of `/api/v1/live/assets`; alerts arrive over SSE from `/api/v1/live/events`. The top bar shows `RECONNECTING` while the SSE stream is down.

1. Check the API through nginx: `docker compose exec -T nginx wget -qO- 127.0.0.1:8080/health`.
2. Read the `status` of `/api/v1/live/` requests in `docker compose logs --since 5m nginx`:
   - `401`: the session expired (8 h by default). Sign in again.
   - `502` or `504` right after a backend was recreated: nginx is using the old address. Run `docker compose exec -T nginx nginx -s reload`.
3. Positions stale while the API is healthy: if `telemetry_ingest_lines_total` in `MET` is flat, and so is `received` in `GET /api/v1/stats`, the feed has stopped, not the console.
4. Alerts missing: check `alerts_outbox_lag` and `sse_connections_active` in `MET` on both backends. A growing lag means the 200 ms outbox poller cannot reach the database; look for `Skipping alert_outbox poll cycle` in the logs. Restarting a backend (`docker compose restart backend-1`, then reload nginx) loses nothing, because clients reconnect with `Last-Event-ID` and replay.
5. After an upgrade, a browser reload picks up the console build that `console-sync` installed.

## A claim hangs

A claim is one transaction: it locks the alert row (`SELECT … FOR UPDATE`), then writes the alert, an audit row and an outbox row. A hang means it is waiting for that row lock or for a pool connection.

1. Find who holds the lock:
   `SQL "SELECT pid, pg_blocking_pids(pid) blocked_by, state, now()-xact_start age, left(query,60) FROM pg_stat_activity WHERE cardinality(pg_blocking_pids(pid)) > 0 OR state = 'idle in transaction'"`
   A blocker that is `idle in transaction` holds the row while doing nothing. End it with `pg_terminate_backend(<pid>)`. The claim then completes, or returns 409 if the other transaction had claimed the alert.
2. If `hikaricp_connections_pending > 0` in `MET`, the claim is queued behind other work; use step 3 of slow ingest to find it.
3. Check whether the claim actually succeeded:
   `SQL "SELECT status, claimed_by, claimed_at FROM alerts WHERE alert_id = '<id>'"`. If the alert is `CLAIMED` but the console disagrees, the event was missed: see "Console stops updating", step 4. A `409 ALERT_ALREADY_CLAIMED` means another operator won the race, which is expected.
4. Follow the request: find the `X-Request-Id` from the browser's network panel in `docker compose logs --since 15m backend-1 backend-2`.
