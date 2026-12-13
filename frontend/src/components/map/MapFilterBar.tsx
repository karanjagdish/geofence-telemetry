import type { AssetStatusFilter, MapFilters } from '../../map/types';
import styles from './MapFilterBar.module.css';

export interface MapFilterBarProps {
  filters: MapFilters;
  onChange: (next: MapFilters) => void;
  zoneCount: number;
}

const STATUS_OPTIONS: ReadonlyArray<{ value: AssetStatusFilter; label: string }> = [
  { value: 'ALL', label: 'All Assets' },
  { value: 'BREACH', label: 'In Breach' },
  { value: 'NORMAL', label: 'Normal' },
];

export function MapFilterBar({ filters, onChange, zoneCount }: MapFilterBarProps) {
  return (
    <div className={styles.bar} role="region" aria-label="Map layer and status filters">
      <div className={styles.group}>
        <span className={styles.groupLabel}>Zones ({zoneCount})</span>
        <label className={styles.toggle}>
          <input
            type="checkbox"
            checked={filters.showRestricted}
            onChange={(e) =>
              onChange({ ...filters, showRestricted: e.target.checked })
            }
          />
          <span>Restricted</span>
        </label>
        <label className={styles.toggle}>
          <input
            type="checkbox"
            checked={filters.showAdvisory}
            onChange={(e) =>
              onChange({ ...filters, showAdvisory: e.target.checked })
            }
          />
          <span>Advisory</span>
        </label>
      </div>

      <div className={styles.group} role="group" aria-label="Asset status filter">
        <span className={styles.groupLabel}>Status</span>
        {STATUS_OPTIONS.map((option) => {
          const active = filters.statusFilter === option.value;
          return (
            <button
              key={option.value}
              type="button"
              className={`${styles.filterBtn} ${active ? styles.filterBtnActive : ''}`}
              aria-pressed={active}
              onClick={() => onChange({ ...filters, statusFilter: option.value })}
            >
              {option.label}
            </button>
          );
        })}
      </div>
    </div>
  );
}
