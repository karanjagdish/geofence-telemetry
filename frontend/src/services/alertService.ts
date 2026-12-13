import type {
  Alert,
  AlertStatus,
  AlertsPage,
  AuditResponse,
} from '../types/api';
import { apiRequest } from './apiClient';
import {
  isMockModeEnabled,
  mockClaimAlert,
  mockGetAlertAudit,
  mockGetAlerts,
  mockReleaseAlert,
  mockResolveAlert,
} from './mockAdapter';

export interface AlertsQuery {
  status?: AlertStatus;
  assetId?: string;
  zoneId?: string;
  limit?: number;
  cursor?: string;
}

export async function getAlerts(
  query: AlertsQuery = {},
  signal?: AbortSignal,
): Promise<AlertsPage> {
  if (isMockModeEnabled()) {
    return mockGetAlerts(query);
  }
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  if (query.assetId) params.set('assetId', query.assetId);
  if (query.zoneId) params.set('zoneId', query.zoneId);
  if (query.limit !== undefined) params.set('limit', String(query.limit));
  if (query.cursor) params.set('cursor', query.cursor);

  const qs = params.toString();
  const suffix = qs ? `?${qs}` : '';
  return apiRequest<AlertsPage>(`/api/v1/alerts${suffix}`, { signal });
}

export async function getAlertAudit(
  alertId: string,
  signal?: AbortSignal,
): Promise<AuditResponse> {
  if (isMockModeEnabled()) {
    return mockGetAlertAudit(alertId);
  }
  return apiRequest<AuditResponse>(
    `/api/v1/alerts/${encodeURIComponent(alertId)}/audit`,
    { signal },
  );
}

export async function claimAlert(alertId: string): Promise<Alert> {
  if (isMockModeEnabled()) {
    return mockClaimAlert(alertId);
  }
  return apiRequest<Alert>(
    `/api/v1/alerts/${encodeURIComponent(alertId)}/claim`,
    { method: 'POST' },
  );
}

export async function releaseAlert(alertId: string): Promise<Alert> {
  if (isMockModeEnabled()) {
    return mockReleaseAlert(alertId);
  }
  return apiRequest<Alert>(
    `/api/v1/alerts/${encodeURIComponent(alertId)}/release`,
    { method: 'POST' },
  );
}

export async function resolveAlert(alertId: string, note: string): Promise<Alert> {
  if (isMockModeEnabled()) {
    return mockResolveAlert(alertId, note);
  }
  return apiRequest<Alert>(
    `/api/v1/alerts/${encodeURIComponent(alertId)}/resolve`,
    {
      method: 'POST',
      body: { note },
    },
  );
}
