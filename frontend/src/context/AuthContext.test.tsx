import { StrictMode, useEffect } from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest, configureApiAuth } from '../services/apiClient';
import { AuthProvider } from './AuthContext';
import { useAuth } from './useAuth';

const STORAGE_KEY = 'geofence_auth_session';

function ChildEffectProbe({ path }: { path: string }) {
  const { isAuthenticated, user, sessionNotice } = useAuth();

  useEffect(() => {
    void apiRequest(path).catch(() => {
      // Handled by apiClient / AuthContext
    });
  }, [path]);

  return (
    <div>
      <span data-testid="auth-state">{isAuthenticated ? 'authed' : 'anon'}</span>
      <span data-testid="username">{user?.username ?? ''}</span>
      <span data-testid="notice">{sessionNotice ?? ''}</span>
    </div>
  );
}

describe('AuthContext session restoration', () => {
  beforeEach(() => {
    sessionStorage.clear();
    configureApiAuth({
      getToken: () => null,
      onUnauthorized: () => {},
    });
  });

  afterEach(() => {
    vi.restoreAllMocks();
    sessionStorage.clear();
  });

  it('attaches Authorization Bearer header on initial child effect mount when restored from sessionStorage', async () => {
    sessionStorage.setItem(
      STORAGE_KEY,
      JSON.stringify({
        token: 'restored-jwt-123',
        user: { username: 'op01', role: 'OPERATOR' },
      }),
    );

    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response(JSON.stringify({ items: [] }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      }),
    );

    render(
      <StrictMode>
        <AuthProvider>
          <ChildEffectProbe path="/api/v1/zones" />
        </AuthProvider>
      </StrictMode>,
    );

    await waitFor(() => {
      expect(fetchSpy).toHaveBeenCalled();
    });

    for (const call of fetchSpy.mock.calls) {
      const headers = new Headers(call[1]?.headers);
      expect(headers.get('Authorization')).toBe('Bearer restored-jwt-123');
    }
    expect(screen.getByTestId('auth-state')).toHaveTextContent('authed');
    expect(screen.getByTestId('username')).toHaveTextContent('op01');
  });

  it('clears restored sessionStorage and sets notice cleanly on 401 under StrictMode', async () => {
    sessionStorage.setItem(
      STORAGE_KEY,
      JSON.stringify({
        token: 'expired-jwt-456',
        user: { username: 'sup01', role: 'SUPERVISOR' },
      }),
    );

    vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response(
        JSON.stringify({
          type: 'about:blank',
          title: 'Unauthorized',
          status: 401,
          code: 'UNAUTHENTICATED',
          detail: 'Token expired',
        }),
        {
          status: 401,
          headers: { 'Content-Type': 'application/problem+json' },
        },
      ),
    );

    render(
      <StrictMode>
        <AuthProvider>
          <ChildEffectProbe path="/api/v1/zones" />
        </AuthProvider>
      </StrictMode>,
    );

    await waitFor(() => {
      expect(screen.getByTestId('auth-state')).toHaveTextContent('anon');
    });

    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    expect(screen.getByTestId('notice')).toHaveTextContent(
      'Your session expired. Sign in again to resume live monitoring.',
    );
  });
});
