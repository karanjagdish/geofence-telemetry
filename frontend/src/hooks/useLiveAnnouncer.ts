import { useCallback, useEffect, useRef, useState } from 'react';
import type { FeedConnectionStatus } from './useAssetFeed';

export const ANNOUNCE_THROTTLE_MS = 3000;

export function useLiveAnnouncer() {
  const [announcement, setAnnouncement] = useState('');
  const lastAnnouncedAtRef = useRef<number>(0);
  const pendingAlertsRef = useRef<number>(0);
  const timerRef = useRef<number | null>(null);

  const flush = useCallback((explicitMessage?: string) => {
    const now = Date.now();
    lastAnnouncedAtRef.current = now;
    if (explicitMessage) {
      pendingAlertsRef.current = 0;
      setAnnouncement(explicitMessage);
      return;
    }
    const count = pendingAlertsRef.current;
    if (count > 0) {
      pendingAlertsRef.current = 0;
      setAnnouncement(
        count === 1
          ? 'New alert update received.'
          : `${count} new alert updates received.`,
      );
    }
  }, []);

  const announceNowOrQueue = useCallback(
    (message?: string) => {
      const now = Date.now();
      const elapsed = now - lastAnnouncedAtRef.current;
      if (elapsed >= ANNOUNCE_THROTTLE_MS) {
        if (timerRef.current !== null) {
          window.clearTimeout(timerRef.current);
          timerRef.current = null;
        }
        flush(message);
        return;
      }

      if (timerRef.current === null) {
        timerRef.current = window.setTimeout(() => {
          timerRef.current = null;
          flush(message);
        }, ANNOUNCE_THROTTLE_MS - elapsed);
      } else if (message) {
        window.clearTimeout(timerRef.current);
        timerRef.current = window.setTimeout(() => {
          timerRef.current = null;
          flush(message);
        }, ANNOUNCE_THROTTLE_MS - elapsed);
      }
    },
    [flush],
  );

  const announceAlertEvent = useCallback(() => {
    pendingAlertsRef.current += 1;
    announceNowOrQueue();
  }, [announceNowOrQueue]);

  const announceConflict = useCallback(
    (message: string) => {
      announceNowOrQueue(message);
    },
    [announceNowOrQueue],
  );

  const announceConnection = useCallback(
    (status: FeedConnectionStatus) => {
      const msg =
        status === 'RECONNECTING'
          ? 'Live telemetry connection interrupted. Reconnecting.'
          : 'Live telemetry connection restored.';
      announceNowOrQueue(msg);
    },
    [announceNowOrQueue],
  );

  useEffect(() => {
    return () => {
      if (timerRef.current !== null) {
        window.clearTimeout(timerRef.current);
      }
    };
  }, []);

  return {
    announcement,
    announceAlertEvent,
    announceConflict,
    announceConnection,
  };
}
