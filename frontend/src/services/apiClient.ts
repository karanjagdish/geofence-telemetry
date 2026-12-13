import type { ProblemDetail } from '../types/api';
import { logger } from '../utils/logger';

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly problem: ProblemDetail;

  constructor(problem: ProblemDetail) {
    super(problem.detail ?? problem.title);
    this.name = 'ApiError';
    this.status = problem.status;
    this.code = problem.code;
    this.problem = problem;
  }
}

function defaultCodeForStatus(status: number): string {
  switch (status) {
    case 400:
      return 'VALIDATION_FAILED';
    case 401:
      return 'UNAUTHENTICATED';
    case 403:
      return 'FORBIDDEN';
    case 404:
      return 'NOT_FOUND';
    case 409:
      return 'INVALID_STATE';
    case 413:
      return 'PAYLOAD_TOO_LARGE';
    case 415:
      return 'UNSUPPORTED_MEDIA_TYPE';
    default:
      return 'INTERNAL_ERROR';
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export async function parseProblemDetail(response: Response): Promise<ProblemDetail> {
  const fallback: ProblemDetail = {
    type: 'about:blank',
    title: response.statusText || 'Request failed',
    status: response.status,
    code: defaultCodeForStatus(response.status),
  };

  try {
    const text = await response.text();
    if (!text) {
      return fallback;
    }
    const parsed: unknown = JSON.parse(text);
    if (!isRecord(parsed)) {
      return fallback;
    }
    const status = typeof parsed.status === 'number' ? parsed.status : response.status;
    return {
      type: typeof parsed.type === 'string' ? parsed.type : 'about:blank',
      title: typeof parsed.title === 'string' ? parsed.title : fallback.title,
      status,
      code: typeof parsed.code === 'string' ? parsed.code : defaultCodeForStatus(status),
      detail: typeof parsed.detail === 'string' ? parsed.detail : undefined,
      instance: typeof parsed.instance === 'string' ? parsed.instance : undefined,
    };
  } catch {
    return fallback;
  }
}

let tokenProvider: () => string | null = () => null;
let unauthorizedHandler: (() => void) | null = null;

export function configureApiAuth(options: {
  getToken: () => string | null;
  onUnauthorized: () => void;
}): void {
  tokenProvider = options.getToken;
  unauthorizedHandler = options.onUnauthorized;
}

export function notifyUnauthorized(): void {
  unauthorizedHandler?.();
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE';
  body?: unknown;
  signal?: AbortSignal;
  skipAuth?: boolean;
  skipUnauthorizedHandler?: boolean;
  headers?: Record<string, string>;
}

export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const headers = new Headers(options.headers);
  headers.set('Accept', 'application/json');

  if (!options.skipAuth) {
    const token = tokenProvider();
    if (token) {
      headers.set('Authorization', `Bearer ${token}`);
    }
  }

  let body: string | undefined;
  if (options.body !== undefined) {
    headers.set('Content-Type', 'application/json');
    body = JSON.stringify(options.body);
  }

  const response = await fetch(path, {
    method: options.method ?? 'GET',
    headers,
    body,
    signal: options.signal,
  });

  if (!response.ok) {
    const problem = await parseProblemDetail(response);
    logger.warn('API request failed', {
      path,
      status: problem.status,
      code: problem.code,
    });
    if (response.status === 401 && !options.skipUnauthorizedHandler) {
      unauthorizedHandler?.();
    }
    throw new ApiError(problem);
  }

  return (await response.json()) as T;
}
