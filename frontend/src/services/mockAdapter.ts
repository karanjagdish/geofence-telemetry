import type {
  Alert,
  AlertsPage,
  AlertStatus,
  AssetPosition,
  AssetsPage,
  AuditEntry,
  AuditResponse,
  AuthUser,
  LiveAssetsResponse,
  LoginRequest,
  LoginResponse,
  Role,
  SourceType,
  TrackPoint,
  TrackResponse,
  ZoneDefinition,
} from '../types/api';
import { deriveSourceType } from '../utils/sourceType';
import { ApiError } from './apiClient';

export function isMockModeEnabled(): boolean {
  return import.meta.env.DEV && import.meta.env.VITE_USE_MOCKS === 'true';
}

const SESSION_STORAGE_KEY = 'geofence_auth_session';
let mockCurrentUser: AuthUser | null = null;

function resolveMockActor(): AuthUser {
  if (mockCurrentUser) {
    return mockCurrentUser;
  }
  try {
    const raw = sessionStorage.getItem(SESSION_STORAGE_KEY);
    if (raw) {
      const parsed: unknown = JSON.parse(raw);
      if (
        typeof parsed === 'object' &&
        parsed !== null &&
        'user' in parsed &&
        typeof (parsed as { user: unknown }).user === 'object' &&
        (parsed as { user: unknown }).user !== null
      ) {
        const user = (parsed as { user: AuthUser }).user;
        if (typeof user.username === 'string' && typeof user.role === 'string') {
          return user;
        }
      }
    }
  } catch {
    // Ignore storage unavailability in tests/restricted browsers.
  }
  return { username: 'op01', role: 'OPERATOR' };
}

const MOCK_USERS: Record<string, Role> = {
  op01: 'OPERATOR',
  op02: 'OPERATOR',
  sup01: 'SUPERVISOR',
  feed: 'INGEST',
};

const MOCK_ZONES: ZoneDefinition[] = [
  {
    zoneId: 'Z-01',
    name: 'Alpha Range',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [168.0, 38.0],
          [168.8, 38.0],
          [168.8, 38.6],
          [168.0, 38.6],
          [168.0, 38.0],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-02',
    name: 'Bravo Corridor',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [170.5, 35.1],
          [170.9, 34.95],
          [171.5, 35.0],
          [171.6, 35.5],
          [171.2, 35.8],
          [170.7, 35.7],
          [170.5, 35.1],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-03',
    name: 'Charlie Basin',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [172.5, 39.0],
          [173.9, 39.0],
          [173.9, 40.1],
          [172.5, 40.1],
          [172.5, 39.0],
        ],
        [
          [173.0, 39.4],
          [173.0, 39.8],
          [173.4, 39.8],
          [173.4, 39.4],
          [173.0, 39.4],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-04',
    name: 'Delta Field',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [174.0, 32.0],
          [175.0, 32.0],
          [175.0, 32.8],
          [174.0, 32.8],
          [174.0, 32.0],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-05',
    name: 'Echo Field',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [174.6, 32.4],
          [175.6, 32.4],
          [175.6, 33.2],
          [174.6, 33.2],
          [174.6, 32.4],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-06',
    name: 'Foxtrot Islands',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'MultiPolygon',
      coordinates: [
        [
          [
            [167.0, 33.0],
            [167.5, 33.0],
            [167.5, 33.5],
            [167.0, 33.5],
            [167.0, 33.0],
          ],
        ],
        [
          [
            [167.9, 33.2],
            [168.4, 33.2],
            [168.4, 33.8],
            [167.9, 33.8],
            [167.9, 33.2],
          ],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-07',
    name: 'Golf Sector',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [176.0, 36.0],
          [177.2, 36.0],
          [177.2, 36.4],
          [176.6, 36.4],
          [176.6, 37.0],
          [176.0, 37.0],
          [176.0, 36.0],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-08',
    name: 'Hotel Line',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'MultiPolygon',
      coordinates: [
        [
          [
            [179.3, 34.0],
            [180.0, 34.0],
            [180.0, 35.0],
            [179.3, 35.0],
            [179.3, 34.0],
          ],
        ],
        [
          [
            [-180.0, 34.0],
            [-179.4, 34.0],
            [-179.4, 35.0],
            [-180.0, 35.0],
            [-180.0, 34.0],
          ],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-09',
    name: 'India Advisory',
    zoneClass: 'ADVISORY',
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [169.5, 40.5],
          [170.3, 40.5],
          [170.3, 41.2],
          [169.5, 41.2],
          [169.5, 40.5],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-10',
    name: 'Juliet Advisory',
    zoneClass: 'ADVISORY',
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [171.9, 36.2],
          [172.4, 36.2],
          [172.4, 36.9],
          [171.9, 36.9],
          [171.9, 36.2],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-11',
    name: 'Kilo Point',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [169.0, 31.0],
          [169.03, 31.0],
          [169.03, 31.03],
          [169.0, 31.03],
          [169.0, 31.0],
        ],
      ],
    },
  },
  {
    zoneId: 'Z-12',
    name: 'Lima Bank',
    zoneClass: 'RESTRICTED',
    geometry: {
      type: 'Polygon',
      coordinates: [
        [
          [-178.5, 37.0],
          [-177.6, 37.0],
          [-177.6, 37.8],
          [-178.5, 37.8],
          [-178.5, 37.0],
        ],
      ],
    },
  },
];

interface MockAssetSeed {
  assetId: string;
  kind: string;
  lat: number;
  lon360: number;
  speedKn: number;
  headingDeg: number;
  source: string;
}

function wrapSignedLon(lon360: number): number {
  const normalized = ((lon360 + 180) % 360 + 360) % 360 - 180;
  return normalized === -180 ? 180 : normalized;
}

const MOCK_SOURCES = ['SAT-1', 'GND-1', 'MOB-1', 'AIS-2'] as const;

const MOCK_SEEDS: MockAssetSeed[] = Array.from({ length: 600 }, (_, i) => {
  const lon360 = 166.5 + ((i * 1.73) % 16.5);
  const lat = 30.8 + ((i * 0.61) % 10.8);
  const headingDeg = (i * 37) % 360;
  return {
    assetId: `AST-${String(i + 1).padStart(5, '0')}`,
    kind: i % 5 === 0 ? 'AIR' : 'SURFACE',
    lat,
    lon360,
    speedKn: i % 5 === 0 ? 240 + (i % 80) : 12 + (i % 18),
    headingDeg,
    source: MOCK_SOURCES[i % MOCK_SOURCES.length] ?? 'SAT-1',
  };
});

let mockTick = 0;

function computeMockAssets(limit: number): AssetPosition[] {
  const now = new Date().toISOString();
  const count = Math.min(limit, MOCK_SEEDS.length);
  const results: AssetPosition[] = [];

  for (let i = 0; i < count; i += 1) {
    const seed = MOCK_SEEDS[i];
    if (!seed) continue;
    const rad = (seed.headingDeg * Math.PI) / 180;
    const step = (mockTick * 0.008) % 2.4;
    const lat = Math.max(-85, Math.min(85, seed.lat + Math.cos(rad) * step));
    const lon360 = seed.lon360 + Math.sin(rad) * step;
    const lon = wrapSignedLon(lon360);
    const inRestricted =
      (lon >= 168.0 && lon <= 168.8 && lat >= 38.0 && lat <= 38.6) ||
      (lon >= 174.0 && lon <= 175.6 && lat >= 32.0 && lat <= 33.2) ||
      ((lon >= 179.3 || lon <= -179.4) && lat >= 34.0 && lat <= 35.0);

    results.push({
      assetId: seed.assetId,
      kind: seed.kind,
      reportId: `mock-${seed.assetId}-${mockTick}`,
      observedAt: now,
      lat,
      lon,
      speedKn: seed.speedKn,
      headingDeg: seed.headingDeg,
      source: seed.source,
      sourceType: deriveSourceType(seed.source),
      zoneIds: inRestricted ? ['Z-01'] : [],
      updatedAt: now,
    });
  }

  return results;
}

export async function mockLogin(request: LoginRequest): Promise<LoginResponse> {
  const role = MOCK_USERS[request.username.trim()];
  if (!role || !request.password) {
    throw new ApiError({
      type: 'about:blank',
      title: 'Unauthorized',
      status: 401,
      code: 'UNAUTHENTICATED',
      detail: 'Invalid username or password',
    });
  }
  const user: AuthUser = {
    username: request.username.trim(),
    role,
  };
  mockCurrentUser = user;
  return {
    accessToken: `mock-dev-token-${role.toLowerCase()}`,
    tokenType: 'Bearer',
    expiresInSec: 3600,
    user,
  };
}

export async function mockGetZones(): Promise<ZoneDefinition[]> {
  return MOCK_ZONES;
}

export async function mockGetAssets(limit = 1000): Promise<AssetsPage> {
  const items = computeMockAssets(limit);
  return { items, truncated: false };
}

export async function mockGetLiveAssets(
  since?: string | null,
  limit = 3000,
): Promise<LiveAssetsResponse> {
  mockTick += 1;
  const now = new Date().toISOString();
  const isSnapshot = !since;
  const all = computeMockAssets(limit);
  const items = isSnapshot ? all : all.filter((_, idx) => (idx + mockTick) % 4 === 0);
  return {
    serverTime: now,
    cursor: now,
    snapshot: isSnapshot,
    items,
    truncated: false,
  };
}

export async function mockGetAsset(assetId: string): Promise<AssetPosition> {
  const found = computeMockAssets(MOCK_SEEDS.length).find((a) => a.assetId === assetId);
  if (!found) {
    throw new ApiError({
      type: 'about:blank',
      title: 'Not Found',
      status: 404,
      code: 'NOT_FOUND',
      detail: `Asset ${assetId} not found`,
    });
  }
  return found;
}

export async function mockGetAssetTrack(
  assetId: string,
  sourceTypeFilter?: SourceType,
): Promise<TrackResponse> {
  const seed = MOCK_SEEDS.find((s) => s.assetId === assetId);
  if (!seed) {
    throw new ApiError({
      type: 'about:blank',
      title: 'Not Found',
      status: 404,
      code: 'NOT_FOUND',
      detail: `Asset ${assetId} not found`,
    });
  }
  const baseMs = Date.now() - 300_000;
  const points: TrackPoint[] = Array.from({ length: 6 }, (_, idx) => {
    const source = MOCK_SOURCES[idx % MOCK_SOURCES.length] ?? seed.source;
    return {
      reportId: `mock-trk-${assetId}-${idx}`,
      observedAt: new Date(baseMs + idx * 60_000).toISOString(),
      lat: seed.lat + idx * 0.04,
      lon: wrapSignedLon(seed.lon360 + idx * 0.05),
      source,
      sourceType: deriveSourceType(source),
    };
  });
  return {
    items: sourceTypeFilter
      ? points.filter((point) => point.sourceType === sourceTypeFilter)
      : points,
    truncated: false,
  };
}

const mockAlertsStore: Alert[] = [
  {
    alertId: 'ALT-1001',
    assetId: 'AST-00001',
    zoneId: 'Z-01',
    status: 'OPEN',
    openedAt: '2026-11-02T06:00:05.000Z',
    triggerReportId: 'mock-AST-00001-0',
    triggerObservedAt: '2026-11-02T06:00:04.000Z',
    claimedBy: null,
    claimedAt: null,
    resolvedBy: null,
    resolvedAt: null,
    resolutionNote: null,
  },
  {
    alertId: 'ALT-1002',
    assetId: 'AST-00002',
    zoneId: 'Z-02',
    status: 'OPEN',
    openedAt: '2026-11-02T06:01:10.000Z',
    triggerReportId: 'mock-AST-00002-0',
    triggerObservedAt: '2026-11-02T06:01:09.000Z',
    claimedBy: null,
    claimedAt: null,
    resolvedBy: null,
    resolvedAt: null,
    resolutionNote: null,
  },
  {
    alertId: 'ALT-1003',
    assetId: 'AST-00003',
    zoneId: 'Z-08',
    status: 'CLAIMED',
    openedAt: '2026-11-02T06:02:15.000Z',
    triggerReportId: 'mock-AST-00003-0',
    triggerObservedAt: '2026-11-02T06:02:14.000Z',
    claimedBy: 'op02',
    claimedAt: '2026-11-02T06:02:45.000Z',
    resolvedBy: null,
    resolvedAt: null,
    resolutionNote: null,
  },
  {
    alertId: 'ALT-1004',
    assetId: 'AST-00004',
    zoneId: 'Z-04',
    status: 'CLAIMED',
    openedAt: '2026-11-02T06:03:20.000Z',
    triggerReportId: 'mock-AST-00004-0',
    triggerObservedAt: '2026-11-02T06:03:19.000Z',
    claimedBy: 'op01',
    claimedAt: '2026-11-02T06:03:50.000Z',
    resolvedBy: null,
    resolvedAt: null,
    resolutionNote: null,
  },
  {
    alertId: 'ALT-1005',
    assetId: 'AST-00005',
    zoneId: 'Z-05',
    status: 'RESOLVED',
    openedAt: '2026-11-02T05:50:00.000Z',
    triggerReportId: 'mock-AST-00005-0',
    triggerObservedAt: '2026-11-02T05:49:58.000Z',
    claimedBy: 'op01',
    claimedAt: '2026-11-02T05:51:00.000Z',
    resolvedBy: 'op01',
    resolvedAt: '2026-11-02T05:55:00.000Z',
    resolutionNote: 'Verified diplomatic transit clearance.',
  },
];

const mockAuditStore = new Map<string, AuditEntry[]>([
  [
    'ALT-1001',
    [
      {
        at: '2026-11-02T06:00:05.000Z',
        actor: 'system',
        action: 'OPENED',
        fromStatus: null,
        toStatus: 'OPEN',
      },
    ],
  ],
  [
    'ALT-1002',
    [
      {
        at: '2026-11-02T06:01:10.000Z',
        actor: 'system',
        action: 'OPENED',
        fromStatus: null,
        toStatus: 'OPEN',
      },
    ],
  ],
  [
    'ALT-1003',
    [
      {
        at: '2026-11-02T06:02:15.000Z',
        actor: 'system',
        action: 'OPENED',
        fromStatus: null,
        toStatus: 'OPEN',
      },
      {
        at: '2026-11-02T06:02:45.000Z',
        actor: 'op02',
        action: 'CLAIMED',
        fromStatus: 'OPEN',
        toStatus: 'CLAIMED',
      },
    ],
  ],
  [
    'ALT-1004',
    [
      {
        at: '2026-11-02T06:03:20.000Z',
        actor: 'system',
        action: 'OPENED',
        fromStatus: null,
        toStatus: 'OPEN',
      },
      {
        at: '2026-11-02T06:03:50.000Z',
        actor: 'op01',
        action: 'CLAIMED',
        fromStatus: 'OPEN',
        toStatus: 'CLAIMED',
      },
    ],
  ],
  [
    'ALT-1005',
    [
      {
        at: '2026-11-02T05:50:00.000Z',
        actor: 'system',
        action: 'OPENED',
        fromStatus: null,
        toStatus: 'OPEN',
      },
      {
        at: '2026-11-02T05:51:00.000Z',
        actor: 'op01',
        action: 'CLAIMED',
        fromStatus: 'OPEN',
        toStatus: 'CLAIMED',
      },
      {
        at: '2026-11-02T05:55:00.000Z',
        actor: 'op01',
        action: 'RESOLVED',
        fromStatus: 'CLAIMED',
        toStatus: 'RESOLVED',
      },
    ],
  ],
]);

function findMockAlertIndex(alertId: string): number {
  const index = mockAlertsStore.findIndex((a) => a.alertId === alertId);
  if (index === -1) {
    throw new ApiError({
      type: 'about:blank',
      title: 'Not Found',
      status: 404,
      code: 'NOT_FOUND',
      detail: `Alert ${alertId} not found`,
    });
  }
  return index;
}

export async function mockGetAlerts(query: {
  status?: AlertStatus;
  assetId?: string;
  zoneId?: string;
  limit?: number;
  cursor?: string;
}): Promise<AlertsPage> {
  const limit = query.limit ?? 100;
  const filtered = mockAlertsStore
    .filter((a) => !query.status || a.status === query.status)
    .filter((a) => !query.assetId || a.assetId === query.assetId)
    .filter((a) => !query.zoneId || a.zoneId === query.zoneId)
    .sort((a, b) => a.openedAt.localeCompare(b.openedAt) || a.alertId.localeCompare(b.alertId));

  const startIdx = query.cursor
    ? Math.max(
        0,
        filtered.findIndex((a) => a.alertId === query.cursor) + 1,
      )
    : 0;

  const items = filtered.slice(startIdx, startIdx + limit).map((a) => ({ ...a }));
  const nextItem = filtered[startIdx + limit];
  const lastItem = items[items.length - 1];
  const nextCursor = nextItem && lastItem ? lastItem.alertId : null;

  return { items, nextCursor };
}

export async function mockGetAlertAudit(alertId: string): Promise<AuditResponse> {
  findMockAlertIndex(alertId);
  const entries = mockAuditStore.get(alertId) ?? [];
  return { items: entries.map((e) => ({ ...e })) };
}

export async function mockClaimAlert(alertId: string): Promise<Alert> {
  const actor = resolveMockActor();
  if (actor.role === 'INGEST') {
    throw new ApiError({
      type: 'about:blank',
      title: 'Forbidden',
      status: 403,
      code: 'FORBIDDEN',
      detail: 'INGEST role cannot claim alerts',
    });
  }
  const idx = findMockAlertIndex(alertId);
  const current = mockAlertsStore[idx]!;
  if (current.status === 'CLAIMED') {
    if (current.claimedBy === actor.username) {
      return { ...current };
    }
    throw new ApiError({
      type: 'about:blank',
      title: 'Conflict',
      status: 409,
      code: 'ALERT_ALREADY_CLAIMED',
      detail: `Alert ${alertId} is already claimed by ${current.claimedBy ?? 'another operator'}`,
    });
  }
  if (current.status === 'RESOLVED') {
    throw new ApiError({
      type: 'about:blank',
      title: 'Conflict',
      status: 409,
      code: 'INVALID_STATE',
      detail: `Alert ${alertId} is already RESOLVED`,
    });
  }

  const now = new Date().toISOString();
  const updated: Alert = {
    ...current,
    status: 'CLAIMED',
    claimedBy: actor.username,
    claimedAt: now,
  };
  mockAlertsStore[idx] = updated;
  const audit = mockAuditStore.get(alertId) ?? [];
  audit.push({
    at: now,
    actor: actor.username,
    action: 'CLAIMED',
    fromStatus: 'OPEN',
    toStatus: 'CLAIMED',
  });
  mockAuditStore.set(alertId, audit);
  return { ...updated };
}

export async function mockReleaseAlert(alertId: string): Promise<Alert> {
  const actor = resolveMockActor();
  if (actor.role === 'INGEST') {
    throw new ApiError({
      type: 'about:blank',
      title: 'Forbidden',
      status: 403,
      code: 'FORBIDDEN',
      detail: 'INGEST role cannot release alerts',
    });
  }
  const idx = findMockAlertIndex(alertId);
  const current = mockAlertsStore[idx]!;
  if (current.status !== 'CLAIMED') {
    throw new ApiError({
      type: 'about:blank',
      title: 'Conflict',
      status: 409,
      code: 'INVALID_STATE',
      detail: `Alert ${alertId} cannot be released from state ${current.status}`,
    });
  }
  if (actor.role !== 'SUPERVISOR' && current.claimedBy !== actor.username) {
    throw new ApiError({
      type: 'about:blank',
      title: 'Forbidden',
      status: 403,
      code: 'NOT_ALERT_OWNER',
      detail: `Alert ${alertId} is claimed by ${current.claimedBy ?? 'another operator'}`,
    });
  }

  const now = new Date().toISOString();
  const updated: Alert = {
    ...current,
    status: 'OPEN',
    claimedBy: null,
    claimedAt: null,
  };
  mockAlertsStore[idx] = updated;
  const audit = mockAuditStore.get(alertId) ?? [];
  audit.push({
    at: now,
    actor: actor.username,
    action: 'RELEASED',
    fromStatus: 'CLAIMED',
    toStatus: 'OPEN',
  });
  mockAuditStore.set(alertId, audit);
  return { ...updated };
}

export async function mockResolveAlert(alertId: string, note: string): Promise<Alert> {
  const actor = resolveMockActor();
  if (actor.role === 'INGEST') {
    throw new ApiError({
      type: 'about:blank',
      title: 'Forbidden',
      status: 403,
      code: 'FORBIDDEN',
      detail: 'INGEST role cannot resolve alerts',
    });
  }
  const trimmed = note.trim();
  if (trimmed.length === 0 || note.length > 500) {
    throw new ApiError({
      type: 'about:blank',
      title: 'Validation Failed',
      status: 400,
      code: 'VALIDATION_FAILED',
      detail: 'Resolution note must be 1..500 non-blank characters',
    });
  }
  const idx = findMockAlertIndex(alertId);
  const current = mockAlertsStore[idx]!;
  if (current.status === 'RESOLVED') {
    if (current.resolvedBy === actor.username) {
      return { ...current };
    }
    throw new ApiError({
      type: 'about:blank',
      title: 'Conflict',
      status: 409,
      code: 'INVALID_STATE',
      detail: `Alert ${alertId} is already RESOLVED by ${current.resolvedBy ?? 'another operator'}`,
    });
  }
  if (current.status !== 'CLAIMED') {
    throw new ApiError({
      type: 'about:blank',
      title: 'Conflict',
      status: 409,
      code: 'INVALID_STATE',
      detail: `Alert ${alertId} must be CLAIMED before resolving`,
    });
  }
  if (actor.role !== 'SUPERVISOR' && current.claimedBy !== actor.username) {
    throw new ApiError({
      type: 'about:blank',
      title: 'Forbidden',
      status: 403,
      code: 'NOT_ALERT_OWNER',
      detail: `Alert ${alertId} is claimed by ${current.claimedBy ?? 'another operator'}`,
    });
  }

  const now = new Date().toISOString();
  const updated: Alert = {
    ...current,
    status: 'RESOLVED',
    resolvedBy: actor.username,
    resolvedAt: now,
    resolutionNote: trimmed,
  };
  mockAlertsStore[idx] = updated;
  const audit = mockAuditStore.get(alertId) ?? [];
  audit.push({
    at: now,
    actor: actor.username,
    action: 'RESOLVED',
    fromStatus: 'CLAIMED',
    toStatus: 'RESOLVED',
  });
  mockAuditStore.set(alertId, audit);
  return { ...updated };
}
