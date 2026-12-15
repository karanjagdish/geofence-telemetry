# Operational Runbook (`geofence-telemetry`)

Quick-reference triage and recovery procedures for on-call operators running the 4-container Compose stack (`postgres`, `backend-1`, `backend-2`, `nginx`).

---

## 1. Quick-Start Log Diagnostics & Request Correlation

Nginx assigns (or forwards) `X-Request-Id` on every request, returns it as an HTTP response header, logs it in JSON access logs, and passes it to backends where `RequestCorrelationFilter` binds `requestId`, `instanceId`, and `user` to structured JSON stdout logs (`AsyncAppender`).

```bash
# Check container health & status
docker compose -f deploy/docker-compose.yml ps

# Tail structured JSON logs across edge and backends
docker compose -f deploy/docker-compose.yml logs -f --tail=200 nginx backend-1 backend-2

# Correlate a specific client error across Nginx and both backends by X-Request-Id
docker compose -f deploy/docker-compose.yml logs --no-color nginx backend-1 backend-2 \
  | grep "<REQUEST_ID>"
```

**Fast checks:**
- `502`/`504` from Nginx right after backend recreation -> stale upstream container IP in Nginx worker; run `nginx -s reload` (Section 4).
- `401`/`403` spikes -> verify `JWT_SECRET` matches across both backends and mounted `users.json` permissions/contents.

---

## 2. Internal Metrics & Prometheus Triage (`:8081`)

Spring Boot Actuator + Micrometer runs on internal port **`8081`**. Nginx intentionally blocks external `/actuator/*` requests (`404` on `:8080`). Always query `:8081` inside the container:

```bash
# Confirm external edge blocks /actuator/* (expected: HTTP 404)
curl -i http://localhost:8080/actuator/prometheus

# Scrape live Micrometer/Prometheus metrics from backend-1 or backend-2
docker compose -f deploy/docker-compose.yml exec -T backend-1 \
  curl -fsS http://localhost:8081/actuator/prometheus
```

**Key metrics to inspect:**
- `hikaricp_connections_active`, `hikaricp_connections_pending`, `hikaricp_connections_acquire_seconds` — DB pool saturation (default `DB_POOL_MAX_SIZE=15` per backend, `30` total).
- `telemetry_ingest_lines_total{outcome="accepted|duplicate|rejected"}` & `telemetry_ingest_batch_duration_seconds` — ingest throughput and validation drops.
- `alerts_transitions_total{action="opened|claimed|released|resolved|conflict"}` — workflow conflicts (`409`) vs transitions.
- `alerts_outbox_lag` & `sse_connections_active` — SSE fan-out health (`alert_outbox` poller runs every `200 ms`).
- `http_server_requests_seconds` (`0.5`, `0.95`, `0.99`) — per-route latency quantiles.

---

## 3. PostgreSQL, Lock Waits & `alert_outbox` Health

```bash
# Active queries, idle-in-transaction sessions, and lock waits
docker compose -f deploy/docker-compose.yml exec -T postgres \
  psql -U geofence -d geofence -c "
    SELECT pid, state, wait_event_type, wait_event, now() - query_start AS duration, left(query, 90) AS sql
    FROM pg_stat_activity
    WHERE datname = 'geofence' AND state <> 'idle'
    ORDER BY duration DESC;"

# Check blocking locks (e.g., advisory locks or alert row FOR UPDATE contention)
docker compose -f deploy/docker-compose.yml exec -T postgres \
  psql -U geofence -d geofence -c "
    SELECT blocked.pid AS blocked_pid, blocking.pid AS blocking_pid,
           now() - blocked.query_start AS waiting_for, left(blocked.query, 80) AS blocked_sql
    FROM pg_locks bl
    JOIN pg_stat_activity blocked ON blocked.pid = bl.pid
    JOIN pg_locks kl ON kl.locktype = bl.locktype
      AND kl.database IS NOT DISTINCT FROM bl.database
      AND kl.relation IS NOT DISTINCT FROM bl.relation
      AND kl.objid IS NOT DISTINCT FROM bl.objid
      AND kl.pid <> bl.pid
    JOIN pg_stat_activity blocking ON blocking.pid = kl.pid
    WHERE NOT bl.granted;"

# Check alert_outbox backlog and recent rows (24h retention pruned automatically)
docker compose -f deploy/docker-compose.yml exec -T postgres \
  psql -U geofence -d geofence -c "
    SELECT count(*) AS total_rows, min(seq) AS min_seq, max(seq) AS max_seq, max(created_at) AS newest
    FROM alert_outbox;"
```

**SSE & live-feed triage:**
- Verify SSE stream directly through Nginx using an `OPERATOR` JWT (`curl -N -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/v1/live/events`). Expect an immediate `: connected` comment and periodic `: keepalive` heartbeats (`proxy_read_timeout 3600s`, `gzip off`, `X-Accel-Buffering: no`).
- If `alerts_outbox_lag` grows continuously on one instance, check that instance's logs for `DataAccessException` or thread starvation and perform a single-instance rolling restart.

---

## 4. Safe Single-Instance Rolling Restart & Recovery

Never recreate both backends simultaneously during live traffic. Always drain/restart one instance at a time and reload Nginx so its upstream DNS cache refreshes immediately:

```bash
# 1. Recreate or restart backend-1 and wait until healthy
docker compose -f deploy/docker-compose.yml up -d --no-build --no-deps backend-1
until docker compose -f deploy/docker-compose.yml exec -T backend-1 \
  curl -fsS http://localhost:8080/health >/dev/null; do sleep 2; done

# 2. Refresh Nginx upstream DNS resolution for backend-1
docker compose -f deploy/docker-compose.yml exec -T nginx nginx -s reload

# 3. Repeat for backend-2 (if needed)
docker compose -f deploy/docker-compose.yml up -d --no-build --no-deps backend-2
until docker compose -f deploy/docker-compose.yml exec -T backend-2 \
  curl -fsS http://localhost:8080/health >/dev/null; do sleep 2; done
docker compose -f deploy/docker-compose.yml exec -T nginx nginx -s reload
```

If `postgres` restarted unexpectedly, verify `pg_isready`, confirm both backends reconnect (check `/health` and `alerts_outbox_lag`), and verify active browser clients auto-resync via `Last-Event-ID` without requiring a page reload.
