import { describe, expect, it, vi, afterEach } from 'vitest';
import { createLogger, isDebugLoggingEnabled } from './logger';

describe('logger', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('disables debug and info logs in production when VITE_DEBUG_LOGS is not true', () => {
    expect(isDebugLoggingEnabled({ DEV: false, VITE_DEBUG_LOGS: 'false' })).toBe(false);
    expect(isDebugLoggingEnabled({ DEV: false })).toBe(false);

    const debugSpy = vi.spyOn(console, 'debug').mockImplementation(() => {});
    const infoSpy = vi.spyOn(console, 'info').mockImplementation(() => {});
    const warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => {});
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => {});

    const prodLogger = createLogger(() => ({ DEV: false, VITE_DEBUG_LOGS: 'false' }));
    prodLogger.debug('hidden debug');
    prodLogger.info('hidden info');
    prodLogger.warn('visible warn', { code: 500 });
    prodLogger.error('visible error');

    expect(debugSpy).not.toHaveBeenCalled();
    expect(infoSpy).not.toHaveBeenCalled();
    expect(warnSpy).toHaveBeenCalledTimes(1);
    expect(errorSpy).toHaveBeenCalledTimes(1);
  });

  it('enables debug and info logs when DEV is true or VITE_DEBUG_LOGS is true', () => {
    expect(isDebugLoggingEnabled({ DEV: true })).toBe(true);
    expect(isDebugLoggingEnabled({ DEV: false, VITE_DEBUG_LOGS: 'true' })).toBe(true);

    const debugSpy = vi.spyOn(console, 'debug').mockImplementation(() => {});
    const infoSpy = vi.spyOn(console, 'info').mockImplementation(() => {});

    const flagLogger = createLogger(() => ({ DEV: false, VITE_DEBUG_LOGS: 'true' }));
    flagLogger.debug('shown debug', { count: 3 });
    flagLogger.info('shown info');

    expect(debugSpy).toHaveBeenCalledWith('[geofence] shown debug', { count: 3 });
    expect(infoSpy).toHaveBeenCalledWith('[geofence] shown info');
  });
});
