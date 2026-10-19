# Design

## Context

See proposal.md for the problem and specs/gate-review-comments/spec.md for the behavior contract. The user confirmed that existing comments and replies must show the current profile name after a rename.

`GateReviewCommentService` persists `authorUserId`, `authorUsername` and `authorRole` on roots and replies. `GateReviewQueryService` delegates discussion operations and currently returns those entities through `ExecutionGateReviewUseCase`; `GateReviewController` and `GateReviewRestMapper` expose them. Request receipts serialize the persisted entity as the successful mutation result. User profiles already contain `displayName`; the auth repository port exposes individual lookups but no batch lookup by ids.

`GateReviewComments` renders saved usernames. `useGateReviewComments` polls open gates every two seconds and merges server lists followed by locally accepted roots. Last-occurrence merging currently lets an old local root or nested reply override refreshed metadata. Closed gates do not poll.

The main discussion spec predates the implemented replies and general roots described by the completed but unarchived `add-gate-discussion-panel` and `enhance-gate-discussions` changes. This change adds author presentation requirements without replacing their permission, general-context or immutable-message requirements. Its dynamic response metadata explicitly qualifies the older wording about replaying the original acknowledgment: saved message data remains identical while the derived display name is refreshed.

## Goals / Non-Goals

**Goals:** Keep profile-derived presentation outside immutable persistence and receipt data; use one bounded lookup for all distinct authors in a response; update author labels without losing local acknowledgments or drafts.

**Non-Goals:** Change status wording, author role snapshots, Rework instruction attribution, authorization, slot ownership or message identity. Add display-name snapshots, rename events, new polling or schema migrations.

## Decisions

### Project current names in the application response layer

Add discussion result projections for roots and replies under `application/execution/result` and an application assembler that copies stored scalar fields and attaches a resolved display name. Change the discussion return types in `ExecutionGateReviewUseCase` and its `GateReviewQueryService` implementation to these projections; keep `GateReviewCommentService` and its receipt payload classes as stored entities. Shape results only after the delegated service has authorized and completed the read, create or replay operation. Adapt controller and REST mapper to serialize projections with the existing response shape plus `author_display_name`, including nested replies and the direct reply response.

This avoids modifying managed JPA entities or historical receipts for a presentation concern. Keep existing identity fields and all code-context fields intact. Snapshotting names at creation would not satisfy the chosen rename behavior; repurposing `author_username` would change its meaning for existing consumers. A mapper that queries user repositories would put application work into the REST adapter and encourage per-message queries.

### Resolve all response authors in one batch

Add `findAllById(Collection<UUID>)` to `application/auth/port/out/UserRepository` and delegate it through `UserRepositoryImpl` to the existing JPA batch method. Gather distinct ids from roots and all replies, query only those users and build an id-to-display-name map. A single creation/replay response uses the same assembler with its relevant authors. Skip the lookup for an empty response.

Use the profile name when nonblank; otherwise use each message's saved username. Do not filter out disabled authors. Do not look up authors by username or fetch the entire user directory. The assembler exposes only display names and stored discussion fields, never user records, and does not cache names across requests. Missing users are a normal fallback; database lookup failures remain request failures handled by existing error paths.

### Keep receipt identity stable and project after replay

Receipts continue to store the original root/reply result with no new profile-derived fields. Exact retries use the same command fingerprints, message ids and stored data. Resolve the current name after receipt execution returns, including for old receipts created before deployment. Thus only `author_display_name` can change on rename; no receipt rewrite or new message is needed. Document this derived-field exception in the API contract.

### Prefer fresh metadata while retaining acknowledged messages

Extend frontend root/reply types with optional `author_display_name` for rolling compatibility. Render a nonblank display name or saved username with normal React text interpolation in both headers; use ids for keys and identity.

Adjust root and nested-reply merging in `useGateReviewComments`: for ids present in both the successful server response and accepted local state, the fetched fields win. Union replies by id, retain locally accepted ids absent from that response and retain ordering by created_at/id. Reconcile the accepted cache too, so it cannot reintroduce obsolete labels on later polls. Preserve the current gate/request guards, uncertain retry behavior and independent drafts. Reopening or explicitly reloading closed history fetches fresh names without adding closed-gate polling.

## Risks / Trade-offs

- Profile names are mutable and nonunique → use user/message ids for identity and retain saved usernames/roles for historical attribution.
- Deleted or malformed profiles cannot provide a current name → return the saved username without blocking history.
- Local acknowledgment merging can conceal a rename → add hook regressions for both roots and replies posted in the same session, including accepted ids absent from a response.
- Enriching receipts would freeze names or change replay storage → enrich only application results after receipt execution and verify old-receipt replay.
- Additional author queries could grow with discussion size → batch distinct author ids once per response and test repeated authors and empty lists.
- A rename immediately after response generation is visible on the next successful fetch; there is no push notification or cross-request profile cache.

## Migration Plan

No data migration or backfill. Deploy the additive backend first, then the frontend. Existing roots, replies and receipts gain names through projection. Old clients ignore the new field; new clients fall back to username when paired with an older backend. Rolling back either deployment requires no stored-data changes. Update docs/gate-discussions-api.md and the ru/en human-gate product documentation with current-name, fallback and replay semantics. Verify the existing browser review fixture with distinct logins/display names and capture desktop and narrow screenshots.

## Role status header completion

The role status header also shows the current profile name of the initial decision author and every claimed reviewer, with saved username fallback. Resolve by persisted user ids after authorization in one batch per review response. Add a separate application view wrapping the immutable GateReviewStateResult, carrying resolved initiator/reviewer labels; project reads and successful start/decision responses after receipt execution. Keep command receipt types and stored snapshots unchanged. REST adds cycle.initiated_by_display_name and slots[].reviewer_display_name; unclaimed slots have no user name. The frontend uses these names consistently in the visible tags, icon accessibility labels and tooltips. Existing review polling and closed-history reopening supply fresh names.
