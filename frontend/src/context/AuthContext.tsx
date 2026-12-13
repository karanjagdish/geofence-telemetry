import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { configureApiAuth } from '../services/apiClient';
import { login as loginRequest } from '../services/authService';
import type { LoginRequest } from '../types/api';
import { logger } from '../utils/logger';
import { AuthContext } from './authTypes';
import type { AuthContextValue, AuthSession } from './authTypes';

const STORAGE_KEY = 'geofence_auth_session';

function readStoredSession(): AuthSession | null {
  try {
    const raw = sessionStorage.getItem(STORAGE_KEY);
    if (!raw) return null;
    const parsed: unknown = JSON.parse(raw);
    if (
      typeof parsed === 'object' &&
      parsed !== null &&
      'token' in parsed &&
      'user' in parsed &&
      typeof (parsed as { token: unknown }).token === 'string'
    ) {
      return parsed as AuthSession;
    }
    return null;
  } catch {
    return null;
  }
}

function writeStoredSession(session: AuthSession | null): void {
  try {
    if (session) {
      sessionStorage.setItem(STORAGE_KEY, JSON.stringify(session));
    } else {
      sessionStorage.removeItem(STORAGE_KEY);
    }
  } catch {
    // Ignore storage unavailability in restricted browser contexts.
  }
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<AuthSession | null>(() => readStoredSession());
  const [sessionNotice, setSessionNotice] = useState<string | null>(null);
  const tokenRef = useRef<string | null>(session?.token ?? null);

  tokenRef.current = session?.token ?? null;

  const handleUnauthorized = useCallback(() => {
    if (!tokenRef.current) {
      return;
    }
    tokenRef.current = null;
    writeStoredSession(null);
    setSession(null);
    setSessionNotice('Your session expired. Sign in again to resume live monitoring.');
    logger.info('Session cleared after 401 response');
  }, []);

  const unauthorizedRef = useRef(handleUnauthorized);
  unauthorizedRef.current = handleUnauthorized;

  const configureSync = useCallback(() => {
    configureApiAuth({
      getToken: () => tokenRef.current,
      onUnauthorized: () => unauthorizedRef.current(),
    });
  }, []);

  // Wire auth provider synchronously before child components run initial effects.
  const configuredRef = useRef(false);
  if (!configuredRef.current) {
    configuredRef.current = true;
    configureSync();
  }

  useEffect(() => {
    configureSync();
  }, [configureSync]);

  const login = useCallback(async (credentials: LoginRequest) => {
    const response = await loginRequest(credentials);
    const nextSession: AuthSession = {
      token: response.accessToken,
      user: response.user,
    };
    tokenRef.current = nextSession.token;
    writeStoredSession(nextSession);
    setSession(nextSession);
    setSessionNotice(null);
    logger.info('Operator authenticated', {
      username: response.user.username,
      role: response.user.role,
    });
  }, []);

  const logout = useCallback(() => {
    tokenRef.current = null;
    writeStoredSession(null);
    setSession(null);
    setSessionNotice(null);
    logger.info('Operator signed out');
  }, []);

  const clearSessionNotice = useCallback(() => {
    setSessionNotice(null);
  }, []);

  const value = useMemo<AuthContextValue>(
    () => ({
      token: session?.token ?? null,
      user: session?.user ?? null,
      isAuthenticated: session !== null,
      sessionNotice,
      login,
      logout,
      clearSessionNotice,
    }),
    [session, sessionNotice, login, logout, clearSessionNotice],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}
