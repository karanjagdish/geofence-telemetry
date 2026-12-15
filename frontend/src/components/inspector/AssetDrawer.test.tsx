import { useRef } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { AssetPosition, ZoneDefinition } from '../../types/api';
import { AssetDrawer } from './AssetDrawer';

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
];

describe('AssetDrawer', () => {
  it('renders normalized heading, telemetry fields, active zones, and toggles track history', () => {
    const onToggleTrack = vi.fn();
    const onFocusPoint = vi.fn();
    const onClose = vi.fn();

    function Harness() {
      const assetsRef = useRef(
        new Map<string, AssetPosition>([
          [
            'AST-00001',
            {
              assetId: 'AST-00001',
              kind: 'SURFACE',
              reportId: 'r-1',
              observedAt: '2026-11-02T06:00:00.000Z',
              lat: 38.25,
              lon: 168.4,
              speedKn: 14.2,
              headingDeg: 405.5,
              source: 'SAT-1',
              sourceType: 'SATELLITE',
              zoneIds: ['Z-01'],
            },
          ],
        ]),
      );

      const queryClient = new QueryClient({
        defaultOptions: { queries: { retry: false } },
      });

      return (
        <QueryClientProvider client={queryClient}>
          <AssetDrawer
            assetId="AST-00001"
            assetsRef={assetsRef}
            subscribeFeed={() => () => {}}
            zones={ZONES}
            showTrack={false}
            onToggleTrack={onToggleTrack}
            trackLoading={false}
            trackError={false}
            onFocusPoint={onFocusPoint}
            onClose={onClose}
          />
        </QueryClientProvider>
      );
    }

    render(<Harness />);

    expect(screen.getByTestId('asset-drawer')).toHaveTextContent('AST-00001');
    expect(screen.getByTestId('asset-drawer')).toHaveTextContent('45.5°');
    expect(screen.getByTestId('asset-drawer')).toHaveTextContent('Z-01 · Alpha Range');
    expect(screen.getByTestId('asset-drawer')).toHaveTextContent('SAT-1');
    expect(screen.getByTestId('asset-source-type-badge')).toHaveTextContent('SATELLITE');

    fireEvent.click(screen.getByRole('button', { name: 'Show Track History' }));
    expect(onToggleTrack).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('button', { name: 'Center Map' }));
    expect(onFocusPoint).toHaveBeenCalledWith(168.4, 38.25);

    fireEvent.click(screen.getByRole('button', { name: 'Close asset inspector' }));
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('derives fallback sourceType badge and updates track sourceType filter', () => {
    const onChangeTrackSourceType = vi.fn();

    function Harness() {
      const assetsRef = useRef(
        new Map<string, AssetPosition>([
          [
            'AST-00002',
            {
              assetId: 'AST-00002',
              kind: 'AIR',
              reportId: 'r-2',
              observedAt: '2026-11-02T06:00:00.000Z',
              lat: 35.1,
              lon: 170.2,
              source: 'MOB-1',
              zoneIds: [],
            },
          ],
        ]),
      );

      const queryClient = new QueryClient({
        defaultOptions: { queries: { retry: false } },
      });

      return (
        <QueryClientProvider client={queryClient}>
          <AssetDrawer
            assetId="AST-00002"
            assetsRef={assetsRef}
            subscribeFeed={() => () => {}}
            zones={ZONES}
            showTrack
            onToggleTrack={vi.fn()}
            trackSourceType={null}
            onChangeTrackSourceType={onChangeTrackSourceType}
            trackData={{ items: [], truncated: false }}
            trackLoading={false}
            trackError={false}
            onFocusPoint={vi.fn()}
            onClose={vi.fn()}
          />
        </QueryClientProvider>
      );
    }

    render(<Harness />);

    expect(screen.getByTestId('asset-source-type-badge')).toHaveTextContent('MOBILE');
    const select = screen.getByLabelText('Track Source Type');
    fireEvent.change(select, { target: { value: 'GROUND' } });
    expect(onChangeTrackSourceType).toHaveBeenCalledWith('GROUND');

    fireEvent.change(select, { target: { value: 'ALL' } });
    expect(onChangeTrackSourceType).toHaveBeenCalledWith(null);
  });
});
