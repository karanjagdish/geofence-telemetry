import { useQuery } from '@tanstack/react-query';
import { getAsset, getAssetTrack } from '../services/assetService';
import type { AssetPosition, SourceType, TrackResponse } from '../types/api';

const DEFAULT_TRACK_LIMIT = 500;

export function useAssetTrack(
  assetId: string | null,
  enabled: boolean,
  sourceType?: SourceType | null,
) {
  return useQuery<TrackResponse>({
    queryKey: ['asset-track', assetId, DEFAULT_TRACK_LIMIT, sourceType ?? null],
    queryFn: ({ signal }) =>
      getAssetTrack(
        assetId!,
        {
          limit: DEFAULT_TRACK_LIMIT,
          ...(sourceType ? { sourceType } : {}),
        },
        signal,
      ),
    enabled: enabled && assetId !== null,
  });
}

export function useAssetDetail(assetId: string | null, enabled: boolean) {
  return useQuery<AssetPosition>({
    queryKey: ['asset-detail', assetId],
    queryFn: ({ signal }) => getAsset(assetId!, signal),
    enabled: enabled && assetId !== null,
  });
}
