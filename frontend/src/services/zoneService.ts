import type { MultiPolygon, Polygon } from 'geojson';
import type { ZoneClass, ZoneDefinition } from '../types/api';
import { apiRequest } from './apiClient';
import { isMockModeEnabled, mockGetZones } from './mockAdapter';

interface RawZoneItem {
  zoneId?: string;
  name?: string;
  zoneClass?: ZoneClass;
  class?: ZoneClass;
  geometry?: Polygon | MultiPolygon;
  properties?: {
    zoneId?: string;
    name?: string;
    zoneClass?: ZoneClass;
    class?: ZoneClass;
  };
}

type RawZonesPayload =
  | ZoneDefinition[]
  | { items: RawZoneItem[] }
  | { type: 'FeatureCollection'; features: RawZoneItem[] };

function normalizeZone(raw: RawZoneItem): ZoneDefinition | null {
  const zoneId = raw.zoneId ?? raw.properties?.zoneId;
  const name = raw.name ?? raw.properties?.name;
  const zoneClass = raw.zoneClass ?? raw.class ?? raw.properties?.zoneClass ?? raw.properties?.class;
  const geometry = raw.geometry;
  if (!zoneId || !name || !zoneClass || !geometry) {
    return null;
  }
  return { zoneId, name, zoneClass, geometry };
}

export async function getZones(signal?: AbortSignal): Promise<ZoneDefinition[]> {
  if (isMockModeEnabled()) {
    return mockGetZones();
  }
  const payload = await apiRequest<RawZonesPayload>('/api/v1/zones', { signal });
  const rawList = Array.isArray(payload)
    ? payload
    : 'items' in payload
      ? payload.items
      : payload.features;
  return rawList.map(normalizeZone).filter((z): z is ZoneDefinition => z !== null);
}
