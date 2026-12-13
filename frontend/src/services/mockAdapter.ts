import type {
  AssetPosition,
  AssetsPage,
  LiveAssetsResponse,
  LoginRequest,
  LoginResponse,
  Role,
  TrackResponse,
  ZoneDefinition,
} from '../types/api';
import { ApiError } from './apiClient';

export function isMockModeEnabled(): boolean {
  return import.meta.env.DEV && import.meta.env.VITE_USE_MOCKS === 'true';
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
    source: i % 2 === 0 ? 'SAT-1' : 'AIS-2',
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
  return {
    accessToken: `mock-dev-token-${role.toLowerCase()}`,
    tokenType: 'Bearer',
    expiresInSec: 3600,
    user: {
      username: request.username.trim(),
      role,
    },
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

export async function mockGetAssetTrack(assetId: string): Promise<TrackResponse> {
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
  return {
    items: Array.from({ length: 6 }, (_, idx) => ({
      reportId: `mock-trk-${assetId}-${idx}`,
      observedAt: new Date(baseMs + idx * 60_000).toISOString(),
      lat: seed.lat + idx * 0.04,
      lon: wrapSignedLon(seed.lon360 + idx * 0.05),
      source: seed.source,
    })),
    truncated: false,
  };
}
