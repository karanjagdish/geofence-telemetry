import { useRef } from 'react';
import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as assetService from '../services/assetService';
import { ASSET_POLL_INTERVAL_MS, useAssetFeed } from './useAssetFeed';

describe('useAssetFeed', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('applies initial snapshot and 500ms deltas into assetsRef without re-rendering React on ticks', async () => {
    let renderCount = 0;
    const listener = vi.fn();

    const getLiveSpy = vi
      .spyOn(assetService, 'getLiveAssets')
      .mockResolvedValueOnce({
        serverTime: '2026-11-02T06:00:00.000Z',
        cursor: 'c-1',
        snapshot: true,
        items: [
          {
            assetId: 'AST-00001',
            reportId: 'r-1',
            observedAt: '2026-11-02T06:00:00.000Z',
            lat: 35.1,
            lon: 170.5,
          },
        ],
        truncated: false,
      })
      .mockResolvedValueOnce({
        serverTime: '2026-11-02T06:00:00.500Z',
        cursor: 'c-2',
        snapshot: false,
        items: [
          {
            assetId: 'AST-00001',
            reportId: 'r-2',
            observedAt: '2026-11-02T06:00:00.500Z',
            lat: 35.2,
            lon: 170.6,
          },
        ],
        truncated: false,
      });

    const { result } = renderHook(() => {
      renderCount += 1;
      const bboxRef = useRef('168.00000,32.00000,178.00000,40.00000');
      return useAssetFeed({ enabled: true, bboxRef });
    });

    result.current.subscribe(listener);

    await act(async () => {
      await Promise.resolve();
    });

    expect(result.current.assetsRef.current.get('AST-00001')?.lat).toBe(35.1);
    expect(listener).toHaveBeenCalledTimes(1);
    const rendersAfterInit = renderCount;

    await act(async () => {
      await vi.advanceTimersByTimeAsync(ASSET_POLL_INTERVAL_MS);
    });

    expect(getLiveSpy).toHaveBeenCalledTimes(2);
    expect(getLiveSpy.mock.calls[1]?.[0].since).toBe('c-1');
    expect(result.current.assetsRef.current.get('AST-00001')?.lat).toBe(35.2);
    expect(listener).toHaveBeenCalledTimes(2);
    // Steady-state delta tick must not trigger any React re-render
    expect(renderCount).toBe(rendersAfterInit);
  });

  it('transitions to RECONNECTING on failure and resets cursor to request fresh snapshot on recovery', async () => {
    const getLiveSpy = vi
      .spyOn(assetService, 'getLiveAssets')
      .mockResolvedValueOnce({
        serverTime: '2026-11-02T06:00:00.000Z',
        cursor: 'c-1',
        snapshot: true,
        items: [
          {
            assetId: 'AST-00001',
            reportId: 'r-1',
            observedAt: '2026-11-02T06:00:00.000Z',
            lat: 35.1,
            lon: 170.5,
          },
        ],
        truncated: false,
      })
      .mockRejectedValueOnce(new Error('Network down'))
      .mockResolvedValueOnce({
        serverTime: '2026-11-02T06:00:02.000Z',
        cursor: 'c-3',
        snapshot: true,
        items: [
          {
            assetId: 'AST-00002',
            reportId: 'r-3',
            observedAt: '2026-11-02T06:00:02.000Z',
            lat: 36.0,
            lon: 171.0,
          },
        ],
        truncated: false,
      });

    const { result } = renderHook(() => {
      const bboxRef = useRef('168.00000,32.00000,178.00000,40.00000');
      return useAssetFeed({ enabled: true, bboxRef });
    });

    await act(async () => {
      await Promise.resolve();
    });
    expect(result.current.connectionStatus).toBe('LIVE');

    await act(async () => {
      await vi.advanceTimersByTimeAsync(ASSET_POLL_INTERVAL_MS);
    });
    expect(result.current.connectionStatus).toBe('RECONNECTING');

    await act(async () => {
      await vi.advanceTimersByTimeAsync(ASSET_POLL_INTERVAL_MS * 2);
    });
    expect(result.current.connectionStatus).toBe('LIVE');
    // Cursor was cleared after failure so recovery requested since: null
    expect(getLiveSpy.mock.calls[2]?.[0].since).toBeNull();
    // Stale AST-00001 replaced by snapshot AST-00002
    expect(result.current.assetsRef.current.has('AST-00001')).toBe(false);
    expect(result.current.assetsRef.current.has('AST-00002')).toBe(true);
  });
});
