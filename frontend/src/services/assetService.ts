import type {
  AssetPosition,
  AssetsPage,
  LiveAssetsResponse,
  SourceType,
  TrackResponse,
} from '../types/api';
import { apiRequest } from './apiClient';
import {
  isMockModeEnabled,
  mockGetAsset,
  mockGetAssetTrack,
  mockGetAssets,
  mockGetLiveAssets,
} from './mockAdapter';

export interface AssetsQuery {
  bbox: string;
  limit?: number;
}

export interface LiveAssetsQuery {
  bbox: string;
  since?: string | null;
  limit?: number;
}

export interface AssetTrackQuery {
  from?: string;
  to?: string;
  sourceType?: SourceType;
  limit?: number;
}

export async function getAssets(
  query: AssetsQuery,
  signal?: AbortSignal,
): Promise<AssetsPage> {
  if (isMockModeEnabled()) {
    return mockGetAssets(query.limit);
  }
  const params = new URLSearchParams({ bbox: query.bbox });
  if (query.limit !== undefined) {
    params.set('limit', String(query.limit));
  }
  return apiRequest<AssetsPage>(`/api/v1/assets?${params.toString()}`, { signal });
}

export async function getLiveAssets(
  query: LiveAssetsQuery,
  signal?: AbortSignal,
): Promise<LiveAssetsResponse> {
  if (isMockModeEnabled()) {
    return mockGetLiveAssets(query.since, query.limit);
  }
  const params = new URLSearchParams({ bbox: query.bbox });
  if (query.since) {
    params.set('since', query.since);
  }
  if (query.limit !== undefined) {
    params.set('limit', String(query.limit));
  }
  return apiRequest<LiveAssetsResponse>(`/api/v1/live/assets?${params.toString()}`, { signal });
}

export async function getAsset(assetId: string, signal?: AbortSignal): Promise<AssetPosition> {
  if (isMockModeEnabled()) {
    return mockGetAsset(assetId);
  }
  return apiRequest<AssetPosition>(`/api/v1/assets/${encodeURIComponent(assetId)}`, { signal });
}

export async function getAssetTrack(
  assetId: string,
  query: AssetTrackQuery = {},
  signal?: AbortSignal,
): Promise<TrackResponse> {
  if (isMockModeEnabled()) {
    return mockGetAssetTrack(assetId, query.sourceType);
  }
  const params = new URLSearchParams();
  if (query.from) params.set('from', query.from);
  if (query.to) params.set('to', query.to);
  if (query.sourceType) params.set('sourceType', query.sourceType);
  if (query.limit !== undefined) params.set('limit', String(query.limit));
  const qs = params.toString();
  const suffix = qs ? `?${qs}` : '';
  return apiRequest<TrackResponse>(
    `/api/v1/assets/${encodeURIComponent(assetId)}/track${suffix}`,
    { signal },
  );
}
