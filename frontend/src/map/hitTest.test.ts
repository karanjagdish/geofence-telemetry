import { describe, expect, it } from 'vitest';
import { hitTestMarkers } from './hitTest';
import type { ScreenMarker } from './types';

describe('hitTestMarkers', () => {
  it('returns the closest/top-most matching marker within tolerance', () => {
    const markers: ScreenMarker[] = [
      { assetId: 'AST-00001', x: 100, y: 100, radius: 5 },
      { assetId: 'AST-00002', x: 104, y: 102, radius: 5 },
      { assetId: 'AST-00003', x: 300, y: 240, radius: 5 },
    ];

    // AST-00002 is closer to (105, 103) and drawn after AST-00001
    expect(hitTestMarkers(markers, 105, 103, 10)).toBe('AST-00002');
    expect(hitTestMarkers(markers, 300, 240, 10)).toBe('AST-00003');
    expect(hitTestMarkers(markers, 500, 500, 10)).toBeNull();
  });

  it('prefers the top-most overlapping marker on exact center match', () => {
    const markers: ScreenMarker[] = [
      { assetId: 'AST-BOTTOM', x: 200, y: 200, radius: 6 },
      { assetId: 'AST-TOP', x: 200, y: 200, radius: 6 },
    ];

    expect(hitTestMarkers(markers, 200, 200, 10)).toBe('AST-TOP');
  });

  it('completes hit-testing across 3,000 markers in under 0.5 ms', () => {
    const markers: ScreenMarker[] = Array.from({ length: 3000 }, (_, i) => ({
      assetId: `AST-${String(i + 1).padStart(5, '0')}`,
      x: (i * 17) % 1280,
      y: (i * 13) % 800,
      radius: 5,
    }));

    // Warm up JIT before timing
    hitTestMarkers(markers, 640, 400, 10);

    const iterations = 50;
    const start = performance.now();
    for (let i = 0; i < iterations; i += 1) {
      hitTestMarkers(markers, (i * 29) % 1280, (i * 31) % 800, 10);
    }
    const avgMs = (performance.now() - start) / iterations;

    expect(avgMs).toBeLessThan(0.5);
  });
});
