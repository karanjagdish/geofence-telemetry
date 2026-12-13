import { useMemo, useState } from 'react';
import { AlertTriangle, RefreshCw, X } from 'lucide-react';
import { useAlertMutations, useAlerts } from '../../hooks/useAlerts';
import type { AlertConflictNotice, AlertFilterStatus } from '../../hooks/useAlerts';
import type { Alert, AuthUser, ZoneDefinition } from '../../types/api';
import { AlertCard } from './AlertCard';
import styles from './AlertPanel.module.css';

export interface AlertPanelProps {
  zones: readonly ZoneDefinition[];
  user: AuthUser | null;
  selectedAssetId: string | null;
  onFocusAsset: (alert: Alert) => void;
  onConflictNotice?: (notice: AlertConflictNotice) => void;
}

const FILTER_OPTIONS: ReadonlyArray<{ value: AlertFilterStatus; label: string }> = [
  { value: 'ALL', label: 'All' },
  { value: 'OPEN', label: 'Open' },
  { value: 'CLAIMED', label: 'Claimed' },
  { value: 'RESOLVED', label: 'Resolved' },
];

export function AlertPanel({
  zones,
  user,
  selectedAssetId,
  onFocusAsset,
  onConflictNotice,
}: AlertPanelProps) {
  const [statusFilter, setStatusFilter] = useState<AlertFilterStatus>('ALL');
  const [conflictNotice, setConflictNotice] = useState<AlertConflictNotice | null>(null);

  const zoneNamesById = useMemo(() => {
    const map = new Map<string, string>();
    for (const z of zones) {
      map.set(z.zoneId, z.name);
    }
    return map;
  }, [zones]);

  const alertsQuery = useAlerts({
    status: statusFilter,
    limit: 50,
    enabled: user !== null,
  });

  const { claimMutation, releaseMutation, resolveMutation } = useAlertMutations({
    onConflict: (notice) => {
      setConflictNotice(notice);
      onConflictNotice?.(notice);
    },
    onSuccess: (_alert, action) => {
      if (conflictNotice && (action === 'claim' || action === 'release' || action === 'resolve')) {
        setConflictNotice(null);
      }
    },
  });

  const alerts = useMemo(
    () => alertsQuery.data?.pages.flatMap((page) => page.items) ?? [],
    [alertsQuery.data],
  );

  const isMutating =
    claimMutation.isPending || releaseMutation.isPending || resolveMutation.isPending;

  return (
    <section className={styles.panel} aria-labelledby="alert-queue-heading">
      <header className={styles.header}>
        <div className={styles.titleRow}>
          <h2 id="alert-queue-heading" className={styles.heading}>
            Alert Queue
          </h2>
          <span className={styles.countBadge} aria-label={`${alerts.length} alerts loaded`}>
            {alerts.length}
          </span>
          <button
            type="button"
            className={styles.refreshBtn}
            onClick={() => void alertsQuery.refetch()}
            disabled={alertsQuery.isFetching}
            aria-label="Refresh alert queue"
          >
            <RefreshCw size={14} aria-hidden="true" />
          </button>
        </div>

        <div className={styles.filters} role="group" aria-label="Filter alerts by status">
          {FILTER_OPTIONS.map((option) => {
            const active = statusFilter === option.value;
            return (
              <button
                key={option.value}
                type="button"
                className={`${styles.filterBtn} ${active ? styles.filterBtnActive : ''}`}
                aria-pressed={active}
                onClick={() => setStatusFilter(option.value)}
              >
                {option.label}
              </button>
            );
          })}
        </div>
      </header>

      {conflictNotice && (
        <div className={styles.conflictBanner} role="alert" data-testid="alert-conflict-banner">
          <div className={styles.conflictContent}>
            <AlertTriangle size={16} aria-hidden="true" className={styles.conflictIcon} />
            <span className={styles.conflictText}>{conflictNotice.message}</span>
          </div>
          <button
            type="button"
            className={styles.dismissBtn}
            aria-label="Dismiss conflict notice"
            onClick={() => setConflictNotice(null)}
          >
            <X size={14} aria-hidden="true" />
          </button>
        </div>
      )}

      <div className={styles.listArea}>
        {alertsQuery.isLoading && (
          <p className={styles.stateMessage} role="status">
            Loading alerts…
          </p>
        )}

        {alertsQuery.isError && (
          <div className={styles.errorState} role="alert">
            Unable to load alerts. Retry or wait for live stream recovery.
          </div>
        )}

        {!alertsQuery.isLoading && !alertsQuery.isError && alerts.length === 0 && (
          <p className={styles.stateMessage}>No alerts match the selected filter.</p>
        )}

        <div className={styles.list}>
          {alerts.map((alert) => (
            <AlertCard
              key={alert.alertId}
              alert={alert}
              zoneName={zoneNamesById.get(alert.zoneId)}
              user={user}
              isSelectedAsset={selectedAssetId === alert.assetId}
              isBusy={isMutating}
              onFocusAsset={onFocusAsset}
              onClaim={(id) => claimMutation.mutate(id)}
              onRelease={(id) => releaseMutation.mutate(id)}
              onResolve={async (id, note) => {
                await resolveMutation.mutateAsync({ alertId: id, note });
              }}
            />
          ))}
        </div>

        {alertsQuery.hasNextPage && (
          <div className={styles.pagination}>
            <button
              type="button"
              className={styles.loadMoreBtn}
              disabled={alertsQuery.isFetchingNextPage}
              onClick={() => void alertsQuery.fetchNextPage()}
            >
              {alertsQuery.isFetchingNextPage ? 'Loading more…' : 'Load more'}
            </button>
          </div>
        )}
      </div>
    </section>
  );
}
