import { createContext } from 'react';
import type { AuthUser, LoginRequest } from '../types/api';

export interface AuthSession {
  token: string;
  user: AuthUser;
}

export interface AuthContextValue {
  token: string | null;
  user: AuthUser | null;
  isAuthenticated: boolean;
  sessionNotice: string | null;
  login: (credentials: LoginRequest) => Promise<void>;
  logout: () => void;
  clearSessionNotice: () => void;
}

export const AuthContext = createContext<AuthContextValue | null>(null);
