import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, configureApiAuth } from './apiClient';
import { streamSseEvents } from './sseClient';
import type { SseEventFrame } from './sseClient';

function makeChunkedStream(chunks: string[]): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder();
  let index = 0;
  return new ReadableStream<Uint8Array>({
    pull(controller) {
      if (index >= chunks.length) {
        controller.close();
        return;
      }
      controller.enqueue(encoder.encode(chunks[index]));
      index += 1;
    },
  });
}

describe('sseClient streamSseEvents', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    configureApiAuth({
      getToken: () => null,
      onUnauthorized: () => {},
    });
  });

  it('sends Authorization Bearer and Last-Event-ID headers and parses chunked SSE frames and heartbeats', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        makeChunkedStream([
          ': heartbeat\n\n',
          'id: 101\r\nevent: alert\r',
          '\ndata: {"alertId":"ALT-1"}\r\n\r\n',
          'id: 102\ndata: line1\n',
          'data: line2\n\n',
        ]),
        {
          status: 200,
          headers: { 'Content-Type': 'text/event-stream' },
        },
      ),
    );

    const onOpen = vi.fn();
    const events: SseEventFrame[] = [];
    const controller = new AbortController();

    await streamSseEvents({
      url: '/api/v1/live/events',
      token: 'secret-jwt-token',
      lastEventId: '100',
      signal: controller.signal,
      onOpen,
      onEvent: (frame) => events.push(frame),
    });

    expect(onOpen).toHaveBeenCalledTimes(1);
    expect(fetchSpy).toHaveBeenCalledTimes(1);

    const [requestedUrl, init] = fetchSpy.mock.calls[0]!;
    expect(requestedUrl).toBe('/api/v1/live/events');
    expect(String(requestedUrl)).not.toContain('secret-jwt-token');

    const headers = new Headers(init?.headers);
    expect(headers.get('Authorization')).toBe('Bearer secret-jwt-token');
    expect(headers.get('Last-Event-ID')).toBe('100');
    expect(headers.get('Accept')).toBe('text/event-stream');

    expect(events).toEqual([
      {
        id: '101',
        event: 'alert',
        data: '{"alertId":"ALT-1"}',
      },
      {
        id: '102',
        event: 'message',
        data: 'line1\nline2',
      },
    ]);
  });

  it('triggers onUnauthorized and throws ApiError when server returns 401', async () => {
    const onUnauthorized = vi.fn();
    configureApiAuth({
      getToken: () => 'expired-token',
      onUnauthorized,
    });

    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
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

    const controller = new AbortController();
    await expect(
      streamSseEvents({
        url: '/api/v1/live/events',
        token: 'expired-token',
        signal: controller.signal,
        onEvent: () => {},
      }),
    ).rejects.toBeInstanceOf(ApiError);

    expect(onUnauthorized).toHaveBeenCalledTimes(1);
  });
});
