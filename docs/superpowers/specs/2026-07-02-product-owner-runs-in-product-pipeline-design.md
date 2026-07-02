# Product Owner Runs In Product Pipeline Design

**Problem**

`PRODUCT_OWNER` can use `/product-pipeline`, but cannot access the technical `/run-console`. Team run lists and run detail links currently point to the technical run console, which breaks the intended product-owner workflow.

**Goal**

Allow `PRODUCT_OWNER` to see the full run list for their team and open run details inside `/product-pipeline`, while preserving the existing technical run console for `TEAM_MEMBER` and platform operators.

**Design**

1. `/product-pipeline` becomes the single run-facing surface for `PRODUCT_OWNER`.
2. `/product-pipeline` without `runId` shows:
   - existing composer/launch UI
   - team-scoped run list loaded from `/api/runs`
3. `/product-pipeline?runId=<id>` opens the existing product-owner run view for the selected run.
4. `PRODUCT_OWNER` navigation to runs from overview and other PO-facing entry points must target `/product-pipeline`.
5. `TEAM_MEMBER`, `ADMIN`, and `FLOW_CONFIGURATOR` keep existing `/run-console` navigation and behavior.

**Non-Goals**

- Do not merge the technical `Run Console` into the product-owner experience.
- Do not expose technical tabs such as node logs, audit, publish/debug, or low-level runtime controls inside `/product-pipeline`.
- Do not change backend run scoping rules unless implementation proves the current `/api/runs` endpoint is insufficient.

**Backend Assumption**

`AuthorizationService.listAccessibleRuns(...)` already scopes non-platform users to their team, so `/api/runs` is suitable for the product-owner team run list.

**Frontend Changes**

- Add a small role-aware helper for run navigation paths.
- Reuse that helper in overview recent-runs links and any PO-facing run links.
- Extend `/product-pipeline` with a team runs panel that lists recent team runs and navigates by setting `runId` in the same route.

**Verification**

- `PRODUCT_OWNER` sees team runs in `/product-pipeline`.
- Clicking a run as `PRODUCT_OWNER` opens `/product-pipeline?runId=<id>`.
- `TEAM_MEMBER` still opens `/run-console?runId=<id>`.
