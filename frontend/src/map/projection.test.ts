import { describe, expect, it } from 'vitest';
import {
  DEFAULT_CAMERA,
  formatBbox,
  lonLatToScreen,
  normalizeHeadingDeg,
  panCameraByPixels,
  screenToLonLat,
  toLon360,
  toSignedLon,
  unwrapRing,
  viewportToBbox,
  zoomCameraAtPoint,
} from './projection';
import type { CameraState, ViewportSize } from './types';

describe('projection', () => {
  const viewport: ViewportSize = { width: 1000, height: 600 };

  it('normalizes heading degrees including negative, >=360, and nullish values', () => {
    expect(normalizeHeadingDeg(-10)).toBe(350);
    expect(normalizeHeadingDeg(370)).toBe(10);
    expect(normalizeHeadingDeg(360)).toBe(0);
    expect(normalizeHeadingDeg(-0)).toBe(0);
    expect(normalizeHeadingDeg(0)).toBe(0);
    expect(normalizeHeadingDeg(271.4)).toBeCloseTo(271.4, 6);
    expect(normalizeHeadingDeg(null)).toBeNull();
    expect(normalizeHeadingDeg(undefined)).toBeNull();
    expect(normalizeHeadingDeg(Number.NaN)).toBeNull();
    expect(normalizeHeadingDeg(Number.POSITIVE_INFINITY)).toBeNull();
  });

  it('converts between signed [-180, 180] and unwrapped [0, 360) Pacific longitudes', () => {
    expect(toLon360(-178.5)).toBeCloseTo(181.5, 6);
    expect(toLon360(179.3)).toBeCloseTo(179.3, 6);
    expect(toLon360(-180)).toBe(180);
    expect(toLon360(360)).toBe(0);

    expect(toSignedLon(181.5)).toBeCloseTo(-178.5, 6);
    expect(toSignedLon(179.3)).toBeCloseTo(179.3, 6);
    expect(toSignedLon(180, true)).toBe(180);
    expect(toSignedLon(180, false)).toBe(-180);
  });

  it('projects seamlessly across +/-180 antimeridian and roundtrips screen <-> world', () => {
    const camera: CameraState = {
      centerLon360: 180,
      centerLat: 34.5,
      pxPerDeg: 50,
    };

    const west = lonLatToScreen(179.3, 34.5, camera, viewport);
    const east = lonLatToScreen(-179.4, 34.5, camera, viewport);

    expect(west.x).toBeCloseTo(500 - 0.7 * 50, 6);
    expect(east.x).toBeCloseTo(500 + 0.6 * 50, 6);
    expect(east.x - west.x).toBeCloseTo(1.3 * 50, 6);

    const backEast = screenToLonLat(east.x, east.y, camera, viewport);
    expect(backEast.lon).toBeCloseTo(-179.4, 6);
    expect(backEast.lat).toBeCloseTo(34.5, 6);
  });

  it('emits standard bbox when not crossing antimeridian and minLon > maxLon when crossing +/-180', () => {
    const normalCam: CameraState = { centerLon360: 172, centerLat: 36, pxPerDeg: 100 };
    const normalBbox = viewportToBbox(normalCam, { width: 800, height: 400 });
    expect(normalBbox.minLon).toBeCloseTo(168, 6);
    expect(normalBbox.maxLon).toBeCloseTo(176, 6);
    expect(normalBbox.minLon).toBeLessThan(normalBbox.maxLon);

    const antimeridianCam: CameraState = {
      centerLon360: 180,
      centerLat: 34.5,
      pxPerDeg: 100,
    };
    const crossBbox = viewportToBbox(antimeridianCam, { width: 1000, height: 400 });
    expect(crossBbox.minLon).toBeCloseTo(175, 6);
    expect(crossBbox.maxLon).toBeCloseTo(-175, 6);
    expect(crossBbox.minLon).toBeGreaterThan(crossBbox.maxLon);
    expect(formatBbox(crossBbox)).toBe('175.00000,32.50000,-175.00000,36.50000');
  });

  it('handles exact 180 boundary without falsely flagging antimeridian wrap', () => {
    const camWestOf180: CameraState = { centerLon360: 175, centerLat: 35, pxPerDeg: 50 };
    const boxWest = viewportToBbox(camWestOf180, { width: 500, height: 200 });
    expect(boxWest.minLon).toBeCloseTo(170, 6);
    expect(boxWest.maxLon).toBe(180);
    expect(boxWest.minLon).toBeLessThan(boxWest.maxLon);

    const camEastOf180: CameraState = { centerLon360: 185, centerLat: 35, pxPerDeg: 50 };
    const boxEast = viewportToBbox(camEastOf180, { width: 500, height: 200 });
    expect(boxEast.minLon).toBe(-180);
    expect(boxEast.maxLon).toBeCloseTo(-170, 6);
    expect(boxEast.minLon).toBeLessThan(boxEast.maxLon);
  });

  it('unwraps antimeridian-crossing polygon rings continuously (Z-08)', () => {
    const ring = unwrapRing([
      [179.3, 34.0],
      [-179.4, 34.0],
      [-179.4, 35.0],
      [179.3, 35.0],
      [179.3, 34.0],
    ]);
    expect(ring.minLon).toBeCloseTo(179.3, 6);
    expect(ring.maxLon).toBeCloseTo(180.6, 6);
  });

  it('pans and zooms while pinning the anchor coordinate under the cursor', () => {
    const anchorX = 720;
    const anchorY = 180;
    const before = screenToLonLat(anchorX, anchorY, DEFAULT_CAMERA, viewport);
    const zoomed = zoomCameraAtPoint(DEFAULT_CAMERA, viewport, 1.5, anchorX, anchorY);
    const after = screenToLonLat(anchorX, anchorY, zoomed, viewport);

    expect(after.lon).toBeCloseTo(before.lon, 5);
    expect(after.lat).toBeCloseTo(before.lat, 5);

    const panned = panCameraByPixels(DEFAULT_CAMERA, 100, -50);
    expect(panned.centerLon360).toBeLessThan(DEFAULT_CAMERA.centerLon360);
    expect(panned.centerLat).toBeLessThan(DEFAULT_CAMERA.centerLat);
  });
});
