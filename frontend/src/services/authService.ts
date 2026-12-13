import type { LoginRequest, LoginResponse } from '../types/api';
import { apiRequest } from './apiClient';
import { isMockModeEnabled, mockLogin } from './mockAdapter';

export async function login(request: LoginRequest): Promise<LoginResponse> {
  if (isMockModeEnabled()) {
    return mockLogin(request);
  }
  return apiRequest<LoginResponse>('/api/v1/auth/login', {
    method: 'POST',
    body: request,
    skipAuth: true,
    skipUnauthorizedHandler: true,
  });
}
