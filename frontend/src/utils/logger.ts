export type LogLevel = 'debug' | 'info' | 'warn' | 'error';

export interface LogEnvironment {
  DEV?: boolean;
  VITE_DEBUG_LOGS?: string;
}

function defaultEnv(): LogEnvironment {
  return {
    DEV: import.meta.env.DEV,
    VITE_DEBUG_LOGS: import.meta.env.VITE_DEBUG_LOGS,
  };
}

export function isDebugLoggingEnabled(env: LogEnvironment = defaultEnv()): boolean {
  return Boolean(env.DEV) || env.VITE_DEBUG_LOGS === 'true';
}

export interface Logger {
  debug(message: string, context?: Record<string, unknown>): void;
  info(message: string, context?: Record<string, unknown>): void;
  warn(message: string, context?: Record<string, unknown>): void;
  error(message: string, context?: Record<string, unknown>): void;
}

export function createLogger(envProvider: () => LogEnvironment = defaultEnv): Logger {
  return {
    debug(message, context) {
      if (!isDebugLoggingEnabled(envProvider())) {
        return;
      }
      if (context !== undefined) {
        console.debug(`[geofence] ${message}`, context);
      } else {
        console.debug(`[geofence] ${message}`);
      }
    },
    info(message, context) {
      if (!isDebugLoggingEnabled(envProvider())) {
        return;
      }
      if (context !== undefined) {
        console.info(`[geofence] ${message}`, context);
      } else {
        console.info(`[geofence] ${message}`);
      }
    },
    warn(message, context) {
      if (context !== undefined) {
        console.warn(`[geofence] ${message}`, context);
      } else {
        console.warn(`[geofence] ${message}`);
      }
    },
    error(message, context) {
      if (context !== undefined) {
        console.error(`[geofence] ${message}`, context);
      } else {
        console.error(`[geofence] ${message}`);
      }
    },
  };
}

export const logger = createLogger();
