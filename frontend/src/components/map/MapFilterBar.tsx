import type { AssetStatusFilter, MapFilters, SourceTypeFilter } from '../../map/types';
import { SOURCE_TYPE_LABELS, SOURCE_TYPE_VALUES } from '../../utils/sourceType';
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

const SOURCE_TYPE_OPTIONS: ReadonlyArray<{ value: SourceTypeFilter; label: string }> = [
  { value: 'ALL', label: 'All Sources' },
  ...SOURCE_TYPE_VALUES.map((value) => ({
    value,
    label: SOURCE_TYPE_LABELS[value],
  })),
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

      <div className={styles.group} role="group" aria-label="Source type filter">
        <span className={styles.groupLabel}>Source</span>
        {SOURCE_TYPE_OPTIONS.map((option) => {
          const active = filters.sourceTypeFilter === option.value;
          return (
            <button
              key={option.value}
              type="button"
              className={`${styles.filterBtn} ${active ? styles.filterBtnActive : ''}`}
              aria-pressed={active}
              onClick={() =>
                onChange({ ...filters, sourceTypeFilter: option.value })
              }
            >
              {option.label}
            </button>
          );
        })}
      </div>
    </div>
  );
}
