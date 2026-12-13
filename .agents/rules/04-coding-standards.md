# SOLID Design, Coding Standards & PR Protocol

Read `docs/ARCHITECTURE.md` and this file before writing code or opening a pull request.

## 1. Backend SOLID & Layering Rules (`backend/`)
- **Strict Package Boundaries (enforced via ArchUnit):**
  - `controller/` — HTTP request/response mapping, role annotations, and RFC 9457 `ProblemDetail` translation only. Zero SQL, zero `JdbcTemplate`, zero repository imports, zero business rules.
  - `service/` — `@Transactional` boundaries, concurrency orchestration, and domain state transitions. Depend on focused interfaces (`GeofenceEvaluator`, `AlertOutboxPublisher`, `ReportValidator`) rather than concrete implementations where substitution or unit testing adds clarity.
  - `repository/` — Parameterized Spring `JdbcTemplate` / `NamedParameterJdbcTemplate` SQL only. Zero HTTP/Servlet types, zero Spring Security calls, zero business orchestration.
  - `validation/` — Pure, stateless Jackson `JsonNode` validators returning typed outcomes with zero Spring or database dependencies.
  - `geo/` — Pure JTS geometry loading, normalization, and `PreparedGeometry` evaluation.
- **No JPA / Hibernate:** Zero `jakarta.persistence.*`, `org.hibernate.*`, or Spring Data JPA imports anywhere in `backend/`.
- **Clean Java 21 Idioms:**
  - Constructor injection exclusively (`private final` fields; never `@Autowired` field injection).
  - Use Java `record` types for immutable DTOs, commands, and query results.
  - Keep methods cohesive and single-purpose; split complex SQL assembly or validation helpers rather than writing monolithic 150-line methods.
  - No swallowing exceptions; map domain failures to explicit exceptions translated centrally by `@RestControllerAdvice`.
- **Hot-Path Logging Discipline:** Never emit `log.info`/`log.warn` per report inside batch loops. Emit one structured summary log per batch with MDC correlation (`requestId`, `instanceId`).

## 2. Frontend Architecture & Clean Code (`frontend/`)
- **Strict Module Separation:**
  - `src/map/` — Pure TypeScript `<canvas>` engine (`projection.ts`, `renderer.ts`, `hitTest.ts`). **Zero React imports** so geometry and hit-testing remain 100% unit-testable in Vitest.
  - `src/services/` — HTTP `fetch` calls, Bearer auth headers, RFC 9457 `ProblemDetail` parsing, and `fetch`-based SSE stream reader. Components never call `fetch()` directly.
  - `src/hooks/` — TanStack Query hooks (`useAlerts`, `useAssetTrack`) and imperative off-React refs (`useAssetFeed`, `useAlertStream`).
  - `src/components/` — Focused UI components paired with scoped CSS Modules (`ComponentName.module.css`). Reference colors, spacing, and typography exclusively from `src/styles/tokens.css` (no hardcoded hex colors or inline theme styles).
  - `src/utils/logger.ts` — Route all browser console logging through `logger.ts` (`debug`/`info` gated by `import.meta.env.DEV || import.meta.env.VITE_DEBUG_LOGS === 'true'`). Never call raw `console.log` in application code or log tokens/per-frame ticks.
- **Type Safety:** TypeScript `strict: true` with zero `any` (unless justified inline). Keep `src/types/api.ts` strictly aligned with `api/openapi.yaml`.

## 3. Pre-PR Self-Check & Single-Pass Review Protocol
Before opening any PR:
1. **Run automated gates locally until 100% green:**
   - Backend: `cd backend && ./gradlew check` (JUnit 5, Testcontainers PG 16, ArchUnit, Spotless).
   - Frontend: `cd frontend && npm run verify` (`tsc --noEmit && eslint . && vitest run && vite build`).
2. **Verify scope:** Run `git diff --stat` and confirm only files belonging to the target GitHub Issue were modified.
3. **Preserve history:** Commit in small, logical increments explaining *what* changed and *why*. Never squash commits or force-push shared history.
4. **PR body:** Link the issue (`Closes #<N>`), paste exact verification command output, and note any edge cases or data defects observed.
5. **Review triage:** Reviews focus strictly on `BLOCKER` findings (correctness bugs, R1–R6 race/lock flaws, non-falsifiable tests, `openapi.yaml` drift, SOLID/layering leaks, air-gap/security regressions) so each PR lands in a single pass with at most one targeted fix commit.
