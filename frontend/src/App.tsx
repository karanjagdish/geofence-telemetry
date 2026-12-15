import { useCallback, useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { Map as MapIcon, Table } from 'lucide-react';
import { LiveAnnouncer } from './components/accessibility/LiveAnnouncer';
import { ZoneOccupancyTable } from './components/accessibility/ZoneOccupancyTable';
import { AlertPanel } from './components/alerts/AlertPanel';
import { LoginPage } from './components/auth/LoginPage';
import { AssetDrawer } from './components/inspector/AssetDrawer';
import { TopBar } from './components/layout/TopBar';
import { MapCanvas } from './components/map/MapCanvas';
import type { MapCanvasHandle } from './components/map/MapCanvas';
import { MapFilterBar } from './components/map/MapFilterBar';
import { AuthProvider } from './context/AuthContext';
import { useAuth } from './context/useAuth';
import { useAlertStream } from './hooks/useAlertStream';
import { useAssetFeed } from './hooks/useAssetFeed';
import type { FeedConnectionStatus } from './hooks/useAssetFeed';
import { useAssetTrack } from './hooks/useAssetTrack';
import { useLiveAnnouncer } from './hooks/useLiveAnnouncer';
import { useZones } from './hooks/useZones';
import { DEFAULT_CAMERA, formatBbox, viewportToBbox } from './map/projection';
import type { MapFilters } from './map/types';
import { getAsset } from './services/assetService';
import type { Alert, SourceType } from './types/api';
import { logger } from './utils/logger';
import styles from './App.module.css';

type WorkspaceView = 'map' | 'table';

function TacticalMapShell() {
  const { user, logout } = useAuth();
  const queryClient = useQueryClient();
  const mapRef = useRef<MapCanvasHandle | null>(null);
  const bboxRef = useRef<string>(
    formatBbox(viewportToBbox(DEFAULT_CAMERA, { width: 1000, height: 600 })),
  );
  const pendingFocusRef = useRef<{ lon: number; lat: number } | null>(null);

  const [activeView, setActiveView] = useState<WorkspaceView>('map');
  const [selectedAssetId, setSelectedAssetId] = useState<string | null>(null);
  const [showTrack, setShowTrack] = useState(false);
  const [trackSourceType, setTrackSourceType] = useState<SourceType | null>(null);
  const [filters, setFilters] = useState<MapFilters>({
    showRestricted: true,
    showAdvisory: true,
    statusFilter: 'ALL',
    sourceTypeFilter: 'ALL',
  });

  const zonesQuery = useZones(true);
  const {
    assetsRef,
    connectionStatus: assetFeedStatus,
    subscribe,
    resetSnapshot,
  } = useAssetFeed({
    enabled: true,
    bboxRef,
  });

  const {
    announcement,
    announceAlertEvent,
    announceConflict,
    announceConnection,
  } = useLiveAnnouncer();

  const { connectionStatus: sseStatus } = useAlertStream({
    enabled: true,
    onReconnectResetSnapshot: resetSnapshot,
    onAlertEvent: announceAlertEvent,
  });

  const combinedStatus: FeedConnectionStatus =
    assetFeedStatus === 'LIVE' && sseStatus === 'LIVE' ? 'LIVE' : 'RECONNECTING';

  const prevStatusRef = useRef<FeedConnectionStatus>(combinedStatus);
  useEffect(() => {
    if (prevStatusRef.current !== combinedStatus) {
      prevStatusRef.current = combinedStatus;
      announceConnection(combinedStatus);
    }
  }, [combinedStatus, announceConnection]);

  const trackQuery = useAssetTrack(
    selectedAssetId,
    showTrack && selectedAssetId !== null,
    trackSourceType,
  );

  useEffect(() => {
    if (activeView === 'map' && pendingFocusRef.current && mapRef.current) {
      const { lon, lat } = pendingFocusRef.current;
      pendingFocusRef.current = null;
      mapRef.current.focusPoint(lon, lat);
    }
  }, [activeView]);

  const focusMapPoint = useCallback((lon: number, lat: number) => {
    if (mapRef.current) {
      mapRef.current.focusPoint(lon, lat);
      return;
    }
    pendingFocusRef.current = { lon, lat };
  }, []);

  const handleSelectAsset = useCallback((assetId: string | null) => {
    setSelectedAssetId((prev) => {
      if (prev !== assetId) {
        setShowTrack(false);
        setTrackSourceType(null);
      }
      return assetId;
    });
  }, []);

  const handleFocusAlertAsset = useCallback(
    async (alert: Alert) => {
      handleSelectAsset(alert.assetId);
      setActiveView('map');

      const cached = assetsRef.current.get(alert.assetId);
      if (cached) {
        focusMapPoint(cached.lon, cached.lat);
        return;
      }

      try {
        const position = await queryClient.fetchQuery({
          queryKey: ['asset-detail', alert.assetId],
          queryFn: ({ signal }) => getAsset(alert.assetId, signal),
        });
        focusMapPoint(position.lon, position.lat);
      } catch (err: unknown) {
        logger.warn('Unable to resolve position for alert asset focus', {
          assetId: alert.assetId,
          error: err instanceof Error ? err.message : 'unknown',
        });
      }
    },
    [assetsRef, focusMapPoint, handleSelectAsset, queryClient],
  );

  const zones = zonesQuery.data ?? [];

  return (
    <div className={styles.shell}>
      <TopBar
        connectionStatus={combinedStatus}
        assetsRef={assetsRef}
        subscribeFeed={subscribe}
        selectedAssetId={selectedAssetId}
        user={user}
        onLogout={logout}
      />

      <LiveAnnouncer message={announcement} />

      <div className={styles.subBar}>
        <div className={styles.viewTabs} role="tablist" aria-label="Console workspace view">
          <button
            type="button"
            role="tab"
            id="tab-map"
            aria-selected={activeView === 'map'}
            aria-controls="panel-map"
            className={`${styles.tabBtn} ${activeView === 'map' ? styles.tabBtnActive : ''}`}
            onClick={() => setActiveView('map')}
          >
            <MapIcon size={15} aria-hidden="true" />
            <span>Tactical Map</span>
          </button>
          <button
            type="button"
            role="tab"
            id="tab-table"
            aria-selected={activeView === 'table'}
            aria-controls="panel-table"
            className={`${styles.tabBtn} ${activeView === 'table' ? styles.tabBtnActive : ''}`}
            onClick={() => setActiveView('table')}
          >
            <Table size={15} aria-hidden="true" />
            <span>Zone Occupancy</span>
          </button>
        </div>

        {activeView === 'map' && (
          <MapFilterBar
            filters={filters}
            onChange={setFilters}
            zoneCount={zones.length}
          />
        )}
      </div>

      <div className={styles.workspace}>
        <main className={styles.mainColumn}>
          {activeView === 'map' ? (
            <div
              id="panel-map"
              role="tabpanel"
              aria-labelledby="tab-map"
              className={styles.tabPanel}
            >
              <MapCanvas
                ref={mapRef}
                zones={zones}
                assetsRef={assetsRef}
                subscribeFeed={subscribe}
                bboxRef={bboxRef}
                selectedAssetId={selectedAssetId}
                selectedTrack={showTrack ? (trackQuery.data?.items ?? []) : []}
                filters={filters}
                onSelectAsset={handleSelectAsset}
              />
            </div>
          ) : (
            <div
              id="panel-table"
              role="tabpanel"
              aria-labelledby="tab-table"
              className={styles.tabPanel}
            >
              <ZoneOccupancyTable
                zones={zones}
                assetsRef={assetsRef}
                subscribeFeed={subscribe}
                selectedAssetId={selectedAssetId}
                onSelectAsset={(assetId) => handleSelectAsset(assetId)}
              />
            </div>
          )}

          {selectedAssetId && (
            <AssetDrawer
              assetId={selectedAssetId}
              assetsRef={assetsRef}
              subscribeFeed={subscribe}
              zones={zones}
              showTrack={showTrack}
              onToggleTrack={() => setShowTrack((prev) => !prev)}
              trackSourceType={trackSourceType}
              onChangeTrackSourceType={setTrackSourceType}
              trackData={trackQuery.data}
              trackLoading={trackQuery.isFetching}
              trackError={trackQuery.isError}
              onFocusPoint={(lon, lat) => {
                setActiveView('map');
                focusMapPoint(lon, lat);
              }}
              onClose={() => handleSelectAsset(null)}
            />
          )}
        </main>

        <aside className={styles.alertSidebar} aria-label="Alert workflow panel">
          <AlertPanel
            zones={zones}
            user={user}
            selectedAssetId={selectedAssetId}
            onFocusAsset={(alert) => {
              void handleFocusAlertAsset(alert);
            }}
            onConflictNotice={(notice) => announceConflict(notice.message)}
          />
        </aside>
      </div>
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
