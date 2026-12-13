import { useQuery } from '@tanstack/react-query';
import { getZones } from '../services/zoneService';
import type { ZoneDefinition } from '../types/api';

export function useZones(enabled: boolean) {
  return useQuery<readonly ZoneDefinition[]>({
    queryKey: ['zones'],
    queryFn: ({ signal }) => getZones(signal),
    enabled,
    staleTime: Number.POSITIVE_INFINITY,
  });
}
