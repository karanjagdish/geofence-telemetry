import {
  useInfiniteQuery,
  useMutation,
  useQuery,
  useQueryClient,
} from '@tanstack/react-query';
import {
  claimAlert,
  getAlertAudit,
  getAlerts,
  releaseAlert,
  resolveAlert,
} from '../services/alertService';
import { ApiError } from '../services/apiClient';
import type { Alert, AlertStatus, AlertsPage, AuditResponse } from '../types/api';

export type AlertFilterStatus = 'ALL' | AlertStatus;

export interface UseAlertsOptions {
  status: AlertFilterStatus;
  assetId?: string;
  zoneId?: string;
  limit?: number;
  enabled: boolean;
}

export interface AlertConflictNotice {
  status: number;
  code: string;
  alertId: string;
  message: string;
}

const DEFAULT_ALERTS_PAGE_SIZE = 50;
export const MAX_RESOLUTION_NOTE_LENGTH = 500;

export function validateResolutionNote(note: string): string | null {
  const trimmed = note.trim();
  if (trimmed.length === 0) {
    return 'Resolution note is required (1–500 non-blank characters).';
  }
  if (note.length > MAX_RESOLUTION_NOTE_LENGTH) {
    return `Resolution note must be ${MAX_RESOLUTION_NOTE_LENGTH} characters or fewer (currently ${note.length}).`;
  }
  return null;
}

export function formatAlertConflict(alertId: string, error: unknown): AlertConflictNotice {
  if (error instanceof ApiError) {
    const detail = error.problem.detail?.trim();
    switch (error.code) {
      case 'ALERT_ALREADY_CLAIMED':
        return {
          status: error.status,
          code: error.code,
          alertId,
          message: detail
            ? `Conflict (${error.code}): ${detail} Queue refreshed.`
            : `Conflict (${error.code}): Alert ${alertId} was already claimed by another operator. Queue refreshed.`,
        };
      case 'INVALID_STATE':
        return {
          status: error.status,
          code: error.code,
          alertId,
          message: detail
            ? `Conflict (${error.code}): ${detail} Queue refreshed.`
            : `Conflict (${error.code}): Alert ${alertId} changed state before your request completed. Queue refreshed.`,
        };
      case 'NOT_ALERT_OWNER':
        return {
          status: error.status,
          code: error.code,
          alertId,
          message: detail
            ? `Forbidden (${error.code}): ${detail} Queue refreshed.`
            : `Forbidden (${error.code}): Only the owning operator or a supervisor can update alert ${alertId}.`,
        };
      default:
        return {
          status: error.status,
          code: error.code,
          alertId,
          message: `${error.status} ${error.code}: ${detail ?? error.problem.title}`,
        };
    }
  }

  return {
    status: 0,
    code: 'NETWORK_ERROR',
    alertId,
    message: `Unable to update alert ${alertId}. Check your connection and retry.`,
  };
}

export function useAlerts({
  status,
  assetId,
  zoneId,
  limit = DEFAULT_ALERTS_PAGE_SIZE,
  enabled,
}: UseAlertsOptions) {
  return useInfiniteQuery<AlertsPage>({
    queryKey: ['alerts', { status, assetId: assetId ?? null, zoneId: zoneId ?? null, limit }],
    initialPageParam: null as string | null,
    queryFn: ({ pageParam, signal }) =>
      getAlerts(
        {
          status: status === 'ALL' ? undefined : status,
          assetId,
          zoneId,
          limit,
          cursor: typeof pageParam === 'string' ? pageParam : undefined,
        },
        signal,
      ),
    getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
    enabled,
  });
}

export function useAlertAudit(alertId: string | null, enabled: boolean) {
  return useQuery<AuditResponse>({
    queryKey: ['alert-audit', alertId],
    queryFn: ({ signal }) => getAlertAudit(alertId!, signal),
    enabled: enabled && alertId !== null,
  });
}

export interface UseAlertMutationsOptions {
  onConflict?: (conflict: AlertConflictNotice) => void;
  onSuccess?: (alert: Alert, action: 'claim' | 'release' | 'resolve') => void;
}

export function useAlertMutations({
  onConflict,
  onSuccess,
}: UseAlertMutationsOptions = {}) {
  const queryClient = useQueryClient();

  const handleMutationError = (alertId: string, error: unknown) => {
    if (error instanceof ApiError && (error.status === 409 || error.status === 403)) {
      void queryClient.invalidateQueries({ queryKey: ['alerts'] });
      void queryClient.invalidateQueries({ queryKey: ['alert-audit', alertId] });
    }
    onConflict?.(formatAlertConflict(alertId, error));
  };

  const handleMutationSuccess = (
    alert: Alert,
    action: 'claim' | 'release' | 'resolve',
  ) => {
    void queryClient.invalidateQueries({ queryKey: ['alerts'] });
    void queryClient.invalidateQueries({ queryKey: ['alert-audit', alert.alertId] });
    onSuccess?.(alert, action);
  };

  const claimMutation = useMutation({
    mutationFn: (alertId: string) => claimAlert(alertId),
    onSuccess: (alert) => handleMutationSuccess(alert, 'claim'),
    onError: (error, alertId) => handleMutationError(alertId, error),
  });

  const releaseMutation = useMutation({
    mutationFn: (alertId: string) => releaseAlert(alertId),
    onSuccess: (alert) => handleMutationSuccess(alert, 'release'),
    onError: (error, alertId) => handleMutationError(alertId, error),
  });

  const resolveMutation = useMutation({
    mutationFn: ({ alertId, note }: { alertId: string; note: string }) =>
      resolveAlert(alertId, note),
    onSuccess: (alert) => handleMutationSuccess(alert, 'resolve'),
    onError: (error, variables) => handleMutationError(variables.alertId, error),
  });

  return {
    claimMutation,
    releaseMutation,
    resolveMutation,
  };
}
