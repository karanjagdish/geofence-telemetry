import { useRef, useState } from 'react';
import { LogOut, Radio } from 'lucide-react';
import { LoginPage } from './components/auth/LoginPage';
import { MapCanvas } from './components/map/MapCanvas';
import type { MapCanvasHandle } from './components/map/MapCanvas';
import { MapFilterBar } from './components/map/MapFilterBar';
import { AuthProvider } from './context/AuthContext';
import { useAuth } from './context/useAuth';
import { useAssetFeed } from './hooks/useAssetFeed';
import { useZones } from './hooks/useZones';
import { DEFAULT_CAMERA, formatBbox, viewportToBbox } from './map/projection';
import type { MapFilters } from './map/types';
import styles from './App.module.css';

function TacticalMapShell() {
  const { user, logout } = useAuth();
  const mapRef = useRef<MapCanvasHandle | null>(null);
  const bboxRef = useRef<string>(
    formatBbox(viewportToBbox(DEFAULT_CAMERA, { width: 1000, height: 600 })),
  );
  const [selectedAssetId, setSelectedAssetId] = useState<string | null>(null);
  const [filters, setFilters] = useState<MapFilters>({
    showRestricted: true,
    showAdvisory: true,
    statusFilter: 'ALL',
  });

  const zonesQuery = useZones(true);
  const { assetsRef, connectionStatus, subscribe } = useAssetFeed({
    enabled: true,
    bboxRef,
  });

  const isLive = connectionStatus === 'LIVE';

  return (
    <div className={styles.shell}>
      <header className={styles.topBar}>
        <div className={styles.brand}>
          <h1 className={styles.title}>Geofence Telemetry Console</h1>
          <span
            className={`${styles.statusPill} ${isLive ? styles.statusLive : styles.statusReconnecting}`}
            role="status"
          >
            <Radio size={14} aria-hidden="true" />
            {isLive ? 'Live' : 'Reconnecting…'}
          </span>
          {selectedAssetId && (
            <span className={styles.selectedChip}>
              Selected: <strong>{selectedAssetId}</strong>
            </span>
          )}
        </div>

        <div className={styles.userArea}>
          {user && (
            <span className={styles.userBadge}>
              <span>{user.username}</span>
              <span className={styles.roleTag}>{user.role}</span>
            </span>
          )}
          <button type="button" className={styles.logoutBtn} onClick={logout}>
            <LogOut size={15} aria-hidden="true" />
            <span>Sign Out</span>
          </button>
        </div>
      </header>

      <MapFilterBar
        filters={filters}
        onChange={setFilters}
        zoneCount={zonesQuery.data?.length ?? 0}
      />

      <main className={styles.main}>
        <MapCanvas
          ref={mapRef}
          zones={zonesQuery.data ?? []}
          assetsRef={assetsRef}
          subscribeFeed={subscribe}
          bboxRef={bboxRef}
          selectedAssetId={selectedAssetId}
          filters={filters}
          onSelectAsset={setSelectedAssetId}
        />
      </main>
    </div>
  );
}

function AuthenticatedGate() {
  const { isAuthenticated } = useAuth();
  return isAuthenticated ? <TacticalMapShell /> : <LoginPage />;
}

export function App() {
  return (
    <AuthProvider>
      <AuthenticatedGate />
    </AuthProvider>
  );
}
