# Expected Mutations Project-Glob Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Extend `expected_mutations` so project-scoped literal paths and glob patterns can validate real file mutations, including DB-scoped glob resolution via `node_id`.

**Architecture:** Keep `expected_mutations` as a validation contract resolved at runtime immediately before and after node execution. Reuse the existing artifact path resolution split for DB-backed vs filesystem-backed globs, but add a mutation-specific snapshot model that supports single-file and multi-file candidates with `changed_any` semantics for globs.

**Tech Stack:** Java 21, Spring Boot, Jackson/Lombok workflow models, JUnit 5, existing runtime audit/artifact persistence, React flow editor for YAML authoring support.

---

## File Structure

**Primary backend files**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/PathRequirement.java`
  Add optional `nodeId` to `expected_mutations` / path requirements.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java`
  Enforce new `expected_mutations` rules: `scope=project` only, `node_id` only for glob paths, reject illegal combinations.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java`
  Expose reusable helpers that resolve project-scope glob candidates for mutation validation.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java`
  Replace single-path mutation snapshot logic with multi-candidate snapshot/compare logic and `changed_any` semantics.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java`
  Update mutation snapshot method signatures if needed.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
  Pass the new before-snapshot structure into validation.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java`
  Pass the new before-snapshot structure into validation.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/AuditTxService.java`
  Optional: include checksum when recording `ArtifactKind.MUTATION`.

**Supporting backend files**
- Modify: `backend/src/main/resources/schemas/node-ai.schema.json`
- Modify: `backend/src/main/resources/schemas/node-command.schema.json`
- Modify: `backend/src/main/resources/schemas/node-human-approval-gate.schema.json`
- Modify: `backend/src/main/resources/schemas/node-human-input-gate.schema.json`
- Modify: `backend/src/main/resources/schemas/node-terminal.schema.json`
  Allow `node_id` on path requirements where `expected_mutations` is accepted and document project-scope restriction.

**Documentation**
- Modify: `docs/spec/execution/node_validation/spec.md`
- Modify: `docs/spec/execution/node_validation/design.md`
- Modify: `docs/spec/execution/artifacts/spec.md`
- Modify: `docs/spec/execution/artifacts/design.md`
  Update resolution and validation semantics for `expected_mutations`.

**Frontend**
- Modify: `frontend/src/utils/flowSerializer.js`
- Modify: `frontend/src/utils/flowValidator.js`
- Modify: `frontend/src/components/flow/NodeEditPanel.jsx`
- Modify: `frontend/src/hooks/useFlowEditor.js`
  Support authoring and client-side validation of `node_id` for `expected_mutations`.

**Tests**
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/FlowValidatorTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/GlobArtifactRefDbResolutionTest.java`
- Create or modify: `backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java`
  Cover filesystem and DB-backed mutation glob scenarios.

## Task 1: Extend the Workflow Contract

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/PathRequirement.java`
- Modify: `backend/src/main/resources/schemas/node-ai.schema.json`
- Modify: `backend/src/main/resources/schemas/node-command.schema.json`
- Modify: `backend/src/main/resources/schemas/node-human-approval-gate.schema.json`
- Modify: `backend/src/main/resources/schemas/node-human-input-gate.schema.json`
- Modify: `backend/src/main/resources/schemas/node-terminal.schema.json`
- Test: `backend/src/test/java/ru/hgd/sdlc/catalog/FlowYamlParserTest.java`

- [ ] **Step 1: Add a parsing test for `expected_mutations.node_id`**

Add a parser test case proving YAML with:

```yaml
expected_mutations:
  - scope: project
    path: "openspec/changes/*/tasks.md"
    node_id: ai-propose
    required: true
```

round-trips into `NodeModel.expectedMutations[].nodeId == "ai-propose"`.

- [ ] **Step 2: Run the focused parser test and verify it fails**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest"`

Expected: FAIL because `PathRequirement` does not expose `nodeId`.

- [ ] **Step 3: Add `nodeId` to `PathRequirement`**

Update `PathRequirement` to include:

```java
    @JsonProperty("node_id")
    private String nodeId;
```

while preserving existing `path`, `scope`, `required`, `modifiable` fields.

- [ ] **Step 4: Update JSON schemas to allow `node_id` on nodes that accept `expected_mutations`**

Add optional `node_id` string support to the schema object used by `expected_mutations`, without changing `produced_artifacts` semantics.

- [ ] **Step 5: Re-run the focused parser test**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest"`

Expected: PASS

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/PathRequirement.java backend/src/main/resources/schemas backend/src/test/java/ru/hgd/sdlc/catalog/FlowYamlParserTest.java
git commit -m "feat(flow): add node_id to expected mutations"
```

## Task 2: Enforce Flow Validation Rules

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java`
- Modify: `frontend/src/utils/flowValidator.js`
- Test: `backend/src/test/java/ru/hgd/sdlc/catalog/FlowValidatorTest.java`

- [ ] **Step 1: Add failing backend validator tests for allowed and forbidden combinations**

Cover at least these scenarios:
- `scope: run` in `expected_mutations` -> invalid
- literal `scope: project` path without `node_id` -> valid
- literal `scope: project` path with `node_id` -> invalid
- glob `scope: project` path with `node_id` -> valid
- glob `scope: project` path without `node_id` -> valid

- [ ] **Step 2: Run validator tests and verify failure**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.flow.FlowValidatorTest"`

Expected: FAIL because validator currently allows `run` scope and ignores `node_id` semantics.

- [ ] **Step 3: Implement backend validation rules**

In `FlowValidator.validateNodeContracts(...)`:
- reject `expected_mutations` with scope other than `project`
- detect glob via the same pattern rules used elsewhere
- reject `node_id` on literal path
- allow `node_id` only on glob path

Use explicit error messages such as:
- `expected_mutations only supports project scope: <nodeId>`
- `expected_mutations node_id is only allowed for glob paths: <nodeId>`

- [ ] **Step 4: Mirror the same rules in frontend validation**

Update `frontend/src/utils/flowValidator.js` so authoring UI catches the same invalid combinations before submit/export.

- [ ] **Step 5: Re-run validator tests**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.flow.FlowValidatorTest"`

Expected: PASS

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java backend/src/test/java/ru/hgd/sdlc/flow/FlowValidatorTest.java frontend/src/utils/flowValidator.js
git commit -m "feat(flow): validate project-only expected mutations"
```

## Task 3: Introduce Multi-File Mutation Snapshot Resolution

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java`

- [ ] **Step 1: Add runtime tests for mutation candidate resolution**

Write tests that prove:
- literal path snapshots one file
- glob + `node_id` resolves candidates through produced-artifact DB records
- glob without `node_id` resolves candidates via filesystem glob

Also cover `empty match set` and `changed_any` success when one of several files changes.

- [ ] **Step 2: Run the new runtime test class and verify failure**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ExpectedMutationsGlobValidationTest"`

Expected: FAIL because `snapshotMutations()` only stores `Map<path, checksum>`.

- [ ] **Step 3: Add a reusable mutation-candidate resolver**

In `ArtifactPathResolver`, add helper methods that return `List<Path>` for project-scope mutation requirements:
- literal path -> singleton list
- glob + `node_id` -> DB-backed candidate list
- glob without `node_id` -> filesystem candidate list

Do not reuse the scalar `artifact_ref` semantics that fail on multiple matches; mutation validation needs candidate sets, not a single path.

- [ ] **Step 4: Replace flat mutation snapshots with structured before-state**

Refactor `ArtifactMaterializer.snapshotMutations(...)` from:

```java
Map<String, String>
```

to a structure equivalent to:

```java
Map<String, Map<String, String>>
```

where outer key is the declared mutation locator and inner map is `absPath -> beforeChecksum`.

Keep the snapshot in memory for the current attempt only.

- [ ] **Step 5: Propagate the new before-snapshot structure through runtime services**

Update `NodeExecutionSupportService`, `AiNodeExecutionService`, and `CommandNodeExecutionService` method signatures and call sites so validation receives the structured mutation snapshot.

- [ ] **Step 6: Re-run the new runtime tests**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ExpectedMutationsGlobValidationTest"`

Expected: PASS for candidate resolution and before-snapshot creation.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactPathResolver.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/CommandNodeExecutionService.java backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java
git commit -m "feat(runtime): resolve glob expected mutation candidates"
```

## Task 4: Implement `changed_any` Validation Semantics

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/AuditTxService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java`

- [ ] **Step 1: Add failing validation tests for post-execution behavior**

Cover:
- literal file changed -> success
- literal file unchanged -> fail when `fail_on_missing_expected_mutation=true`
- glob candidates with one changed file -> success
- glob candidates with no changed files -> fail/warn according to flow flag
- glob without `node_id` where a new matching file appears after execution -> success

- [ ] **Step 2: Run the focused runtime validation tests**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ExpectedMutationsGlobValidationTest" --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest"`

Expected: FAIL because validation currently assumes one resolved path per mutation.

- [ ] **Step 3: Implement multi-candidate post-validation**

Update `ArtifactMaterializer.validateNodeOutputs(...)` so for each expected mutation:
- literal path compares one before/after checksum
- glob + `node_id` re-resolves candidate set from DB-backed produced artifacts and compares with before snapshot
- glob without `node_id` re-globs filesystem after execution, unions before/after path sets, and succeeds if any candidate changed, appeared, or disappeared

Use `changed_any` semantics for all glob-based mutations.

- [ ] **Step 4: Record mutation artifact versions with actual checksum**

When mutation is detected, call `recordArtifactVersion(...)` with the post-change checksum instead of `null`. For glob mutations, record one mutation artifact version per changed file.

- [ ] **Step 5: Add audit warnings for expensive filesystem glob mode**

Append a runtime audit event or ignored-validation payload containing:
- `pattern`
- `node_id`
- `resolution_mode`
- `matched_count_before`
- `matched_count_after`
- `changed_count`

Do not fail only because candidate set is large.

- [ ] **Step 6: Re-run focused runtime tests**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ExpectedMutationsGlobValidationTest" --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest"`

Expected: PASS

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/ArtifactMaterializer.java backend/src/main/java/ru/hgd/sdlc/application/execution/AuditTxService.java backend/src/test/java/ru/hgd/sdlc/runtime/ExpectedMutationsGlobValidationTest.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java
git commit -m "feat(runtime): validate glob expected mutations"
```

## Task 5: Update Flow Editor Authoring Support

**Files:**
- Modify: `frontend/src/components/flow/NodeEditPanel.jsx`
- Modify: `frontend/src/hooks/useFlowEditor.js`
- Modify: `frontend/src/utils/flowSerializer.js`
- Modify: `frontend/src/utils/errorMessages.js`

- [ ] **Step 1: Add UI support for `node_id` on expected mutations**

Expose an optional `node_id` input in the expected-mutation editor row, near `scope`, `path`, and `required`.

- [ ] **Step 2: Ensure serializer and parser preserve `node_id`**

Update flow parsing/export so YAML containing:

```yaml
expected_mutations:
  - scope: project
    path: "openspec/changes/*/tasks.md"
    node_id: ai-propose
    required: true
```

round-trips unchanged.

- [ ] **Step 3: Add frontend validation messages**

Add user-facing error messages for:
- unsupported `run` scope
- `node_id` on literal path
- invalid empty `path`

- [ ] **Step 4: Build the frontend**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/frontend && npm run build`

Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/flow/NodeEditPanel.jsx frontend/src/hooks/useFlowEditor.js frontend/src/utils/flowSerializer.js frontend/src/utils/errorMessages.js
git commit -m "feat(frontend): support node_id on expected mutations"
```

## Task 6: Update Specifications and Design Notes

**Files:**
- Modify: `docs/spec/execution/node_validation/spec.md`
- Modify: `docs/spec/execution/node_validation/design.md`
- Modify: `docs/spec/execution/artifacts/spec.md`
- Modify: `docs/spec/execution/artifacts/design.md`

- [ ] **Step 1: Update node validation spec**

Document:
- `scope: project` only
- literal vs glob semantics
- `changed_any` semantics for globs
- `node_id` DB-backed resolution for mutation globs
- empty-match behavior

- [ ] **Step 2: Update design docs**

Document the concrete runtime path:
- `snapshotMutations()` now captures candidate sets
- `ArtifactPathResolver` provides mutation candidate resolution
- runtime keeps baseline in memory for the current attempt
- mutation artifact versions now persist post-change checksum

- [ ] **Step 3: Review for consistency**

Check that `docs/spec/execution/artifacts/spec.md` and `docs/spec/execution/node_validation/spec.md` do not contradict each other on:
- DB vs filesystem glob resolution
- broad glob warnings
- mutation success criteria

- [ ] **Step 4: Commit**

```bash
git add docs/spec/execution/node_validation/spec.md docs/spec/execution/node_validation/design.md docs/spec/execution/artifacts/spec.md docs/spec/execution/artifacts/design.md
git commit -m "docs: define glob expected mutation semantics"
```

## Task 7: Full Verification

**Files:**
- Verify only

- [ ] **Step 1: Run backend validator and runtime tests**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.flow.FlowValidatorTest" --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest" --tests "ru.hgd.sdlc.runtime.ExpectedMutationsGlobValidationTest" --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest"
```

Expected: PASS

- [ ] **Step 2: Run full backend suite if focused tests pass**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test`

Expected: PASS

- [ ] **Step 3: Run frontend build**

Run: `cd /Users/nick/IdeaProjects/human-guided-development/frontend && npm run build`

Expected: PASS

- [ ] **Step 4: Prepare final integration examples**

Verify at least these YAML contracts work end-to-end:

```yaml
expected_mutations:
  - scope: project
    path: backend/src/main/java/ru/hgd/sdlc/Foo.java
    required: true
```

```yaml
expected_mutations:
  - scope: project
    path: "openspec/changes/*/tasks.md"
    node_id: ai-propose
    required: true
```

```yaml
expected_mutations:
  - scope: project
    path: "backend/src/main/java/**/*.java"
    required: true
```

- [ ] **Step 5: Commit final verification updates if needed**

```bash
git add backend frontend docs
git commit -m "test(runtime): verify expected mutations glob support"
```

## Risks

- The current `PathRequirement` type is shared across produced artifacts, execution context, and expected mutations; adding `node_id` must not accidentally broaden unrelated contracts.
- `ArtifactPathResolver` currently has scalar artifact-ref semantics for ambiguous glob matches. Mutation validation must deliberately use candidate-set semantics instead of reusing the scalar failure path.
- Filesystem glob without `node_id` can become expensive on very large repositories. The implementation should emit audit/warning telemetry, not introduce hidden fail-fast thresholds.
- Recording one `ArtifactKind.MUTATION` per changed file may affect artifact-key uniqueness. If `artifactKeyForPath(...)` is too lossy for glob cases, introduce a stable per-file artifact key derived from the concrete matched path.

## Acceptance Criteria

- `expected_mutations` rejects `scope: run` during flow validation.
- Literal project-scope mutations still behave as before.
- Glob project-scope mutations succeed when at least one matched file changes.
- Glob project-scope mutations with `node_id` use DB-backed candidate resolution from produced artifacts of the referenced node.
- Glob project-scope mutations without `node_id` use filesystem-backed candidate resolution rooted at project root.
- No hard cap causes flows to start failing only because the repository grew.
- Mutation artifact versions persist post-change checksum values.
