import type { MultiPolygon, Polygon } from 'geojson';

export type Role = 'INGEST' | 'OPERATOR' | 'SUPERVISOR';

export interface AuthUser {
  username: string;
  role: Role;
}

export interface LoginRequest {
  username: string;
  password: string;
}

export interface LoginResponse {
  accessToken: string;
  tokenType: string;
  expiresInSec: number;
  user: AuthUser;
}

export type ProblemCode =
  | 'VALIDATION_FAILED'
  | 'UNAUTHENTICATED'
  | 'FORBIDDEN'
  | 'NOT_ALERT_OWNER'
  | 'NOT_FOUND'
  | 'ALERT_ALREADY_CLAIMED'
  | 'INVALID_STATE'
  | 'PAYLOAD_TOO_LARGE'
  | 'UNSUPPORTED_MEDIA_TYPE'
  | 'INTERNAL_ERROR'
  | (string & {});

export interface ProblemDetail {
  type: string;
  title: string;
  status: number;
  code: ProblemCode;
  detail?: string;
  instance?: string;
}

export type SourceType = 'SATELLITE' | 'GROUND' | 'MOBILE' | 'UNKNOWN';

export interface AssetPosition {
  assetId: string;
  kind?: string | null;
  reportId: string;
  observedAt: string;
  lat: number;
  lon: number;
  speedKn?: number | null;
  headingDeg?: number | null;
  source?: string | null;
  sourceType?: SourceType;
  zoneIds?: string[];
  updatedAt?: string;
}

export interface AssetsPage {
  items: AssetPosition[];
  truncated: boolean;
}

export interface LiveAssetsResponse {
  serverTime: string;
  cursor: string;
  snapshot: boolean;
  items: AssetPosition[];
  truncated: boolean;
}

export interface TrackPoint {
  reportId: string;
  observedAt: string;
  lat: number;
  lon: number;
  source?: string | null;
  sourceType?: SourceType;
}

export interface TrackResponse {
  items: TrackPoint[];
  truncated: boolean;
}

export type ZoneClass = 'RESTRICTED' | 'ADVISORY';

export interface ZoneDefinition {
  zoneId: string;
  name: string;
  zoneClass: ZoneClass;
  geometry: Polygon | MultiPolygon;
}

export type AlertStatus = 'OPEN' | 'CLAIMED' | 'RESOLVED';

export interface Alert {
  alertId: string;
  assetId: string;
  zoneId: string;
  status: AlertStatus;
  openedAt: string;
  triggerReportId: string;
  triggerObservedAt?: string;
  claimedBy?: string | null;
  claimedAt?: string | null;
  resolvedBy?: string | null;
  resolvedAt?: string | null;
  resolutionNote?: string | null;
}

export interface AlertsPage {
  items: Alert[];
  nextCursor: string | null;
}

export type AuditAction = 'OPENED' | 'CLAIMED' | 'RELEASED' | 'RESOLVED';

export interface AuditEntry {
  at: string;
  actor: string;
  action: AuditAction;
  fromStatus?: string | null;
  toStatus: AlertStatus;
}

export interface AuditResponse {
  items: AuditEntry[];
}

export interface Stats {
  received: number;
  accepted: number;
  duplicates: number;
  rejected: number;
  assets: number;
  alerts: {
    open: number;
    claimed: number;
    resolved: number;
  };
}
