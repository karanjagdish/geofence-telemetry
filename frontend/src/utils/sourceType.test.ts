import { describe, expect, it } from 'vitest';
import { deriveSourceType, resolveSourceType } from './sourceType';

describe('sourceType helpers', () => {
  it('derives sourceType from raw source prefix', () => {
    expect(deriveSourceType('SAT-1')).toBe('SATELLITE');
    expect(deriveSourceType('GND-2')).toBe('GROUND');
    expect(deriveSourceType('MOB-3')).toBe('MOBILE');
    expect(deriveSourceType('XYZ-9')).toBe('UNKNOWN');
    expect(deriveSourceType('')).toBe('UNKNOWN');
    expect(deriveSourceType(null)).toBe('UNKNOWN');
    expect(deriveSourceType(undefined)).toBe('UNKNOWN');
  });

  it('prefers explicit sourceType over derived fallback', () => {
    expect(resolveSourceType('MOBILE', 'SAT-1')).toBe('MOBILE');
    expect(resolveSourceType(null, 'GND-1')).toBe('GROUND');
    expect(resolveSourceType(undefined, null)).toBe('UNKNOWN');
  });
});
