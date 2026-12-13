# Frontend Console Rules

## Stack & Type Safety
- Use React 18+ with TypeScript in `strict` mode (`"strict": true` in `tsconfig.json`).
- Keep API request/response TypeScript types strictly aligned with `openapi.yaml`.
- Never use `any` unless accompanied by a brief inline comment explaining why it is unavoidable.

## Strict Air-Gap (Zero External Network Requests)
- The browser must make **zero** HTTP/WebSocket requests to any external host at runtime.
- Do not reference public CDNs, public map tile servers, Google Fonts, external icon kits, or telemetry/analytics scripts.
- Bundle all JavaScript, CSS, fonts, icons, and optional basemap assets locally inside the container image.

## High-Frequency Map & State Architecture
- Design for 3,000 live moving assets updating at ~1,500 reports/sec (5x replay speed).
- **Do not store high-frequency asset coordinates in React state (`useState`/Redux) on every message.** Store live positions in a mutable off-React data structure (e.g., `Map` or typed arrays) and render onto an HTML5 `<canvas>` or WebGL map layer throttled to `requestAnimationFrame`.
- Keep UI state (auth session, alert list, selected asset detail/track, connection indicator) in React state.
- Target zero main-thread tasks longer than 200 ms while panning/zooming under 5x load.

## Functional & UX Requirements
- Render all assets (with directional heading indicators) and all zones (showing class `RESTRICTED`/`ADVISORY` and name).
- Clicking an asset displays its latest report and recent track (including `sourceType` in v1.1.0+).
- Provide sign-in for seeded accounts and display the currently signed-in operator/supervisor.
- Alert panel supports `claim`, `release`, and `resolve` actions. When a claim fails with `409` (lost race), display a clear, human-readable explanation naming the conflict—never a generic error toast.
- Display live-update connection status clearly. After a 30-second network outage, automatically reconnect and resynchronize state without requiring a page reload.

## Accessibility (WCAG 2.1 AA for Alert Workflow)
- Ensure full keyboard navigation and visible focus indicators across sign-in, filters, alert rows, and claim/release/resolve modals.
- Use polite/throttled `aria-live` announcements for new alerts so screen readers are never flooded during burst events.
- Provide a non-map, keyboard-accessible view (e.g., table/list) showing which assets are currently inside which zones.