import { logger } from '../utils/logger';
import { ApiError, notifyUnauthorized, parseProblemDetail } from './apiClient';

export interface SseEventFrame {
  id?: string;
  event: string;
  data: string;
}

export interface SseStreamOptions {
  url: string;
  token?: string | null;
  lastEventId?: string | null;
  signal: AbortSignal;
  onOpen?: () => void;
  onEvent: (frame: SseEventFrame) => void;
}

export async function streamSseEvents({
  url,
  token,
  lastEventId,
  signal,
  onOpen,
  onEvent,
}: SseStreamOptions): Promise<void> {
  const headers = new Headers();
  headers.set('Accept', 'text/event-stream');
  headers.set('Cache-Control', 'no-cache');
  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }
  if (lastEventId) {
    headers.set('Last-Event-ID', lastEventId);
  }

  const response = await fetch(url, {
    method: 'GET',
    headers,
    signal,
  });

  if (!response.ok) {
    const problem = await parseProblemDetail(response);
    logger.warn('SSE connection failed', {
      url,
      status: problem.status,
      code: problem.code,
    });
    if (response.status === 401) {
      notifyUnauthorized();
    }
    throw new ApiError(problem);
  }

  if (!response.body) {
    throw new Error('SSE response did not include a readable stream body');
  }

  onOpen?.();

  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');

  let buffer = '';
  let currentEvent = '';
  let currentId: string | undefined;
  let dataLines: string[] = [];

  const dispatchFrame = () => {
    if (dataLines.length === 0) {
      currentEvent = '';
      return;
    }
    const frame: SseEventFrame = {
      ...(currentId !== undefined ? { id: currentId } : {}),
      event: currentEvent || 'message',
      data: dataLines.join('\n'),
    };
    currentEvent = '';
    dataLines = [];
    onEvent(frame);
  };

  const processLine = (line: string) => {
    if (line === '') {
      dispatchFrame();
      return;
    }
    if (line.startsWith(':')) {
      return;
    }

    const colonIdx = line.indexOf(':');
    const field = colonIdx === -1 ? line : line.slice(0, colonIdx);
    const rawValue = colonIdx === -1 ? '' : line.slice(colonIdx + 1);
    const value = rawValue.startsWith(' ') ? rawValue.slice(1) : rawValue;

    switch (field) {
      case 'event':
        currentEvent = value;
        break;
      case 'data':
        dataLines.push(value);
        break;
      case 'id':
        if (!value.includes('\0')) {
          currentId = value;
        }
        break;
      default:
        break;
    }
  };

  const drainLines = (flush: boolean) => {
    let start = 0;
    for (let i = 0; i < buffer.length; i += 1) {
      const ch = buffer[i];
      if (ch === '\n') {
        processLine(buffer.slice(start, i));
        start = i + 1;
      } else if (ch === '\r') {
        if (i + 1 < buffer.length) {
          processLine(buffer.slice(start, i));
          if (buffer[i + 1] === '\n') {
            i += 1;
          }
          start = i + 1;
        } else if (flush) {
          processLine(buffer.slice(start, i));
          start = i + 1;
        } else {
          // Hold trailing CR in case LF arrives in the next chunk.
          break;
        }
      }
    }
    buffer = buffer.slice(start);
    if (flush && buffer.length > 0) {
      processLine(buffer);
      buffer = '';
    }
    if (flush && dataLines.length > 0) {
      dispatchFrame();
    }
  };

  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) {
        buffer += decoder.decode();
        drainLines(true);
        break;
      }
      if (value) {
        buffer += decoder.decode(value, { stream: true });
        drainLines(false);
      }
    }
  } finally {
    reader.releaseLock();
  }
}
