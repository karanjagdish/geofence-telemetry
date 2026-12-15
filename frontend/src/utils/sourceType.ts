import type { SourceType } from '../types/api';

export const SOURCE_TYPE_VALUES: readonly SourceType[] = [
  'SATELLITE',
  'GROUND',
  'MOBILE',
  'UNKNOWN',
];

export const SOURCE_TYPE_LABELS: Record<SourceType, string> = {
  SATELLITE: 'Satellite',
  GROUND: 'Ground',
  MOBILE: 'Mobile',
  UNKNOWN: 'Unknown',
};

export function deriveSourceType(source?: string | null): SourceType {
  if (!source) return 'UNKNOWN';
  if (source.startsWith('SAT')) return 'SATELLITE';
  if (source.startsWith('GND')) return 'GROUND';
  if (source.startsWith('MOB')) return 'MOBILE';
  return 'UNKNOWN';
}

export function resolveSourceType(
  sourceType?: SourceType | null,
  source?: string | null,
): SourceType {
  return sourceType ?? deriveSourceType(source);
}
