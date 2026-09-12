# Coding Agent Model Catalog Cache Design

## Goal

Avoid starting a temporary ACP process every time the backend needs the model
catalog for the same coding agent. Keep a successful catalog in backend memory
for 24 hours and invalidate it when runtime evidence shows that the catalog is
stale.

## Scope

The cache is owned by the backend model-catalog adapter and is keyed by the
normalized `codingAgent` value. It covers every existing consumer of
`CodingAgentModelCatalogPort`:

- flow run model preflight;
- actual flow run creation;
- benchmark creation;
- the default-model selector in runtime settings.

Assistant chat models are already held by the live assistant session and are
not loaded through `CodingAgentModelCatalogPort`. Gate chat models belong to a
specific persisted ACP session and include its current model. Those paths stay
session-specific and are outside this cache.

The cache is process-local. It is intentionally empty after a backend restart.

## Cache Semantics

The process-local map remains inside `AcpCodingAgentModelCatalogAdapter` and is
named `modelNamesCache`. Each `CachedModels` entry contains an immutable model
list, the successful-load time, the expiration time, and the last
refresh-on-miss attempt time.

The cache TTL and refresh-on-miss minimum age are independent Spring settings:

- `runtime.model-names-cache.ttl` defaults to `24h`;
- `runtime.model-names-cache.refresh-on-miss-min-age` defaults to `1h`.

Entries expire after the configured TTL. Reads do not extend their lifetime.
All age comparisons use the adapter's monotonic ticker rather than wall-clock
time.

Only successful, non-empty catalogs replace a cache entry. Such a load sets
both the successful-load time and the last refresh-attempt time to now. A failed
or empty age-qualified refresh retains the previous non-empty entry and the
attempt time recorded before ACP starts, preventing another refresh-on-miss
until the configured minimum age passes or the entry expires.

The existing single-flight behavior remains in place. Concurrent cache misses
for the same normalized agent share one ACP probe. Different agents can be
probed independently. The completed immutable result is published to the cache
before the shared probe completes.

## Invalidation

The cache entry for an agent is removed when runtime execution reports
`RUN_MODEL_UNAVAILABLE`. The node keeps its current failed result and is not
retried, because an AI turn may already have performed external side effects.
The next catalog request performs a fresh probe.

Runtime settings that can change the catalog invalidate affected cached data:

- coding agent;
- agent launch command;
- agent settings JSON;
- the flag enabling agent settings JSON;
- login-shell behavior.

Changing `default_coding_model` does not invalidate the catalog. The default is
stored separately and is evaluated against the current catalog during each
model-resolution operation.

Explicit invalidation may race with an in-flight probe. An invalidated probe
must not repopulate the cache after invalidation. This is enforced with an
invalidation generation (or equivalent token) checked before publishing the
probe result.

## Model Resolution Behavior

Normal model resolution reads through the cache. A cache hit does not start an
ACP process.

If pre-execution model validation detects that a requested model is absent, the
adapter atomically checks the cached entry's age. A refresh is allowed only when
the later of its successful-load time and last refresh-attempt time is at least
`refresh-on-miss-min-age` old. The attempt time is updated under the cache lock
before ACP starts, so concurrent misses cannot each reserve a refresh.

A cold or TTL-expired successful probe creates a new entry with age zero, so an
absent requested model immediately produces `RUN_MODEL_UNAVAILABLE` without a
second ACP process. An eligible older entry performs at most one shared ACP
refresh before pure model resolution is repeated. This path does not call
`invalidateModels`; explicit runtime and settings invalidation remain immediate
and ignore the refresh cooldown.

An empty fresh catalog continues to produce
`CODING_AGENT_MODEL_CATALOG_EMPTY`. A failed fresh probe continues to produce
`CODING_AGENT_MODEL_CATALOG_UNAVAILABLE` or the existing capacity error.

## Components

### `CodingAgentModelCatalogPort`

Expose catalog loading and explicit invalidation by coding agent. Test and stub
implementations may use a no-op invalidation when they do not cache.

### `AcpCodingAgentModelCatalogAdapter`

Store `modelNamesCache` entries, preserve single-flight probing, normalize cache
keys, enforce the configurable TTL and refresh cooldown, and prevent invalidated
in-flight probes from publishing stale values. A testable time source is used
so expiration and age-boundary tests do not sleep.

### `RunModelResolutionService`

Provide the application-facing invalidation operation. When a requested model
is missing during pre-execution resolution, request an optional age-qualified
refresh from the port and repeat the pure resolution step only when that refresh
was actually performed.

### Runtime execution failure handling

When `AiNodeExecutionService` receives `RUN_MODEL_UNAVAILABLE` from ACP, it
invalidates the catalog for the effective coding agent before preserving the
existing node-failure behavior.

### Runtime settings update handling

Publish or handle a focused runtime-model-configuration change signal after a
successful settings transaction. Invalidate only when catalog-affecting values
changed; unrelated runtime settings and `default_coding_model` do not flush the
cache.

## Testing

Adapter tests verify:

- a second load within 24 hours reuses the cached immutable result;
- a load after expiration probes again;
- a catalog younger than the refresh minimum age is not probed again;
- a catalog at the age boundary is refreshed once and its age resets;
- failed and empty refreshes retain the old entry and start a cooldown;
- different agents have independent entries;
- concurrent misses still perform one probe;
- failures and empty results are not cached;
- explicit invalidation forces the next load to probe;
- invalidation during an in-flight probe prevents stale repopulation.

Service tests verify that a fresh catalog is not reloaded, that an eligible
older catalog can resolve a newly available model, and that a persistent miss
is refreshed at most once.

Execution-service tests verify that `RUN_MODEL_UNAVAILABLE` invalidates the
agent cache while preserving the failed node outcome and issuing no second ACP
turn.

Settings tests verify that catalog-affecting changes invalidate the cache and
that changing only `default_coding_model` does not.

## Acceptance Criteria

- Reopening flow launch or runtime settings for the same agent within 24 hours
  does not start another catalog probe.
- A cold request for an unavailable model starts exactly one ACP probe.
- A missing model can trigger one refresh only after the configured minimum
  cache age or refresh-attempt cooldown has elapsed.
- Flow start after preflight and benchmark creation reuse the same cached
  catalog.
- A stale-model runtime failure invalidates the appropriate agent entry without
  retrying the failed AI node.
- Catalog-affecting runtime settings changes take effect on the next request.
- Existing API response shapes and frontend behavior remain unchanged.
