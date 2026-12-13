import { useQuery } from '@tanstack/react-query';
import { getAsset, getAssetTrack } from '../services/assetService';
import type { AssetPosition, TrackResponse } from '../types/api';

const DEFAULT_TRACK_LIMIT = 500;

export function useAssetTrack(assetId: string | null, enabled: boolean) {
  return useQuery<TrackResponse>({
    queryKey: ['asset-track', assetId, DEFAULT_TRACK_LIMIT],
    queryFn: ({ signal }) =>
      getAssetTrack(assetId!, { limit: DEFAULT_TRACK_LIMIT }, signal),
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
