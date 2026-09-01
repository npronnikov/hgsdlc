# Workflow Layout Review Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Устранить подтверждённые дефекты topology fallback, feedback geometry, label collisions, collision-loop и асинхронного применения layout без изменения визуальной семантики workflow.

**Architecture:** ELK по-прежнему располагает только forward topology. Все отображаемые edges должны получить geometry в pure layout/routing pipeline; React-компонент только привязывает forward endpoints при drag и рисует SVG. При сбое ELK текущая topology отображается через seed positions, а позиции предыдущего layout переиспользуются только для совпадающих node IDs.

**Tech Stack:** React 18, TypeScript, React Flow, ELK.js, Vitest, Testing Library.

**Spec:** Результаты критического аудита в текущем диалоге и исходные требования hybrid workflow layout.

## Global Constraints

- Не менять цвета, толщины, dashed-стили и markers.
- Не включать feedback edges в ELK topology.
- Все новые алгоритмические поведения сначала фиксируются падающим тестом.
- Не выполнять коммит или destructive git-команды в общей dirty workspace.

---

### Task 1: Current topology on ELK failure

**Files:**
- Modify: `frontend/src/domains/runtime/flow-graph/LiveGraph.tsx`
- Test: `frontend/src/domains/runtime/flow-graph/LiveGraph.test.tsx`

**Interfaces:**
- Consumes: current `seedNodes`, previous completed nodes, current layout request key.
- Produces: `mergeSeedDataIntoCompletedLayout(seedNodes, completedNodes)` that always returns current IDs and reuses positions only by matching ID.

- [ ] Add a test replacing `start/done` with `replacement-start/replacement-done`, reject the second ELK request, and assert only replacement IDs are rendered.
- [ ] Run the focused test and verify the old stale-ID expectation fails.
- [ ] Change fallback so it commits current seed topology and only preserves positions for IDs present in both snapshots.
- [ ] Run `npm test -- LiveGraph.test.tsx` and verify it passes.

### Task 2: Total pure feedback routing

**Files:**
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/feedbackRouting.ts`
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.ts`
- Test: `frontend/src/domains/runtime/lib/workflow-layout/feedbackRouting.test.ts`
- Test: `frontend/src/domains/runtime/lib/flowDocumentationWorkflowsLayout.test.ts`

**Interfaces:**
- Consumes: classified feedback edge, node bounds, lane reservations and routing configuration.
- Produces: one `RoutedEdgeGeometry` with at least two orthogonal points for every edge whose endpoints exist.

- [ ] Add a regression test using the gate-workbench node geometry and assert the rework edge has safe geometry.
- [ ] Run the focused test and verify `Map.get(edge.id)` is undefined before the fix.
- [ ] Add a deterministic emergency global lane after configured local/global attempts; reserve its actual side/lane and validate node clearance.
- [ ] Make corpus test assert geometry exists for every edge with valid endpoints.
- [ ] Run the focused routing and corpus tests.

### Task 3: Collision-aware labels

**Files:**
- Modify: `frontend/src/domains/runtime/lib/flowElkLayout.ts`
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.ts`
- Test: `frontend/src/domains/runtime/lib/flowDocumentationWorkflowsLayout.test.ts`

**Interfaces:**
- Consumes: routed points, edge label, node bounds and previously reserved label rectangles.
- Produces: deterministic `labelPosition` selected from horizontal/vertical candidates outside nodes and existing labels.

- [ ] Add a corpus assertion that each estimated label rectangle avoids every non-endpoint node.
- [ ] Run it and verify the known `on_success` collision fails.
- [ ] Centralize candidate generation and rectangle collision checks in workflow-layout geometry/label helper.
- [ ] Apply it to ELK forward and custom-routed geometries in stable edge order.
- [ ] Run focused layout tests.

### Task 4: Bounded collision and layout lifecycle

**Files:**
- Modify: `frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.ts`
- Modify: `frontend/src/domains/runtime/lib/nodeCollisions.ts`
- Test: `frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.test.tsx`
- Test: `frontend/src/domains/runtime/lib/nodeCollisions.test.ts`

**Interfaces:**
- Consumes: node position changes, editor read-only/save generation, finite collision iteration configuration.
- Produces: bounded deterministic collision resolution and layout request invalidation before a stale Promise can commit.

- [ ] Add tests for a pathological overlap capped at a finite iteration count and for a layout resolved during the edit-mode transition.
- [ ] Run focused tests and verify both fail.
- [ ] Replace `Infinity` with a named finite cap and preserve deterministic fallback positions.
- [ ] Include the layout mode/generation in the synchronous request guard.
- [ ] Invalidate cached forward geometry when node positions change.
- [ ] Run focused tests.

### Task 5: Renderer simplification and verification

**Files:**
- Modify: `frontend/src/domains/runtime/flow-graph/FlowEdge.tsx`
- Modify/Delete if unused: `frontend/src/domains/runtime/flow-graph/edgeRouting.ts`
- Test: `frontend/src/domains/runtime/flow-graph/FlowEdge.test.tsx`

**Interfaces:**
- Consumes: precomputed geometry for routed edges and React Flow endpoints for forward drag snapping.
- Produces: SVG path and label only; no graph-wide obstacle search during render.

- [ ] Add a renderer test proving supplied geometry is rendered without graph-wide routing inputs.
- [ ] Remove feedback/lateral obstacle routing from `FlowEdge`; retain a lightweight smooth-step fallback only for malformed external input.
- [ ] Remove `edgeRouting.ts` only if no production consumers remain.
- [ ] Run all frontend tests, typecheck, lint, build, audit and documented workflow geometry checks.
- [ ] Review `git diff --check` and `git status --short` without staging or committing.

### Task 6: Collision-free edge identity, self-loops and parallel routes

**Files:**
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/semanticEdges.ts`
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.ts`
- Test: `frontend/src/domains/runtime/lib/workflow-layout/semanticEdges.test.ts`
- Test: `frontend/src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.test.ts`

**Interfaces:**
- Produces: stable unique edge IDs for arbitrary valid node IDs and labels.
- Produces: external self-loop geometry and distinguishable parallel route geometry.

- [ ] Add failing regressions for `a-b -> c` versus `a -> b-c`, `A -> A`, and two labeled `A -> B` transitions.
- [ ] Run focused tests and verify duplicate IDs, edge-through-own-node, and identical paths fail.
- [ ] Encode edge identity structurally and introduce deterministic self/parallel lane offsets without changing label/style semantics.
- [ ] Run focused tests and verify every route is orthogonal, endpoint-correct and obstacle-safe.

### Task 7: Total obstacle-aware routing and coordinate reservations

**Files:**
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/allocateLanes.ts`
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/feedbackRouting.ts`
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.ts`
- Test: matching `*.test.ts` files.

**Interfaces:**
- Produces: geometry for every edge with existing endpoints.
- Reserves lanes by actual side/coordinate/interval rather than ordinal alone.

- [ ] Add failing wall-obstacle, same-absolute-X local-lane, and blocked-forward regressions.
- [ ] Verify RED: missing geometry, overlapping vertical corridors, or renderer fallback is observed.
- [ ] Add deterministic outer emergency corridors and bounded orthogonal detour candidates; compare all safe LEFT/RIGHT candidates before selection.
- [ ] Run focused and documented-workflow tests; assert no edge-through-node and no conflicting long corridor segments.

### Task 8: Strict labels and convergent collision resolution

**Files:**
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/labelRouting.ts`
- Modify: `frontend/src/domains/runtime/lib/nodeCollisions.ts`
- Test: `labelRouting` consumer tests and `nodeCollisions.test.ts`.

**Interfaces:**
- Labels are assigned only to zero-collision candidates; routes may be expanded deterministically when required.
- Collision resolver returns a deterministic collision-free result for dense finite inputs.

- [ ] Add failing seven-parallel-label, 10px endpoint-gap, 16-node dense-cluster and reordered-input regressions.
- [ ] Verify each test fails for the audited reason.
- [ ] Add deterministic candidate expansion/fallback and stable ID tie-breaking; continue collision passes with a bounded deterministic packing fallback.
- [ ] Run focused tests and corpus collision assertions.

### Task 9: Atomic save boundary and stale geometry failure handling

**Files:**
- Modify: `frontend/src/domains/runtime/flow-editor/ui/FlowEditorPage.tsx`
- Modify: `frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.ts`
- Test: `FlowEditorPage.test.tsx`
- Test: `useFlowNodes.test.tsx`

**Interfaces:**
- Toolbar Save and Ctrl/Cmd+S share one successful-save transition to read-only mode.
- A failed current ELK request cannot reuse forward geometry invalidated by current topology.

- [ ] Add failing hotkey-save and successful-layout/add-blocker/current-layout-failure regressions.
- [ ] Verify RED: editor remains editable and cached route crosses the new blocker.
- [ ] Centralize save completion and clear cached geometry on accepted layout failure before rebuilding edges.
- [ ] Run focused page/hook tests.

### Task 10: Adversarial corpus and release verification

**Files:**
- Modify tests only where a discovered invariant lacks permanent coverage.

- [ ] Run all frontend tests, typecheck, lint and production build.
- [ ] Re-run documented workflow checks for endpoint matching, orthogonality, node/label collision and long coincident feedback segments.
- [ ] Run `npm audit --omit=dev`, `git diff HEAD --check` and inspect the staged/unstaged status without modifying the index.
- [ ] Perform final independent read-only code review and fix any remaining Important findings.
