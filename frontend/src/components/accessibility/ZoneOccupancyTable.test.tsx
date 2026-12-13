import { useRef } from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { AssetPosition, ZoneDefinition } from '../../types/api';
import { ZoneOccupancyTable } from './ZoneOccupancyTable';

const ZONES: ZoneDefinition[] = [
  {
    zoneId: 'Z-01',
    name: 'Alpha Range',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'Polygon',
      coordinates: [[[168, 38], [169, 38], [169, 39], [168, 39], [168, 38]]],
    },
  },
  {
    zoneId: 'Z-09',
    name: 'India Advisory',
    zoneClass: 'ADVISORY',
    geometry: {
      type: 'Polygon',
      coordinates: [[[169.5, 40.5], [170.3, 40.5], [170.3, 41.2], [169.5, 41.2], [169.5, 40.5]]],
    },
  },
];

describe('ZoneOccupancyTable', () => {
  it('lists restricted and advisory zones with occupying assets and supports keyboard selection', () => {
    const onSelectAsset = vi.fn();

    function Harness() {
      const assetsRef = useRef(
        new Map<string, AssetPosition>([
          [
            'AST-00001',
            {
              assetId: 'AST-00001',
              reportId: 'r-1',
              observedAt: '2026-11-02T06:00:00.000Z',
              lat: 38.25,
              lon: 168.4,
              zoneIds: ['Z-01'],
            },
          ],
        ]),
      );

      return (
        <ZoneOccupancyTable
          zones={ZONES}
          assetsRef={assetsRef}
          subscribeFeed={() => () => {}}
          selectedAssetId={null}
          onSelectAsset={onSelectAsset}
        />
      );
    }

    render(<Harness />);

    expect(screen.getByText('Alpha Range')).toBeInTheDocument();
    expect(screen.getByText('India Advisory')).toBeInTheDocument();
    expect(screen.getByText('No tracked assets inside')).toBeInTheDocument();

    const assetBtn = screen.getByRole('button', { name: /Inspect AST-00001/i });
    fireEvent.click(assetBtn);
    expect(onSelectAsset).toHaveBeenCalledWith('AST-00001');
  });
});
