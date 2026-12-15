import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { MapFilters } from '../../map/types';
import { MapFilterBar } from './MapFilterBar';

const BASE_FILTERS: MapFilters = {
  showRestricted: true,
  showAdvisory: true,
  statusFilter: 'ALL',
  sourceTypeFilter: 'ALL',
};

describe('MapFilterBar', () => {
  it('renders accessible source type filter buttons and emits updates', () => {
    const onChange = vi.fn();
    render(
      <MapFilterBar filters={BASE_FILTERS} onChange={onChange} zoneCount={12} />,
    );

    const sourceGroup = screen.getByRole('group', { name: 'Source type filter' });
    expect(sourceGroup).toBeInTheDocument();

    const allSourcesBtn = screen.getByRole('button', { name: 'All Sources' });
    const satelliteBtn = screen.getByRole('button', { name: 'Satellite' });
    const groundBtn = screen.getByRole('button', { name: 'Ground' });
    const mobileBtn = screen.getByRole('button', { name: 'Mobile' });
    const unknownBtn = screen.getByRole('button', { name: 'Unknown' });

    expect(allSourcesBtn).toHaveAttribute('aria-pressed', 'true');
    expect(satelliteBtn).toHaveAttribute('aria-pressed', 'false');

    fireEvent.click(satelliteBtn);
    expect(onChange).toHaveBeenCalledWith({
      ...BASE_FILTERS,
      sourceTypeFilter: 'SATELLITE',
    });

    fireEvent.click(groundBtn);
    expect(onChange).toHaveBeenCalledWith({
      ...BASE_FILTERS,
      sourceTypeFilter: 'GROUND',
    });

    fireEvent.click(mobileBtn);
    expect(onChange).toHaveBeenCalledWith({
      ...BASE_FILTERS,
      sourceTypeFilter: 'MOBILE',
    });

    fireEvent.click(unknownBtn);
    expect(onChange).toHaveBeenCalledWith({
      ...BASE_FILTERS,
      sourceTypeFilter: 'UNKNOWN',
    });
  });
});
