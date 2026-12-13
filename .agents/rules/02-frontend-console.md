# Frontend Console Rules

Read `docs/ARCHITECTURE.md` and `.agents/rules/04-coding-standards.md` before modifying `frontend/`.

## Stack & Type Safety
- Use React 18+ with TypeScript in `strict` mode (`"strict": true` in `tsconfig.json`), Vite, CSS Modules (`*.module.css`) paired with `src/styles/tokens.css`, `AuthContext`, and TanStack Query.
- Do not introduce Redux, MapLibre, Mapbox, or Leaflet.
- Keep API request/response TypeScript types (`src/types/api.ts`) strictly aligned with `api/openapi.yaml`.
- Never use `any` unless accompanied by a brief inline comment explaining why it is unavoidable.
- Route all console output through `src/utils/logger.ts` (`debug`/`info` enabled only when `import.meta.env.DEV || import.meta.env.VITE_DEBUG_LOGS === 'true'`; never log tokens, credentials, or per-frame render ticks).

## Strict Air-Gap (Zero External Network Requests)
- The browser must make **zero** HTTP/WebSocket requests to any external host at runtime.
- Do not reference public CDNs, public map tile servers, Google Fonts, external icon kits, or telemetry/analytics scripts.
- Use a local system UI/monospace font stack in `tokens.css`, bundle icons locally via `lucide-react`, and bundle a static public-domain Natural Earth world land GeoJSON (~100 KB) inside the frontend build.

## High-Frequency Map & State Architecture
- Design for 3,000 live moving assets updating at ~1,500 reports/sec (5x replay speed).
- **Do not store high-frequency asset coordinates in React state (`useState`) on every update.** Poll `/api/v1/live/assets` deltas every 500 ms into a mutable off-React `Map` inside a `useRef` and render onto a pure HTML5 `<canvas>` (`src/map/`, zero React imports) throttled to `requestAnimationFrame` only when dirty.
- Keep UI and server state (auth session in `AuthContext`, zones/alerts/track history in TanStack Query, selected asset ID, connection indicator) in React.
- Connect to `/api/v1/live/events` via a lightweight `fetch()` ReadableStream SSE client sending `Authorization: Bearer <token>` and `Last-Event-ID` headers (never pass JWTs in URL query strings).
- Target zero main-thread tasks longer than `200 ms` while panning/zooming under 5x load.

## Functional & UX Requirements
- Render world landmasses, subtle lat/lon graticule, all 12 zones (preserving interior holes with `'evenodd'` fill, wrapping antimeridian `Z-08`, displaying class `RESTRICTED`/`ADVISORY` and name), selected asset track polyline, and all visible assets with normalized directional heading indicators (`((h % 360) + 360) % 360`).
- Clicking an asset displays its latest report and recent track in `AssetDrawer` (including `sourceType` in v1.1.0+).
- Provide sign-in for mounted accounts and display the currently signed-in operator/supervisor and role in `TopBar`.
- Alert panel supports `claim`, `release`, and `resolve` actions with role gating (`OPERATOR` vs `SUPERVISOR`). When a mutation fails with `409` (lost race or invalid state), display a clear, human-readable explanation naming the conflict and immediately invalidate `['alerts']` in TanStack Query—never a generic error toast.
- Display live-update connection status clearly (`Live` / `Reconnecting…`). After a 30-second network outage or backend restart, automatically reconnect with backoff and resynchronize alerts and viewport snapshot without requiring a page reload.

## Accessibility (WCAG 2.1 AA for Alert Workflow)
- Ensure full keyboard navigation and explicit `:focus-visible` indicators across sign-in, map zoom/pan controls, filters, alert rows, and claim/release/resolve dialogs.
- Use contrast-verified palette tokens in `src/styles/tokens.css` (`>= 4.5:1` text, `>= 3:1` UI borders).
- Use polite/throttled `aria-live="polite"` announcements for new alerts, `409` conflicts, and connection changes so screen readers are never flooded during burst events.
- Provide a non-map, keyboard-accessible table/list showing restricted/advisory zones and which assets are currently inside which zones.
