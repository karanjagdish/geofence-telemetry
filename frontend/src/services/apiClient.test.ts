import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  ApiError,
  apiRequest,
  configureApiAuth,
  parseProblemDetail,
} from './apiClient';

describe('apiClient and RFC 9457 ProblemDetail parsing', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    configureApiAuth({
      getToken: () => null,
      onUnauthorized: () => {},
    });
  });

  it('parses RFC 9457 application/problem+json payloads cleanly', async () => {
    const response = new Response(
      JSON.stringify({
        type: 'https://geofence.local/problems/conflict',
        title: 'Conflict',
        status: 409,
        code: 'ALERT_ALREADY_CLAIMED',
        detail: 'Alert ALT-1 is already claimed by op02',
        instance: '/api/v1/alerts/ALT-1/claim',
      }),
      {
        status: 409,
        headers: { 'Content-Type': 'application/problem+json' },
      },
    );

    const problem = await parseProblemDetail(response);
    expect(problem).toEqual({
      type: 'https://geofence.local/problems/conflict',
      title: 'Conflict',
      status: 409,
      code: 'ALERT_ALREADY_CLAIMED',
      detail: 'Alert ALT-1 is already claimed by op02',
      instance: '/api/v1/alerts/ALT-1/claim',
    });
  });

  it('falls back cleanly when error body is non-JSON (e.g., proxy HTML)', async () => {
    const response = new Response('<html>502 Bad Gateway</html>', {
      status: 502,
      statusText: 'Bad Gateway',
      headers: { 'Content-Type': 'text/html' },
    });

    const problem = await parseProblemDetail(response);
    expect(problem.status).toBe(502);
    expect(problem.code).toBe('INTERNAL_ERROR');
    expect(problem.title).toBe('Bad Gateway');
    expect(problem.type).toBe('about:blank');
  });

  it('attaches Authorization Bearer header and triggers onUnauthorized on 401', async () => {
    const onUnauthorized = vi.fn();
    configureApiAuth({
      getToken: () => 'jwt-sample-token',
      onUnauthorized,
    });

    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          type: 'about:blank',
          title: 'Unauthorized',
          status: 401,
          code: 'UNAUTHENTICATED',
          detail: 'Token expired',
        }),
        { status: 401, headers: { 'Content-Type': 'application/problem+json' } },
      ),
    );

    await expect(apiRequest('/api/v1/zones')).rejects.toBeInstanceOf(ApiError);

    expect(fetchSpy).toHaveBeenCalledTimes(1);
    const requestInit = fetchSpy.mock.calls[0]?.[1];
    const headers = new Headers(requestInit?.headers);
    expect(headers.get('Authorization')).toBe('Bearer jwt-sample-token');
    expect(onUnauthorized).toHaveBeenCalledTimes(1);
  });

  it('skips onUnauthorized when skipUnauthorizedHandler is true (login endpoint)', async () => {
    const onUnauthorized = vi.fn();
    configureApiAuth({
      getToken: () => 'stale-token',
      onUnauthorized,
    });

    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          type: 'about:blank',
          title: 'Unauthorized',
          status: 401,
          code: 'UNAUTHENTICATED',
          detail: 'Invalid credentials',
        }),
        { status: 401, headers: { 'Content-Type': 'application/problem+json' } },
      ),
    );

    await expect(
      apiRequest('/api/v1/auth/login', {
        method: 'POST',
        body: { username: 'op01', password: 'wrong' },
        skipAuth: true,
        skipUnauthorizedHandler: true,
      }),
    ).rejects.toMatchObject({
      status: 401,
      code: 'UNAUTHENTICATED',
    });

    expect(onUnauthorized).not.toHaveBeenCalled();
  });
});
