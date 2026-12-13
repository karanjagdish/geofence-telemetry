import type { Geometry, MultiPolygon, Polygon } from 'geojson';
import { feature } from 'topojson-client';
import type { GeometryCollection, Topology } from 'topojson-specification';
import countriesAtlas from 'world-atlas/countries-110m.json';
import { preparePolygonRings } from './projection';
import type { PreparedPolygon } from './types';

function extractPolygons(geometry: Geometry | null): PreparedPolygon[] {
  if (!geometry) return [];
  if (geometry.type === 'Polygon') {
    return [preparePolygonRings((geometry as Polygon).coordinates)];
  }
  if (geometry.type === 'MultiPolygon') {
    return (geometry as MultiPolygon).coordinates.map((poly) =>
      preparePolygonRings(poly),
    );
  }
  return [];
}

function buildWorldLandPolygons(): readonly PreparedPolygon[] {
  const topology = countriesAtlas as unknown as Topology<{
    countries: GeometryCollection;
  }>;
  const collection = feature(topology, topology.objects.countries);
  const polygons: PreparedPolygon[] = [];
  for (const feat of collection.features) {
    polygons.push(...extractPolygons(feat.geometry));
  }
  return polygons;
}

/** Static bundled Natural Earth 110m land polygons (zero external runtime fetches). */
export const WORLD_LAND_POLYGONS: readonly PreparedPolygon[] = buildWorldLandPolygons();
