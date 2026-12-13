import { useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { useAuth } from '../context/useAuth';
import { ApiError } from '../services/apiClient';
import { isMockModeEnabled } from '../services/mockAdapter';
import { streamSseEvents } from '../services/sseClient';
import type { SseEventFrame } from '../services/sseClient';
import { logger } from '../utils/logger';
import type { FeedConnectionStatus } from './useAssetFeed';

export const SSE_INITIAL_BACKOFF_MS = 1000;
export const SSE_MAX_BACKOFF_MS = 5000;
export const LIVE_EVENTS_URL = '/api/v1/live/events';

export interface UseAlertStreamOptions {
  enabled: boolean;
  onReconnectResetSnapshot?: () => void;
  onAlertEvent?: (frame: SseEventFrame) => void;
}

export function computeBackoffDelay(attempt: number): number {
  const delay = SSE_INITIAL_BACKOFF_MS * Math.pow(2, attempt);
  return Math.min(SSE_MAX_BACKOFF_MS, delay);
}

export function useAlertStream({
  enabled,
  onReconnectResetSnapshot,
  onAlertEvent,
}: UseAlertStreamOptions): { connectionStatus: FeedConnectionStatus } {
  const { token } = useAuth();
  const queryClient = useQueryClient();
  const [connectionStatus, setConnectionStatus] =
    useState<FeedConnectionStatus>('LIVE');

  const lastEventIdRef = useRef<string | null>(null);
  const hadDisconnectRef = useRef<boolean>(false);
  const attemptRef = useRef<number>(0);

  const resetSnapshotRef = useRef(onReconnectResetSnapshot);
  resetSnapshotRef.current = onReconnectResetSnapshot;

  const alertEventRef = useRef(onAlertEvent);
  alertEventRef.current = onAlertEvent;

  useEffect(() => {
    if (!enabled || !token) {
      return;
    }

    if (isMockModeEnabled()) {
      setConnectionStatus('LIVE');
      return;
    }

    let cancelled = false;
    let timerId: number | null = null;
    let activeController: AbortController | null = null;

    const scheduleReconnect = () => {
      if (cancelled) return;
      hadDisconnectRef.current = true;
      setConnectionStatus((prev) =>
        prev === 'RECONNECTING' ? prev : 'RECONNECTING',
      );
      const delayMs = computeBackoffDelay(attemptRef.current);
      attemptRef.current += 1;
      logger.warn('SSE stream disconnected; scheduling reconnect', {
        delayMs,
        attempt: attemptRef.current,
      });
      timerId = window.setTimeout(() => {
        void connect();
      }, delayMs);
    };

    const connect = async () => {
      if (cancelled) return;
      activeController = new AbortController();

      try {
        await streamSseEvents({
          url: LIVE_EVENTS_URL,
          token,
          lastEventId: lastEventIdRef.current,
          signal: activeController.signal,
          onOpen: () => {
            if (cancelled) return;
            attemptRef.current = 0;
            setConnectionStatus((prev) => (prev === 'LIVE' ? prev : 'LIVE'));
            if (hadDisconnectRef.current) {
              hadDisconnectRef.current = false;
              void queryClient.invalidateQueries({ queryKey: ['alerts'] });
              resetSnapshotRef.current?.();
              logger.info('SSE stream reconnected; resynchronized alerts and asset snapshot');
            }
          },
          onEvent: (frame) => {
            if (cancelled) return;
            if (frame.id !== undefined) {
              lastEventIdRef.current = frame.id;
            }
            void queryClient.invalidateQueries({ queryKey: ['alerts'] });
            alertEventRef.current?.(frame);
          },
        });

        if (!cancelled) {
          scheduleReconnect();
        }
      } catch (err: unknown) {
        if (cancelled) return;
        if (err instanceof DOMException && err.name === 'AbortError') {
          return;
        }
        if (err instanceof ApiError && err.status === 401) {
          return;
        }
        scheduleReconnect();
      }
    };

    void connect();

    return () => {
      cancelled = true;
      if (timerId !== null) {
        window.clearTimeout(timerId);
      }
      activeController?.abort();
    };
  }, [enabled, token, queryClient]);

  return { connectionStatus };
}
