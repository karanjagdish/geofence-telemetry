import { useEffect, useState } from 'react';
import type { MutableRefObject } from 'react';
import { LogOut, Radio } from 'lucide-react';
import type { FeedConnectionStatus } from '../../hooks/useAssetFeed';
import type { AssetPosition, AuthUser } from '../../types/api';
import styles from './TopBar.module.css';

export interface TopBarProps {
  connectionStatus: FeedConnectionStatus;
  assetsRef: MutableRefObject<Map<string, AssetPosition>>;
  subscribeFeed: (listener: () => void) => () => void;
  selectedAssetId: string | null;
  user: AuthUser | null;
  onLogout: () => void;
}

export function TopBar({
  connectionStatus,
  assetsRef,
  subscribeFeed,
  selectedAssetId,
  user,
  onLogout,
}: TopBarProps) {
  const [assetCount, setAssetCount] = useState<number>(() => assetsRef.current.size);

  useEffect(() => {
    const syncCount = () => {
      const nextCount = assetsRef.current.size;
      setAssetCount((prev) => (prev === nextCount ? prev : nextCount));
    };
    syncCount();
    return subscribeFeed(syncCount);
  }, [assetsRef, subscribeFeed]);

  const isLive = connectionStatus === 'LIVE';

  return (
    <header className={styles.topBar}>
      <div className={styles.brand}>
        <h1 className={styles.title}>Geofence Telemetry Console</h1>
        <span
          className={`${styles.statusPill} ${isLive ? styles.statusLive : styles.statusReconnecting}`}
          role="status"
          data-testid="connection-status"
        >
          <Radio size={14} aria-hidden="true" />
          {isLive ? 'Live' : 'Reconnecting…'}
        </span>
        <span className={styles.metricChip} data-testid="visible-asset-count">
          Assets: <strong>{assetCount}</strong>
        </span>
        {selectedAssetId && (
          <span className={styles.selectedChip}>
            Selected: <strong>{selectedAssetId}</strong>
          </span>
        )}
      </div>

      <div className={styles.userArea}>
        {user && (
          <span className={styles.userBadge} data-testid="user-badge">
            <span>{user.username}</span>
            <span className={styles.roleTag}>{user.role}</span>
          </span>
        )}
        <button type="button" className={styles.logoutBtn} onClick={onLogout}>
          <LogOut size={15} aria-hidden="true" />
          <span>Sign Out</span>
        </button>
      </div>
    </header>
  );
}
