import type {
  BoundingBox,
  CameraState,
  PreparedPolygon,
  ScreenPoint,
  UnwrappedRing,
  ViewportSize,
} from './types';

export const MIN_PX_PER_DEG = 1.5;
export const MAX_PX_PER_DEG = 2500;
export const MIN_CENTER_LAT = -85;
export const MAX_CENTER_LAT = 85;

/** Default camera centered on the Pacific restricted-zone sector (Z-01..Z-12). */
export const DEFAULT_CAMERA: CameraState = {
  centerLon360: 174,
  centerLat: 36,
  pxPerDeg: 42,
};

/** Wrap any longitude into [0, 360). */
export function toLon360(lon: number): number {
  const wrapped = ((lon % 360) + 360) % 360;
  return wrapped === 360 || wrapped === 0 ? 0 : wrapped;
}

/** Wrap any delta into [-180, 180). */
export function wrapDelta180(deltaDeg: number): number {
  const wrapped = (((deltaDeg + 180) % 360) + 360) % 360 - 180;
  return wrapped === 0 ? 0 : wrapped;
}

/**
 * Convert any longitude to signed [-180, 180].
 * Preserves +180 when `preferPositive180` is true (useful for bbox maxLon).
 */
export function toSignedLon(lon: number, preferPositive180 = false): number {
  const lon360 = toLon360(lon);
  if (lon360 === 180) {
    return preferPositive180 ? 180 : -180;
  }
  const signed = lon360 > 180 ? lon360 - 360 : lon360;
  return signed === 0 ? 0 : signed;
}

/** Normalize heading into [0, 360); returns null for missing or non-finite values. */
export function normalizeHeadingDeg(headingDeg: number | null | undefined): number | null {
  if (headingDeg === null || headingDeg === undefined || !Number.isFinite(headingDeg)) {
    return null;
  }
  const normalized = ((headingDeg % 360) + 360) % 360;
  return normalized === 0 || normalized === 360 ? 0 : normalized;
}

export function clamp(value: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, value));
}

export function clampCamera(camera: CameraState): CameraState {
  return {
    centerLon360: toLon360(camera.centerLon360),
    centerLat: clamp(camera.centerLat, MIN_CENTER_LAT, MAX_CENTER_LAT),
    pxPerDeg: clamp(camera.pxPerDeg, MIN_PX_PER_DEG, MAX_PX_PER_DEG),
  };
}

/** Project WGS84 (lon, lat) to canvas pixel coordinates relative to camera center. */
export function lonLatToScreen(
  lon: number,
  lat: number,
  camera: CameraState,
  viewport: ViewportSize,
): ScreenPoint {
  const dLon = wrapDelta180(toLon360(lon) - camera.centerLon360);
  return {
    x: viewport.width / 2 + dLon * camera.pxPerDeg,
    y: viewport.height / 2 - (lat - camera.centerLat) * camera.pxPerDeg,
  };
}

/** Project already-unwrapped longitude (possibly shifted by +/-360) to canvas pixel coordinates. */
export function unwrappedLonLatToScreen(
  unwrappedLon: number,
  lat: number,
  camera: CameraState,
  viewport: ViewportSize,
): ScreenPoint {
  return {
    x: viewport.width / 2 + (unwrappedLon - camera.centerLon360) * camera.pxPerDeg,
    y: viewport.height / 2 - (lat - camera.centerLat) * camera.pxPerDeg,
  };
}

/** Inverse projection from canvas pixel coordinates to signed WGS84 (lon in [-180, 180], lat in [-90, 90]). */
export function screenToLonLat(
  x: number,
  y: number,
  camera: CameraState,
  viewport: ViewportSize,
): { lon: number; lat: number } {
  const dLon = (x - viewport.width / 2) / camera.pxPerDeg;
  const lat = clamp(
    camera.centerLat - (y - viewport.height / 2) / camera.pxPerDeg,
    -90,
    90,
  );
  return {
    lon: toSignedLon(camera.centerLon360 + dLon, true),
    lat,
  };
}

/**
 * Compute viewport bounding box in RFC 7946 signed coordinates.
 * Emits `minLon > maxLon` when the viewport crosses the +/-180 antimeridian.
 */
export function viewportToBbox(camera: CameraState, viewport: ViewportSize): BoundingBox {
  const safePxPerDeg = Math.max(camera.pxPerDeg, MIN_PX_PER_DEG);
  const halfLonSpan = Math.max(viewport.width, 1) / (2 * safePxPerDeg);
  const halfLatSpan = Math.max(viewport.height, 1) / (2 * safePxPerDeg);

  const minLat = clamp(camera.centerLat - halfLatSpan, -90, 90);
  const maxLat = clamp(camera.centerLat + halfLatSpan, -90, 90);

  if (halfLonSpan * 2 >= 360) {
    return {
      minLon: -180,
      minLat,
      maxLon: 180,
      maxLat,
    };
  }

  const rawMinLon = camera.centerLon360 - halfLonSpan;
  const rawMaxLon = camera.centerLon360 + halfLonSpan;

  return {
    minLon: toSignedLon(rawMinLon, false),
    minLat,
    maxLon: toSignedLon(rawMaxLon, true),
    maxLat,
  };
}

export function formatBbox(bbox: BoundingBox): string {
  return [
    bbox.minLon.toFixed(5),
    bbox.minLat.toFixed(5),
    bbox.maxLon.toFixed(5),
    bbox.maxLat.toFixed(5),
  ].join(',');
}

export function panCameraByPixels(
  camera: CameraState,
  dx: number,
  dy: number,
): CameraState {
  return clampCamera({
    centerLon360: camera.centerLon360 - dx / camera.pxPerDeg,
    centerLat: camera.centerLat + dy / camera.pxPerDeg,
    pxPerDeg: camera.pxPerDeg,
  });
}

export function zoomCameraAtPoint(
  camera: CameraState,
  viewport: ViewportSize,
  factor: number,
  anchorX: number,
  anchorY: number,
): CameraState {
  const nextPxPerDeg = clamp(camera.pxPerDeg * factor, MIN_PX_PER_DEG, MAX_PX_PER_DEG);
  if (nextPxPerDeg === camera.pxPerDeg) {
    return camera;
  }

  const anchorLonUnwrapped =
    camera.centerLon360 + (anchorX - viewport.width / 2) / camera.pxPerDeg;
  const anchorLat =
    camera.centerLat - (anchorY - viewport.height / 2) / camera.pxPerDeg;

  const nextCenterLon =
    anchorLonUnwrapped - (anchorX - viewport.width / 2) / nextPxPerDeg;
  const nextCenterLat =
    anchorLat + (anchorY - viewport.height / 2) / nextPxPerDeg;

  return clampCamera({
    centerLon360: nextCenterLon,
    centerLat: nextCenterLat,
    pxPerDeg: nextPxPerDeg,
  });
}

/**
 * Unwrap a GeoJSON coordinate ring sequentially across +/-180 so polygons
 * straddling the antimeridian do not draw wrap-around horizontal artifacts.
 */
export function unwrapRing(ring: readonly (readonly number[])[]): UnwrappedRing {
  const count = ring.length;
  const points = new Float64Array(count * 2);
  if (count === 0) {
    return { points, minLon: 0, maxLon: 0, minLat: 0, maxLat: 0 };
  }

  const first = ring[0]!;
  let prevRawLon = first[0] ?? 0;
  let curLon = prevRawLon;
  const firstLat = first[1] ?? 0;
  let minLon = curLon;
  let maxLon = curLon;
  let minLat = firstLat;
  let maxLat = firstLat;

  points[0] = curLon;
  points[1] = firstLat;

  for (let i = 1; i < count; i += 1) {
    const coord = ring[i]!;
    const rawLon = coord[0] ?? prevRawLon;
    const lat = coord[1] ?? firstLat;
    curLon += wrapDelta180(rawLon - prevRawLon);
    prevRawLon = rawLon;

    points[i * 2] = curLon;
    points[i * 2 + 1] = lat;

    if (curLon < minLon) minLon = curLon;
    if (curLon > maxLon) maxLon = curLon;
    if (lat < minLat) minLat = lat;
    if (lat > maxLat) maxLat = lat;
  }

  return { points, minLon, maxLon, minLat, maxLat };
}

export function preparePolygonRings(
  rings: readonly (readonly (readonly number[])[])[],
): PreparedPolygon {
  const preparedRings: UnwrappedRing[] = [];
  let minLon = Infinity;
  let maxLon = -Infinity;
  let minLat = Infinity;
  let maxLat = -Infinity;

  for (const ring of rings) {
    if (ring.length === 0) continue;
    const unwrapped = unwrapRing(ring);
    preparedRings.push(unwrapped);
    if (unwrapped.minLon < minLon) minLon = unwrapped.minLon;
    if (unwrapped.maxLon > maxLon) maxLon = unwrapped.maxLon;
    if (unwrapped.minLat < minLat) minLat = unwrapped.minLat;
    if (unwrapped.maxLat > maxLat) maxLat = unwrapped.maxLat;
  }

  if (preparedRings.length === 0) {
    return { rings: [], minLon: 0, maxLon: 0, minLat: 0, maxLat: 0 };
  }

  return { rings: preparedRings, minLon, maxLon, minLat, maxLat };
}
