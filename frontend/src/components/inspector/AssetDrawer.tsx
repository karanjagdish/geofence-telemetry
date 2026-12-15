import { useEffect, useMemo, useState } from 'react';
import type { MutableRefObject } from 'react';
import { Crosshair, Route, X } from 'lucide-react';
import { useAssetDetail } from '../../hooks/useAssetTrack';
import { normalizeHeadingDeg } from '../../map/projection';
import type {
  AssetPosition,
  SourceType,
  TrackResponse,
  ZoneDefinition,
} from '../../types/api';
import {
  SOURCE_TYPE_LABELS,
  SOURCE_TYPE_VALUES,
  resolveSourceType,
} from '../../utils/sourceType';
import styles from './AssetDrawer.module.css';

export interface AssetDrawerProps {
  assetId: string | null;
  assetsRef: MutableRefObject<Map<string, AssetPosition>>;
  subscribeFeed: (listener: () => void) => () => void;
  zones: readonly ZoneDefinition[];
  showTrack: boolean;
  onToggleTrack: () => void;
  trackSourceType?: SourceType | null;
  onChangeTrackSourceType?: (next: SourceType | null) => void;
  trackData?: TrackResponse;
  trackLoading: boolean;
  trackError: boolean;
  onFocusPoint: (lon: number, lat: number) => void;
  onClose: () => void;
}

function formatCoord(value: number): string {
  return value.toFixed(5);
}

function formatTimestamp(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toISOString().replace('T', ' ').slice(0, 19) + 'Z';
}

export function AssetDrawer({
  assetId,
  assetsRef,
  subscribeFeed,
  zones,
  showTrack,
  onToggleTrack,
  trackSourceType = null,
  onChangeTrackSourceType,
  trackData,
  trackLoading,
  trackError,
  onFocusPoint,
  onClose,
}: AssetDrawerProps) {
  const [feedAsset, setFeedAsset] = useState<AssetPosition | null>(() =>
    assetId ? (assetsRef.current.get(assetId) ?? null) : null,
  );

  useEffect(() => {
    if (!assetId) {
      setFeedAsset(null);
      return;
    }

    const syncFromRef = () => {
      const latest = assetsRef.current.get(assetId) ?? null;
      setFeedAsset((prev) => {
        if (prev === latest) return prev;
        if (
          prev &&
          latest &&
          prev.reportId === latest.reportId &&
          prev.observedAt === latest.observedAt
        ) {
          return prev;
        }
        return latest;
      });
    };

    syncFromRef();
    return subscribeFeed(syncFromRef);
  }, [assetId, assetsRef, subscribeFeed]);

  const detailQuery = useAssetDetail(assetId, assetId !== null && feedAsset === null);
  const asset = feedAsset ?? detailQuery.data ?? null;

  const zoneMap = useMemo(() => {
    const map = new Map<string, ZoneDefinition>();
    for (const z of zones) {
      map.set(z.zoneId, z);
    }
    return map;
  }, [zones]);

  if (!assetId) {
    return null;
  }

  const normalizedHeading = asset ? normalizeHeadingDeg(asset.headingDeg) : null;
  const activeZoneIds = asset?.zoneIds ?? [];
  const resolvedSourceType = asset
    ? resolveSourceType(asset.sourceType, asset.source)
    : null;

  return (
    <aside
      className={styles.drawer}
      aria-label={`Asset inspector for ${assetId}`}
      data-testid="asset-drawer"
    >
      <header className={styles.header}>
        <div className={styles.titleGroup}>
          <h2 className={styles.title}>{assetId}</h2>
          {asset?.kind && <span className={styles.kindTag}>{asset.kind}</span>}
          {resolvedSourceType && (
            <span
              className={styles.sourceTypeBadge}
              data-testid="asset-source-type-badge"
            >
              {resolvedSourceType}
            </span>
          )}
        </div>
        <button
          type="button"
          className={styles.closeBtn}
          onClick={onClose}
          aria-label="Close asset inspector"
        >
          <X size={16} aria-hidden="true" />
        </button>
      </header>

      {!asset && detailQuery.isLoading && (
        <p className={styles.statusText} role="status">
          Loading asset telemetry…
        </p>
      )}

      {!asset && detailQuery.isError && (
        <p className={styles.errorText} role="alert">
          Unable to load current position for {assetId}.
        </p>
      )}

      {asset && (
        <div className={styles.body}>
          <dl className={styles.grid}>
            <div className={styles.field}>
              <dt>Latitude</dt>
              <dd className={styles.mono}>{formatCoord(asset.lat)}°</dd>
            </div>
            <div className={styles.field}>
              <dt>Longitude</dt>
              <dd className={styles.mono}>{formatCoord(asset.lon)}°</dd>
            </div>
            <div className={styles.field}>
              <dt>Observed At</dt>
              <dd className={styles.mono}>{formatTimestamp(asset.observedAt)}</dd>
            </div>
            <div className={styles.field}>
              <dt>Speed</dt>
              <dd className={styles.mono}>
                {asset.speedKn !== null && asset.speedKn !== undefined
                  ? `${asset.speedKn.toFixed(1)} kn`
                  : '—'}
              </dd>
            </div>
            <div className={styles.field}>
              <dt>Heading</dt>
              <dd className={styles.mono}>
                {normalizedHeading !== null ? `${normalizedHeading.toFixed(1)}°` : '—'}
              </dd>
            </div>
            <div className={styles.field}>
              <dt>Source</dt>
              <dd className={styles.mono}>{asset.source ?? '—'}</dd>
            </div>
          </dl>

          <div className={styles.zonesSection}>
            <span className={styles.sectionLabel}>Active Zones</span>
            {activeZoneIds.length === 0 ? (
              <p className={styles.noneText}>Outside all monitored zones</p>
            ) : (
              <ul className={styles.zoneList}>
                {activeZoneIds.map((zoneId) => {
                  const zone = zoneMap.get(zoneId);
                  const isRestricted = zone?.zoneClass === 'RESTRICTED';
                  return (
                    <li
                      key={zoneId}
                      className={`${styles.zoneChip} ${isRestricted ? styles.zoneRestricted : styles.zoneAdvisory}`}
                    >
                      {zoneId}
                      {zone ? ` · ${zone.name}` : ''}
                    </li>
                  );
                })}
              </ul>
            )}
          </div>

          <div className={styles.actions}>
            <button
              type="button"
              className={styles.actionBtn}
              onClick={() => onFocusPoint(asset.lon, asset.lat)}
            >
              <Crosshair size={14} aria-hidden="true" />
              <span>Center Map</span>
            </button>

            <button
              type="button"
              className={`${styles.actionBtn} ${showTrack ? styles.actionBtnActive : ''}`}
              aria-pressed={showTrack}
              onClick={onToggleTrack}
            >
              <Route size={14} aria-hidden="true" />
              <span>{showTrack ? 'Hide Track History' : 'Show Track History'}</span>
            </button>
          </div>

          {showTrack && (
            <div className={styles.trackPanel}>
              <div className={styles.trackFilterRow}>
                <label
                  htmlFor="track-source-type-filter"
                  className={styles.sectionLabel}
                >
                  Track Source Type
                </label>
                <select
                  id="track-source-type-filter"
                  className={styles.trackFilterSelect}
                  value={trackSourceType ?? 'ALL'}
                  onChange={(e) => {
                    const value = e.target.value;
                    onChangeTrackSourceType?.(
                      value === 'ALL' ? null : (value as SourceType),
                    );
                  }}
                >
                  <option value="ALL">All source types</option>
                  {SOURCE_TYPE_VALUES.map((st) => (
                    <option key={st} value={st}>
                      {SOURCE_TYPE_LABELS[st]} ({st})
                    </option>
                  ))}
                </select>
              </div>
              <div className={styles.trackStatus} role="status">
                {trackLoading && <span>Fetching track history…</span>}
                {trackError && (
                  <span className={styles.errorText}>Unable to fetch track history.</span>
                )}
                {trackData && !trackLoading && (
                  <span>
                    Track polyline: <strong>{trackData.items.length}</strong> points
                    {trackData.truncated ? ' (truncated to limit)' : ''}
                  </span>
                )}
              </div>
            </div>
          )}
        </div>
      )}
    </aside>
  );
}
