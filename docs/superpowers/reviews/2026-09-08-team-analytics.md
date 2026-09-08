# Adversarial review: team analytics

Scope: the final uncommitted analytics implementation, including the removal of MANAGER migrations and project-card dashboard navigation. Every authenticated user is intentionally allowed to see all teams and participants. Generic project/run access and mutation permissions must remain unchanged.

## Findings and disposition

- **P2 — external API runs counted as human authors. Fixed.** ExternalRuntimeController launches with a null user and EXTERNAL_API source, producing the initiator `system`. Analytics recognized only SCHEDULE as automation. Both sources now appear in Automation, remain in team totals and are excluded from human counts and participant details. A regression test failed on EXTERNAL_API before the fix; parameterized service and real REST tests now pass.
- **P3 — deleted manager role still mentioned in user administration. Fixed.** Restored the original global account subtitle in both locales and removed the unused managed-team placeholder.
- **P1 — simplification admitted project-scoped API keys to user analytics. Fixed.** Removing User-specific authorization helpers left only the generic authenticated rule, which also accepts API keys. SecurityConfig now allows all four user roles on `/api/analytics/**`, including the relocated project autonomy route. Four real HTTP regressions reproduced the leak before the fix. External API and inbound webhook authentication remain unchanged. Independent re-review found no remaining actionable issues with this correction.

Independent re-review of these corrections found no remaining actionable issues. Review also covered scope authorization, assistant project context, filter/request races, operational run links, project-card navigation removal and legacy URL compatibility.

Final architecture review covered moving autonomy to `/api/analytics/projects/{projectId}/autonomy`, extracting analytics REST DTOs/mapping, adding the team query input port, and relocating frontend autonomy to the analytics domain. The original autonomy calculation service remains reused; obsolete project page/loading code and the former project API route are removed. Independent adversarial review found no actionable correctness, security or architecture regressions. The user's Lombok constructor refactors and index were preserved.

## Follow-up corrections after adversarial review

- **P2 — migrated scheduled runs classified as human activity. Fixed.** The projection now carries `scheduleId`; any non-null value identifies automation even when migration 068 backfilled the source as RUN_CONSOLE. Team totals retain the run, while active-member counts, member rows and member-run details exclude it. No migration is needed.
- **P3 — median rounded twice. Fixed.** Aggregation and API responses preserve raw elapsed minutes for timing totals, averages, median, and per-run durations. The UI alone rounds to seconds for minutes.seconds display. Durations of 61 and 64 seconds yield a median of 62.5 seconds; details show `1.01` and `1.04`.

Both permanent HTTP regression tests failed before correction. Independent re-review found no additional issues. Final targeted run: 39 backend tests passed, covering analytics endpoints, autonomy contracts, service calculations and architecture. Frontend code is unchanged by these corrections.

## Verification

- 130 focused frontend tests passed.
- 246 focused backend tests passed after the final relocation, including real autonomy response/calculation contracts, all four user roles, API-key and anonymous rejection, cross-team reads, unchanged generic project restrictions, both automation sources, assistant context and architecture rules. External API and webhook tests passed in the preceding access-boundary correction; their code is unchanged.
- Typecheck and ESLint passed.
- Production build passed; the existing Vite large-chunk warning remains.
- Browser smoke passed for all four roles, both tabs, participant drawer, mobile layout, the new autonomy API request and legacy UI redirects. Clicking a project card title leaves the Projects route selected.
- Both experimental SQL migrations and master includes are gone; application source contains no MANAGER or managed-team grants.
- Full suites were repeated before pushing the feature branch; see the verification below. No deployment or external data modification was performed.

## Verification before commit and push

- Full backend run: 1553 tests, 1 failure, 4 skipped. The unchanged process-lifecycle test `AcpProcessManagerTest.cleanupOrphanForceKillsRecordedProcessTree` failed while checking that a child process had exited.
- Independent repeat of the complete AcpProcessManagerTest class: 13 tests passed. The original full-run failure is recorded; the full suite was not rerun again.
- Full frontend run: 1196 tests passed, 4 skipped (148 files); typecheck passed.

## Removal of legacy autonomy URLs

The user explicitly dropped compatibility with old bookmarks and links. Removed `/autonomy` and `/projects/:projectId/autonomy`, the old header/project-label loader and assistant route mappings. Browser smoke now opens the canonical Analytics URL directly. Conflict resolution retains shared catalog role constants and `canViewCatalog`, while Analytics remains visible to every user role. Earlier legacy-redirect verification above describes the previous revision.

## Default team filter

Analytics now initializes the team filter from the authenticated user when no explicit team or project scope is in the URL. The first data request uses that scope. Clearing the filter keeps all teams selected during refresh and tab changes; users without a team keep the global view. Verified with 97 targeted frontend tests, typecheck and ESLint. Browser smoke passed after updating its cross-team fixture URL and waiting for the autonomy API response before assertions.

The live `test123` reproduction exposed a contract mismatch: `/auth/login` and `/auth/me` return `teamId`/`teamName`, while the first implementation read `team_id`. `AuthUser` now declares the real camelCase fields, and Analytics uses `teamId` both for the initial filter and for run-link visibility. The browser reproduction selects `Test Team` and adds its UUID as `team_id` to the Analytics URL.

## Execution and wait timing

Team, member and Automation rows expose average AI-node execution and user-wait time per run. Member details add the same averages as cards plus exact per-run sums. AI timing includes every completed AI attempt; user wait includes completed HUMAN_INPUT and HUMAN_APPROVAL gates. Open or malformed intervals are never extended to `run.finished_at`: details show their known lower bound and aggregate averages exclude the affected run while reporting coverage. Both interval sets are loaded in bulk. The team-table definition footer was removed, and Refresh now renders through the shared header actions portal.
