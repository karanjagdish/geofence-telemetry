import type { AssetPosition, TrackPoint, ZoneDefinition } from '../types/api';
import { resolveSourceType } from '../utils/sourceType';
import {
  normalizeHeadingDeg,
  preparePolygonRings,
  toLon360,
  toSignedLon,
  unwrappedLonLatToScreen,
  wrapDelta180,
} from './projection';
import type {
  CameraState,
  MapRenderState,
  PreparedPolygon,
  ScreenMarker,
  ViewportSize,
} from './types';
import { WORLD_LAND_POLYGONS } from './worldLand';

interface MapPalette {
  ocean: string;
  landFill: string;
  landStroke: string;
  graticule: string;
  antimeridian: string;
  graticuleLabel: string;
  restrictedFill: string;
  restrictedStroke: string;
  restrictedLabel: string;
  advisoryFill: string;
  advisoryStroke: string;
  advisoryLabel: string;
  trackLine: string;
  trackPoint: string;
  assetNormal: string;
  assetBreach: string;
  assetSelected: string;
  assetStroke: string;
}

const PALETTE: MapPalette = {
  ocean: '#081224',
  landFill: '#17253d',
  landStroke: '#31476b',
  graticule: 'rgba(148, 163, 184, 0.16)',
  antimeridian: 'rgba(250, 204, 21, 0.35)',
  graticuleLabel: '#94a3b8',
  restrictedFill: 'rgba(239, 68, 68, 0.24)',
  restrictedStroke: '#f87171',
  restrictedLabel: '#fecaca',
  advisoryFill: 'rgba(245, 158, 11, 0.18)',
  advisoryStroke: '#fbbf24',
  advisoryLabel: '#fde68a',
  trackLine: '#7dd3fc',
  trackPoint: '#e0f2fe',
  assetNormal: '#38bdf8',
  assetBreach: '#ef4444',
  assetSelected: '#facc15',
  assetStroke: '#07111e',
};

interface PreparedZone {
  zone: ZoneDefinition;
  polygons: PreparedPolygon[];
  labelLon: number;
  labelLat: number;
}

function chooseGraticuleStep(pxPerDeg: number): number {
  if (pxPerDeg >= 80) return 1;
  if (pxPerDeg >= 30) return 2;
  if (pxPerDeg >= 10) return 5;
  if (pxPerDeg >= 4) return 15;
  return 30;
}

function visibleLonRange(
  camera: CameraState,
  viewport: ViewportSize,
): { minLon: number; maxLon: number; minLat: number; maxLat: number } {
  const halfLon = viewport.width / (2 * camera.pxPerDeg);
  const halfLat = viewport.height / (2 * camera.pxPerDeg);
  return {
    minLon: camera.centerLon360 - halfLon,
    maxLon: camera.centerLon360 + halfLon,
    minLat: Math.max(-90, camera.centerLat - halfLat),
    maxLat: Math.min(90, camera.centerLat + halfLat),
  };
}

function tracePolygonWithShift(
  ctx: CanvasRenderingContext2D,
  polygon: PreparedPolygon,
  lonShiftDeg: number,
  camera: CameraState,
  viewport: ViewportSize,
): void {
  const halfW = viewport.width / 2;
  const halfH = viewport.height / 2;
  const scale = camera.pxPerDeg;

  for (const ring of polygon.rings) {
    const pts = ring.points;
    if (pts.length < 4) continue;
    const x0 = halfW + (pts[0]! + lonShiftDeg - camera.centerLon360) * scale;
    const y0 = halfH - (pts[1]! - camera.centerLat) * scale;
    ctx.moveTo(x0, y0);
    for (let i = 2; i < pts.length; i += 2) {
      const x = halfW + (pts[i]! + lonShiftDeg - camera.centerLon360) * scale;
      const y = halfH - (pts[i + 1]! - camera.centerLat) * scale;
      ctx.lineTo(x, y);
    }
    ctx.closePath();
  }
}

function drawPolygonCopies(
  ctx: CanvasRenderingContext2D,
  polygon: PreparedPolygon,
  viewBounds: { minLon: number; maxLon: number; minLat: number; maxLat: number },
  camera: CameraState,
  viewport: ViewportSize,
): void {
  if (polygon.maxLat < viewBounds.minLat || polygon.minLat > viewBounds.maxLat) {
    return;
  }
  const minK = Math.floor((viewBounds.minLon - polygon.maxLon) / 360);
  const maxK = Math.ceil((viewBounds.maxLon - polygon.minLon) / 360);

  for (let k = minK; k <= maxK; k += 1) {
    const shift = k * 360;
    if (
      polygon.maxLon + shift < viewBounds.minLon ||
      polygon.minLon + shift > viewBounds.maxLon
    ) {
      continue;
    }
    tracePolygonWithShift(ctx, polygon, shift, camera, viewport);
  }
}

export class MapCanvasRenderer {
  private preparedZones: PreparedZone[] = [];
  private cachedZonesRef: readonly ZoneDefinition[] | null = null;
  private lastMarkers: ScreenMarker[] = [];

  getMarkers(): readonly ScreenMarker[] {
    return this.lastMarkers;
  }

  private ensurePreparedZones(zones: readonly ZoneDefinition[]): PreparedZone[] {
    if (this.cachedZonesRef === zones) {
      return this.preparedZones;
    }
    this.cachedZonesRef = zones;
    this.preparedZones = zones.map((zone) => {
      const rawPolys =
        zone.geometry.type === 'Polygon'
          ? [zone.geometry.coordinates]
          : zone.geometry.coordinates;
      const polygons = rawPolys.map((rings) => preparePolygonRings(rings));
      const firstPoly = polygons[0];
      const labelLon = firstPoly
        ? (firstPoly.minLon + firstPoly.maxLon) / 2
        : 0;
      const labelLat = firstPoly
        ? (firstPoly.minLat + firstPoly.maxLat) / 2
        : 0;
      return { zone, polygons, labelLon, labelLat };
    });
    return this.preparedZones;
  }

  render(ctx: CanvasRenderingContext2D, state: MapRenderState): readonly ScreenMarker[] {
    const { camera, viewport, zones, assets, selectedAssetId, selectedTrack, filters } = state;
    const viewBounds = visibleLonRange(camera, viewport);

    // Layer 1: Ocean, graticule, and bundled Natural Earth landmass
    this.drawBaseLayer(ctx, camera, viewport, viewBounds);

    // Layer 2: Zones (holes via 'evenodd', antimeridian copies via lon +/- 360)
    this.drawZonesLayer(ctx, zones, filters, camera, viewport, viewBounds);

    // Layer 3: Selected asset historical track polyline
    if (selectedTrack.length > 0) {
      this.drawTrackLayer(ctx, selectedTrack, camera, viewport);
    }

    // Layer 4: Live directional asset markers
    this.lastMarkers = this.drawAssetsLayer(
      ctx,
      assets,
      selectedAssetId,
      filters.statusFilter,
      filters.sourceTypeFilter,
      camera,
      viewport,
    );

    return this.lastMarkers;
  }

  private drawBaseLayer(
    ctx: CanvasRenderingContext2D,
    camera: CameraState,
    viewport: ViewportSize,
    viewBounds: { minLon: number; maxLon: number; minLat: number; maxLat: number },
  ): void {
    ctx.fillStyle = PALETTE.ocean;
    ctx.fillRect(0, 0, viewport.width, viewport.height);

    // Landmasses
    ctx.beginPath();
    for (const poly of WORLD_LAND_POLYGONS) {
      drawPolygonCopies(ctx, poly, viewBounds, camera, viewport);
    }
    ctx.fillStyle = PALETTE.landFill;
    ctx.fill('evenodd');
    ctx.strokeStyle = PALETTE.landStroke;
    ctx.lineWidth = 1;
    ctx.stroke();

    // Graticule lines & labels
    const step = chooseGraticuleStep(camera.pxPerDeg);
    const startLon = Math.floor(viewBounds.minLon / step) * step;
    const endLon = Math.ceil(viewBounds.maxLon / step) * step;
    const startLat = Math.max(-80, Math.floor(viewBounds.minLat / step) * step);
    const endLat = Math.min(80, Math.ceil(viewBounds.maxLat / step) * step);

    ctx.save();
    ctx.strokeStyle = PALETTE.graticule;
    ctx.lineWidth = 1;
    ctx.font = '11px ui-monospace, SFMono-Regular, Menlo, monospace';
    ctx.fillStyle = PALETTE.graticuleLabel;

    ctx.beginPath();
    for (let lon = startLon; lon <= endLon; lon += step) {
      const { x } = unwrappedLonLatToScreen(lon, camera.centerLat, camera, viewport);
      ctx.moveTo(x, 0);
      ctx.lineTo(x, viewport.height);
    }
    for (let lat = startLat; lat <= endLat; lat += step) {
      const { y } = unwrappedLonLatToScreen(camera.centerLon360, lat, camera, viewport);
      ctx.moveTo(0, y);
      ctx.lineTo(viewport.width, y);
    }
    ctx.stroke();

    // Highlight +/-180 antimeridian line(s)
    const minK = Math.floor((viewBounds.minLon - 180) / 360);
    const maxK = Math.ceil((viewBounds.maxLon - 180) / 360);
    ctx.strokeStyle = PALETTE.antimeridian;
    ctx.setLineDash([6, 4]);
    ctx.beginPath();
    for (let k = minK; k <= maxK; k += 1) {
      const lon = 180 + k * 360;
      const { x } = unwrappedLonLatToScreen(lon, camera.centerLat, camera, viewport);
      ctx.moveTo(x, 0);
      ctx.lineTo(x, viewport.height);
    }
    ctx.stroke();
    ctx.setLineDash([]);

    // Graticule coordinate ticks along top/left edges
    for (let lon = startLon; lon <= endLon; lon += step) {
      const { x } = unwrappedLonLatToScreen(lon, camera.centerLat, camera, viewport);
      if (x >= 28 && x <= viewport.width - 36) {
        const signed = toSignedLon(lon, true);
        const label = signed === 180 ? '180°' : `${signed}°`;
        ctx.fillText(label, x + 4, 14);
      }
    }
    for (let lat = startLat; lat <= endLat; lat += step) {
      const { y } = unwrappedLonLatToScreen(camera.centerLon360, lat, camera, viewport);
      if (y >= 24 && y <= viewport.height - 12) {
        ctx.fillText(`${lat}°`, 6, y - 4);
      }
    }
    ctx.restore();
  }

  private drawZonesLayer(
    ctx: CanvasRenderingContext2D,
    zones: readonly ZoneDefinition[],
    filters: MapRenderState['filters'],
    camera: CameraState,
    viewport: ViewportSize,
    viewBounds: { minLon: number; maxLon: number; minLat: number; maxLat: number },
  ): void {
    const prepared = this.ensurePreparedZones(zones);

    ctx.save();
    for (const item of prepared) {
      const isRestricted = item.zone.zoneClass === 'RESTRICTED';
      if (isRestricted && !filters.showRestricted) continue;
      if (!isRestricted && !filters.showAdvisory) continue;

      ctx.beginPath();
      for (const poly of item.polygons) {
        drawPolygonCopies(ctx, poly, viewBounds, camera, viewport);
      }

      ctx.fillStyle = isRestricted ? PALETTE.restrictedFill : PALETTE.advisoryFill;
      ctx.fill('evenodd');

      ctx.strokeStyle = isRestricted ? PALETTE.restrictedStroke : PALETTE.advisoryStroke;
      ctx.lineWidth = isRestricted ? 1.75 : 1.25;
      if (!isRestricted) {
        ctx.setLineDash([5, 4]);
      } else {
        ctx.setLineDash([]);
      }
      ctx.stroke();

      if (camera.pxPerDeg >= 10) {
        const labelLon360 = toLon360(item.labelLon);
        const minK = Math.floor((viewBounds.minLon - labelLon360) / 360);
        const maxK = Math.ceil((viewBounds.maxLon - labelLon360) / 360);
        ctx.setLineDash([]);
        ctx.font = '600 11px system-ui, -apple-system, sans-serif';
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        ctx.fillStyle = isRestricted ? PALETTE.restrictedLabel : PALETTE.advisoryLabel;
        for (let k = minK; k <= maxK; k += 1) {
          const unwrapped = labelLon360 + k * 360;
          if (unwrapped < viewBounds.minLon || unwrapped > viewBounds.maxLon) continue;
          const pt = unwrappedLonLatToScreen(unwrapped, item.labelLat, camera, viewport);
          ctx.fillText(`${item.zone.zoneId} · ${item.zone.name}`, pt.x, pt.y);
        }
      }
    }
    ctx.restore();
  }

  private drawTrackLayer(
    ctx: CanvasRenderingContext2D,
    track: readonly TrackPoint[],
    camera: CameraState,
    viewport: ViewportSize,
  ): void {
    if (track.length === 0) return;

    ctx.save();
    ctx.strokeStyle = PALETTE.trackLine;
    ctx.lineWidth = 2;
    ctx.beginPath();

    const first = track[0]!;
    let prevLon360 = toLon360(first.lon);
    let curUnwrapped =
      camera.centerLon360 + wrapDelta180(prevLon360 - camera.centerLon360);
    const startPt = unwrappedLonLatToScreen(curUnwrapped, first.lat, camera, viewport);
    ctx.moveTo(startPt.x, startPt.y);

    const screenPts: Array<{ x: number; y: number }> = [startPt];

    for (let i = 1; i < track.length; i += 1) {
      const point = track[i]!;
      const lon360 = toLon360(point.lon);
      const step = wrapDelta180(lon360 - prevLon360);
      prevLon360 = lon360;
      curUnwrapped += step;
      const pt = unwrappedLonLatToScreen(curUnwrapped, point.lat, camera, viewport);
      if (Math.abs(step) > 90) {
        ctx.moveTo(pt.x, pt.y);
      } else {
        ctx.lineTo(pt.x, pt.y);
      }
      screenPts.push(pt);
    }
    ctx.stroke();

    ctx.fillStyle = PALETTE.trackPoint;
    for (const pt of screenPts) {
      ctx.beginPath();
      ctx.arc(pt.x, pt.y, 2.5, 0, Math.PI * 2);
      ctx.fill();
    }
    ctx.restore();
  }

  private drawAssetsLayer(
    ctx: CanvasRenderingContext2D,
    assets: ReadonlyMap<string, AssetPosition>,
    selectedAssetId: string | null,
    statusFilter: MapRenderState['filters']['statusFilter'],
    sourceTypeFilter: MapRenderState['filters']['sourceTypeFilter'],
    camera: CameraState,
    viewport: ViewportSize,
  ): ScreenMarker[] {
    const markers: ScreenMarker[] = [];
    const pad = 16;
    const halfW = viewport.width / 2;
    const halfH = viewport.height / 2;
    const scale = camera.pxPerDeg;
    let selectedAsset: AssetPosition | null = null;

    ctx.save();
    ctx.strokeStyle = PALETTE.assetStroke;
    ctx.lineWidth = 1.25;

    for (const asset of assets.values()) {
      const isSelected = asset.assetId === selectedAssetId;
      const isBreach = (asset.zoneIds?.length ?? 0) > 0;

      if (!isSelected) {
        if (statusFilter === 'BREACH' && !isBreach) continue;
        if (statusFilter === 'NORMAL' && isBreach) continue;
        if (
          sourceTypeFilter !== 'ALL' &&
          resolveSourceType(asset.sourceType, asset.source) !== sourceTypeFilter
        ) {
          continue;
        }
      }

      if (isSelected) {
        selectedAsset = asset;
        continue;
      }

      const dLon = wrapDelta180(toLon360(asset.lon) - camera.centerLon360);
      const x = halfW + dLon * scale;
      const y = halfH - (asset.lat - camera.centerLat) * scale;

      if (
        x < -pad ||
        x > viewport.width + pad ||
        y < -pad ||
        y > viewport.height + pad
      ) {
        continue;
      }

      const radius = isBreach ? 6 : 4.5;
      const color = isBreach ? PALETTE.assetBreach : PALETTE.assetNormal;
      this.drawSingleAssetMarker(ctx, x, y, radius, color, asset.headingDeg, false);
      markers.push({ assetId: asset.assetId, x, y, radius });
    }

    if (selectedAsset) {
      const dLon = wrapDelta180(toLon360(selectedAsset.lon) - camera.centerLon360);
      const x = halfW + dLon * scale;
      const y = halfH - (selectedAsset.lat - camera.centerLat) * scale;
      const radius = 8;
      this.drawSingleAssetMarker(
        ctx,
        x,
        y,
        radius,
        PALETTE.assetSelected,
        selectedAsset.headingDeg,
        true,
      );
      markers.push({ assetId: selectedAsset.assetId, x, y, radius });
    }

    ctx.restore();
    return markers;
  }

  private drawSingleAssetMarker(
    ctx: CanvasRenderingContext2D,
    x: number,
    y: number,
    radius: number,
    fillColor: string,
    rawHeading: number | null | undefined,
    isSelected: boolean,
  ): void {
    const heading = normalizeHeadingDeg(rawHeading);
    ctx.fillStyle = fillColor;

    if (isSelected) {
      ctx.beginPath();
      ctx.arc(x, y, radius + 5, 0, Math.PI * 2);
      ctx.strokeStyle = PALETTE.assetSelected;
      ctx.lineWidth = 2;
      ctx.stroke();
      ctx.strokeStyle = PALETTE.assetStroke;
      ctx.lineWidth = 1.25;
    }

    if (heading === null) {
      ctx.beginPath();
      ctx.arc(x, y, radius, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      return;
    }

    const rad = (heading * Math.PI) / 180;
    ctx.save();
    ctx.translate(x, y);
    ctx.rotate(rad);
    ctx.beginPath();
    ctx.moveTo(0, -radius * 1.4);
    ctx.lineTo(radius * 0.95, radius * 1.0);
    ctx.lineTo(0, radius * 0.45);
    ctx.lineTo(-radius * 0.95, radius * 1.0);
    ctx.closePath();
    ctx.fill();
    ctx.stroke();
    ctx.restore();
  }
}
