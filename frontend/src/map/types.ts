import type { AssetPosition, SourceType, TrackPoint, ZoneDefinition } from '../types/api';

export interface CameraState {
  /** Camera center longitude in unwrapped [0, 360) Pacific coordinates. */
  centerLon360: number;
  /** Camera center latitude in [-85, 85]. */
  centerLat: number;
  /** Zoom scale in CSS pixels per degree. */
  pxPerDeg: number;
}

export interface ViewportSize {
  width: number;
  height: number;
}

export interface BoundingBox {
  minLon: number;
  minLat: number;
  maxLon: number;
  maxLat: number;
}

export interface ScreenPoint {
  x: number;
  y: number;
}

export type AssetStatusFilter = 'ALL' | 'BREACH' | 'NORMAL';

export type SourceTypeFilter = 'ALL' | SourceType;

export interface MapFilters {
  showRestricted: boolean;
  showAdvisory: boolean;
  statusFilter: AssetStatusFilter;
  sourceTypeFilter: SourceTypeFilter;
}

export interface UnwrappedRing {
  /** Flat interleaved [lon0, lat0, lon1, lat1, ...] in unwrapped degrees. */
  points: Float64Array;
  minLon: number;
  maxLon: number;
  minLat: number;
  maxLat: number;
}

export interface PreparedPolygon {
  rings: readonly UnwrappedRing[];
  minLon: number;
  maxLon: number;
  minLat: number;
  maxLat: number;
}

export interface ScreenMarker {
  assetId: string;
  x: number;
  y: number;
  radius: number;
}

export interface MapRenderState {
  camera: CameraState;
  viewport: ViewportSize;
  zones: readonly ZoneDefinition[];
  assets: ReadonlyMap<string, AssetPosition>;
  selectedAssetId: string | null;
  selectedTrack: readonly TrackPoint[];
  filters: MapFilters;
}
