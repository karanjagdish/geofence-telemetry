import { useEffect, useMemo, useRef, useState } from 'react';
import type { MutableRefObject } from 'react';
import type { AssetPosition, ZoneClass, ZoneDefinition } from '../../types/api';
import styles from './ZoneOccupancyTable.module.css';

export interface ZoneOccupancyTableProps {
  zones: readonly ZoneDefinition[];
  assetsRef: MutableRefObject<Map<string, AssetPosition>>;
  subscribeFeed: (listener: () => void) => () => void;
  selectedAssetId: string | null;
  onSelectAsset: (assetId: string) => void;
}

type ZoneTableFilter = 'ALL' | ZoneClass | 'OCCUPIED';

const SNAPSHOT_INTERVAL_MS = 1000;

function collectOccupantsByZone(
  assets: ReadonlyMap<string, AssetPosition>,
): Map<string, AssetPosition[]> {
  const map = new Map<string, AssetPosition[]>();
  for (const asset of assets.values()) {
    const zoneIds = asset.zoneIds ?? [];
    for (const zoneId of zoneIds) {
      const list = map.get(zoneId);
      if (list) {
        list.push(asset);
      } else {
        map.set(zoneId, [asset]);
      }
    }
  }
  for (const list of map.values()) {
    list.sort((a, b) => a.assetId.localeCompare(b.assetId));
  }
  return map;
}

export function ZoneOccupancyTable({
  zones,
  assetsRef,
  subscribeFeed,
  selectedAssetId,
  onSelectAsset,
}: ZoneOccupancyTableProps) {
  const [filter, setFilter] = useState<ZoneTableFilter>('ALL');
  const [occupantsByZone, setOccupantsByZone] = useState<Map<string, AssetPosition[]>>(() =>
    collectOccupantsByZone(assetsRef.current),
  );
  const lastSyncRef = useRef<number>(Date.now());

  useEffect(() => {
    setOccupantsByZone(collectOccupantsByZone(assetsRef.current));
    lastSyncRef.current = Date.now();

    return subscribeFeed(() => {
      const now = Date.now();
      if (now - lastSyncRef.current < SNAPSHOT_INTERVAL_MS) {
        return;
      }
      lastSyncRef.current = now;
      setOccupantsByZone(collectOccupantsByZone(assetsRef.current));
    });
  }, [assetsRef, subscribeFeed]);

  const rows = useMemo(() => {
    const sorted = [...zones].sort((a, b) => a.zoneId.localeCompare(b.zoneId));
    return sorted
      .map((zone) => ({
        zone,
        occupants: occupantsByZone.get(zone.zoneId) ?? [],
      }))
      .filter(({ zone, occupants }) => {
        if (filter === 'RESTRICTED') return zone.zoneClass === 'RESTRICTED';
        if (filter === 'ADVISORY') return zone.zoneClass === 'ADVISORY';
        if (filter === 'OCCUPIED') return occupants.length > 0;
        return true;
      });
  }, [zones, occupantsByZone, filter]);

  return (
    <section
      className={styles.container}
      aria-labelledby="zone-occupancy-heading"
      data-testid="zone-occupancy-view"
    >
      <div className={styles.toolbar}>
        <h2 id="zone-occupancy-heading" className={styles.heading}>
          Zone Occupancy Directory
        </h2>

        <div className={styles.filters} role="group" aria-label="Filter zone occupancy table">
          {(
            [
              { value: 'ALL', label: 'All Zones' },
              { value: 'RESTRICTED', label: 'Restricted' },
              { value: 'ADVISORY', label: 'Advisory' },
              { value: 'OCCUPIED', label: 'Occupied Only' },
            ] as const
          ).map((option) => {
            const active = filter === option.value;
            return (
              <button
                key={option.value}
                type="button"
                className={`${styles.filterBtn} ${active ? styles.filterBtnActive : ''}`}
                aria-pressed={active}
                onClick={() => setFilter(option.value)}
              >
                {option.label}
              </button>
            );
          })}
        </div>
      </div>

      <div className={styles.tableWrap}>
        <table className={styles.table}>
          <caption className="sr-only">
            Monitored restricted and advisory zones and tracked assets currently inside each zone
          </caption>
          <thead>
            <tr>
              <th scope="col">Zone</th>
              <th scope="col">Class</th>
              <th scope="col">Occupants</th>
              <th scope="col">Tracked Assets Inside</th>
            </tr>
          </thead>
          <tbody>
            {rows.length === 0 ? (
              <tr>
                <td colSpan={4} className={styles.emptyCell}>
                  No zones match the selected filter.
                </td>
              </tr>
            ) : (
              rows.map(({ zone, occupants }) => {
                const isRestricted = zone.zoneClass === 'RESTRICTED';
                return (
                  <tr key={zone.zoneId}>
                    <th scope="row" className={styles.zoneCell}>
                      <span className={styles.zoneId}>{zone.zoneId}</span>
                      <span className={styles.zoneName}>{zone.name}</span>
                    </th>
                    <td>
                      <span
                        className={`${styles.classBadge} ${isRestricted ? styles.classRestricted : styles.classAdvisory}`}
                      >
                        {zone.zoneClass}
                      </span>
                    </td>
                    <td className={styles.countCell}>{occupants.length}</td>
                    <td>
                      {occupants.length === 0 ? (
                        <span className={styles.noneText}>No tracked assets inside</span>
                      ) : (
                        <ul className={styles.assetList}>
                          {occupants.map((asset) => {
                            const selected = asset.assetId === selectedAssetId;
                            return (
                              <li key={asset.assetId}>
                                <button
                                  type="button"
                                  className={`${styles.assetBtn} ${selected ? styles.assetBtnSelected : ''}`}
                                  onClick={() => onSelectAsset(asset.assetId)}
                                  aria-label={`Inspect ${asset.assetId} at ${asset.lat.toFixed(3)}, ${asset.lon.toFixed(3)}`}
                                >
                                  <span className={styles.assetId}>{asset.assetId}</span>
                                  <span className={styles.assetCoords}>
                                    ({asset.lat.toFixed(2)}°, {asset.lon.toFixed(2)}°)
                                  </span>
                                </button>
                              </li>
                            );
                          })}
                        </ul>
                      )}
                    </td>
                  </tr>
                );
              })
            )}
          </tbody>
        </table>
      </div>
    </section>
  );
}
