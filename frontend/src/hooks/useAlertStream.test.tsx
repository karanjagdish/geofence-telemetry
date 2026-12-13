import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthContext } from '../context/authTypes';
import type { AuthContextValue } from '../context/authTypes';
import * as sseClient from '../services/sseClient';
import {
  SSE_INITIAL_BACKOFF_MS,
  SSE_MAX_BACKOFF_MS,
  computeBackoffDelay,
  useAlertStream,
} from './useAlertStream';

function createWrapper(queryClient: QueryClient, token = 'jwt-token-123') {
  const authValue: AuthContextValue = {
    token,
    user: { username: 'op01', role: 'OPERATOR' },
    isAuthenticated: true,
    sessionNotice: null,
    login: async () => {},
    logout: () => {},
    clearSessionNotice: () => {},
  };

  return function Wrapper({ children }: { children: ReactNode }) {
    return (
      <QueryClientProvider client={queryClient}>
        <AuthContext.Provider value={authValue}>{children}</AuthContext.Provider>
      </QueryClientProvider>
    );
  };
}

describe('useAlertStream', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('computes exponential backoff starting at 1s and capping at 5s', () => {
    expect(computeBackoffDelay(0)).toBe(SSE_INITIAL_BACKOFF_MS);
    expect(computeBackoffDelay(1)).toBe(2000);
    expect(computeBackoffDelay(2)).toBe(4000);
    expect(computeBackoffDelay(3)).toBe(SSE_MAX_BACKOFF_MS);
    expect(computeBackoffDelay(4)).toBe(SSE_MAX_BACKOFF_MS);
  });

  it('reconnects with Last-Event-ID, invalidates alerts, and resets asset snapshot on recovery', async () => {
    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    });
    const invalidateSpy = vi.spyOn(queryClient, 'invalidateQueries');
    const resetSnapshot = vi.fn();

    let callCount = 0;
    const streamSpy = vi
      .spyOn(sseClient, 'streamSseEvents')
      .mockImplementation(async (options) => {
        callCount += 1;
        if (callCount === 1) {
          options.onOpen?.();
          options.onEvent({ id: '42', event: 'alert', data: '{"alertId":"ALT-1"}' });
          throw new Error('Connection dropped');
        }
        if (callCount === 2) {
          throw new Error('Still down');
        }
        options.onOpen?.();
        return new Promise<void>((resolve) => {
          options.signal.addEventListener('abort', () => resolve(), { once: true });
        });
      });

    const { result, unmount } = renderHook(
      () =>
        useAlertStream({
          enabled: true,
          onReconnectResetSnapshot: resetSnapshot,
        }),
      { wrapper: createWrapper(queryClient) },
    );

    await act(async () => {
      await Promise.resolve();
    });

    expect(result.current.connectionStatus).toBe('RECONNECTING');
    expect(invalidateSpy).toHaveBeenCalledWith({ queryKey: ['alerts'] });
    expect(resetSnapshot).not.toHaveBeenCalled();

    // First reconnect attempt after 1000ms (fails)
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1000);
    });
    expect(callCount).toBe(2);
    expect(streamSpy.mock.calls[1]?.[0].lastEventId).toBe('42');
    expect(result.current.connectionStatus).toBe('RECONNECTING');

    // Second reconnect attempt after 2000ms (succeeds)
    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(callCount).toBe(3);
    expect(streamSpy.mock.calls[2]?.[0].lastEventId).toBe('42');
    expect(result.current.connectionStatus).toBe('LIVE');
    expect(resetSnapshot).toHaveBeenCalledTimes(1);
    expect(invalidateSpy).toHaveBeenCalledTimes(2);

    unmount();
  });
});
