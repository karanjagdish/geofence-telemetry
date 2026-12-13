import { useCallback, useEffect, useRef, useState } from 'react';
import { getLiveAssets } from '../services/assetService';
import type { AssetPosition } from '../types/api';
import { logger } from '../utils/logger';

export type FeedConnectionStatus = 'LIVE' | 'RECONNECTING';

export const ASSET_POLL_INTERVAL_MS = 500;
const DEFAULT_ASSET_LIMIT = 3000;

export interface UseAssetFeedOptions {
  enabled: boolean;
  bboxRef: React.MutableRefObject<string>;
}

export interface UseAssetFeedResult {
  assetsRef: React.MutableRefObject<Map<string, AssetPosition>>;
  connectionStatus: FeedConnectionStatus;
  subscribe: (listener: () => void) => () => void;
  resetSnapshot: () => void;
}

/**
 * Polls /api/v1/live/assets every 500 ms into a mutable Map inside a useRef
 * so coordinate ticks trigger zero React state re-renders.
 */
export function useAssetFeed({
  enabled,
  bboxRef,
}: UseAssetFeedOptions): UseAssetFeedResult {
  const assetsRef = useRef<Map<string, AssetPosition>>(new Map());
  const cursorRef = useRef<string | null>(null);
  const lastBboxRef = useRef<string>(bboxRef.current);
  const listenersRef = useRef<Set<() => void>>(new Set());
  const [connectionStatus, setConnectionStatus] =
    useState<FeedConnectionStatus>('LIVE');

  const notifyListeners = useCallback(() => {
    for (const listener of listenersRef.current) {
      listener();
    }
  }, []);

  const subscribe = useCallback((listener: () => void) => {
    listenersRef.current.add(listener);
    return () => {
      listenersRef.current.delete(listener);
    };
  }, []);

  const resetSnapshot = useCallback(() => {
    cursorRef.current = null;
  }, []);

  useEffect(() => {
    if (!enabled) {
      assetsRef.current.clear();
      cursorRef.current = null;
      notifyListeners();
      return;
    }

    let cancelled = false;
    let timerId: number | null = null;
    let activeController: AbortController | null = null;

    const scheduleNext = (delayMs: number) => {
      if (cancelled) return;
      timerId = window.setTimeout(() => {
        void pollOnce();
      }, delayMs);
    };

    const pollOnce = async () => {
      if (cancelled) return;

      const currentBbox = bboxRef.current;
      if (currentBbox !== lastBboxRef.current) {
        lastBboxRef.current = currentBbox;
        cursorRef.current = null;
      }

      activeController = new AbortController();
      try {
        const response = await getLiveAssets(
          {
            bbox: currentBbox,
            since: cursorRef.current,
            limit: DEFAULT_ASSET_LIMIT,
          },
          activeController.signal,
        );

        if (cancelled) return;

        if (response.snapshot || cursorRef.current === null) {
          assetsRef.current.clear();
        }
        for (const item of response.items) {
          assetsRef.current.set(item.assetId, item);
        }
        cursorRef.current = response.cursor;

        setConnectionStatus((prev) => (prev === 'LIVE' ? prev : 'LIVE'));
        notifyListeners();
        scheduleNext(ASSET_POLL_INTERVAL_MS);
      } catch (err: unknown) {
        if (cancelled) return;
        if (err instanceof DOMException && err.name === 'AbortError') {
          return;
        }
        // Force a clean snapshot on the next successful poll after outage/cursor miss.
        cursorRef.current = null;
        setConnectionStatus((prev) =>
          prev === 'RECONNECTING' ? prev : 'RECONNECTING',
        );
        logger.warn('Live asset poll failed; retrying snapshot');
        scheduleNext(ASSET_POLL_INTERVAL_MS * 2);
      }
    };

    void pollOnce();

    return () => {
      cancelled = true;
      if (timerId !== null) {
        window.clearTimeout(timerId);
      }
      activeController?.abort();
    };
  }, [enabled, bboxRef, notifyListeners]);

  return {
    assetsRef,
    connectionStatus,
    subscribe,
    resetSnapshot,
  };
}
