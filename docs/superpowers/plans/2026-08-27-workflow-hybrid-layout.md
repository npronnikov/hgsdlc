# Workflow Hybrid ELK Layout Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make large workflow graphs read top-to-bottom by letting ELK place only normal forward topology and routing lateral/local/global feedback edges deterministically after layout.

**Architecture:** Extract business transitions into a pure semantic graph, derive stable ranks without feedback, and pass only forward layout edges to the existing ELK adapter. After ELK returns node positions, a pure routing layer calculates side/lane/point geometry for lateral and feedback edges; `FlowEdge` renders that geometry without graph-wide analysis.

**Tech Stack:** React 18, TypeScript, React Flow 11, ELK.js 0.12, Vitest 2, Vite 5

**Spec:** `docs/superpowers/specs/2026-08-27-workflow-hybrid-layout-design.md`

## Global Constraints

- Preserve the current dirty/staged frontend worktree. Do not reset, unstage, or overwrite existing user changes.
- `TB`/ELK `DOWN` is the default and full-workflow target; optional `LR` compatibility remains.
- Feedback edges never participate in ranks, ELK node placement, or the ELK layout signature.
- Business semantics and geometric routing kinds are separate types.
- Existing six fixed handles, Easy Connect overlays, colors, dash patterns, markers, labels, selection highlighting, and editor interactions remain intact.
- No handle is created per edge.
- Routing functions are pure and tested independently from React.
- No full ELK or graph-wide routing calculation runs on mouse move, status polling, or edge selection.
- All ties use stable node order, edge order, node ID, and edge ID; randomness is forbidden.
- Do not commit overlapping pre-existing frontend changes unless the user explicitly asks. Commit commands below are handoff suggestions; during this dirty-worktree execution, verify and leave code changes uncommitted.

---

## File Map

### New graph model modules

- Create `frontend/src/domains/runtime/lib/workflow-layout/types.ts`: shared semantic, rank, classification, geometry, bounds, and routing configuration types.
- Create `frontend/src/domains/runtime/lib/workflow-layout/semanticEdges.ts`: deterministic transition extraction and explicit/known semantic normalization.
- Create `frontend/src/domains/runtime/lib/workflow-layout/calculateRanks.ts`: prioritized acyclic forward graph and longest-path ranks.
- Create `frontend/src/domains/runtime/lib/workflow-layout/classifyEdges.ts`: final `LayoutEdgeKind` and `RoutingKind` classification.
- Create `frontend/src/domains/runtime/lib/workflow-layout/geometry.ts`: node bounds, points, orthogonal segments, intersection, and path formatting helpers.
- Create `frontend/src/domains/runtime/lib/workflow-layout/allocateLanes.ts`: reusable interval lane allocation.
- Create `frontend/src/domains/runtime/lib/workflow-layout/feedbackRouting.ts`: LEFT/RIGHT cost, lateral/local/global routes, obstacle checks, labels, and promotion.
- Create `frontend/src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.ts`: graph-wide routing orchestration and React Flow edge assembly.
- Create `frontend/src/domains/runtime/lib/workflow-layout/index.ts`: public exports used by the existing runtime lib facade.

### Existing modules to adapt

- Modify `frontend/src/domains/runtime/lib/types.ts`: expose routed edge data without changing existing visual fields.
- Modify `frontend/src/domains/runtime/lib/flowSerializer.ts`: delegate edge graph construction while retaining YAML serialization/parsing.
- Modify `frontend/src/domains/runtime/lib/flowElkLayout.ts`: classify first, filter ELK edges, use orthogonal DOWN layout, preserve ranks, and route all final edges after layout.
- Modify `frontend/src/domains/runtime/lib/index.ts`: export new pure graph/layout APIs.
- Modify `frontend/src/domains/runtime/flow-graph/edgeRouting.ts`: keep existing fallbacks and share point/path geometry where useful.
- Modify `frontend/src/domains/runtime/flow-graph/FlowEdge.tsx`: render supplied routed points and label position before using existing fallbacks.
- Modify `frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.ts`: use layout-only signature and memoized post-layout routing.
- Modify `frontend/src/domains/runtime/flow-graph/LiveGraph.tsx`: use layout-only signature, preserve status-only suppression, and default to TB.
- Modify `frontend/src/domains/runtime/flow-graph/FlowDirectionToggle.tsx` only if copy/default behavior needs clarification; keep LR functional.

### Tests and fixtures

- Create `frontend/src/domains/runtime/lib/workflow-layout/semanticEdges.test.ts`.
- Create `frontend/src/domains/runtime/lib/workflow-layout/calculateRanks.test.ts`.
- Create `frontend/src/domains/runtime/lib/workflow-layout/classifyEdges.test.ts`.
- Create `frontend/src/domains/runtime/lib/workflow-layout/feedbackRouting.test.ts`.
- Create `frontend/src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.test.ts` with the 15+ node mixed fixture.
- Modify `frontend/src/domains/runtime/lib/flowElkLayout.test.ts`.
- Modify `frontend/src/domains/runtime/flow-graph/FlowEdge.test.tsx`.
- Modify `frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.test.tsx`.
- Modify `frontend/src/domains/runtime/flow-graph/LiveGraph.test.tsx`.
- Create `frontend/src/domains/runtime/lib/workflow-layout/largeWorkflow.test.ts` for the repository full-process YAML.

---

### Task 1: Introduce the semantic workflow graph

**Files:**
- Create: `frontend/src/domains/runtime/lib/workflow-layout/types.ts`
- Create: `frontend/src/domains/runtime/lib/workflow-layout/semanticEdges.ts`
- Create: `frontend/src/domains/runtime/lib/workflow-layout/semanticEdges.test.ts`
- Modify: `frontend/src/domains/runtime/lib/types.ts`
- Create: `frontend/src/domains/runtime/lib/workflow-layout/index.ts`
- Modify: `frontend/src/domains/runtime/lib/index.ts`

**Interfaces:**
- Consumes: `FlowGraphNode`, existing transition fields, and stable node array order.
- Produces:

```ts
export type TransitionSemantic = string;
export type LayoutEdgeKind = 'forward' | 'feedback' | 'secondary';
export type RoutingKind = 'forward' | 'lateral' | 'feedback-local' | 'feedback-global';
export type FeedbackSide = 'left' | 'right';

export interface Point {
  x: number;
  y: number;
}

export interface RoutedEdgeGeometry {
  points: Point[];
  labelPosition?: Point;
  side?: FeedbackSide;
  lane?: number;
}

export interface TransitionMetadata {
  semantic?: string;
  layoutKind?: LayoutEdgeKind;
}

export interface SemanticEdge {
  id: string;
  source: string;
  target: string;
  label: string;
  semantic: TransitionSemantic;
  visualRouteType: 'main' | 'outcome' | 'rework' | 'custom';
  sourceOrder: number;
  edgeOrder: number;
  explicitLayoutKind?: LayoutEdgeKind;
}

export function extractSemanticEdges(nodes: FlowGraphNode[]): SemanticEdge[];
export function normalizeTransitionSemantic(label: string): TransitionSemantic;
```

- [ ] **Step 1: Write failing extraction tests**

Cover every existing transition field, deterministic edge IDs/order, custom `on_proceed`/`on_inline`, and metadata priority:

```ts
it('extracts business semantics without choosing handles or geometry', () => {
  const edges = extractSemanticEdges(buildSemanticFixture());
  expect(edges.map(({ id, semantic, visualRouteType }) => ({ id, semantic, visualRouteType }))).toEqual([
    { id: 'start-gate-on_success', semantic: 'success', visualRouteType: 'main' },
    { id: 'gate-next-on_approve', semantic: 'approve', visualRouteType: 'main' },
    { id: 'gate-start-on_rework', semantic: 'rework', visualRouteType: 'rework' },
    { id: 'next-inline-on_inline', semantic: 'inline', visualRouteType: 'custom' },
  ]);
  expect(edges.every((edge) => !('sourceHandle' in edge))).toBe(true);
});
```

- [ ] **Step 2: Run the focused test and verify RED**

Run:

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/workflow-layout/semanticEdges.test.ts
```

Expected: failure because `extractSemanticEdges` and the new types do not exist.

- [ ] **Step 3: Add the shared types and minimal deterministic extractor**

Implement transition extraction in this stable order per node:

```ts
const FIXED_TRANSITIONS = [
  ['on_success', 'onSuccess', 'main'],
  ['on_failure', 'onFailure', 'outcome'],
  ['on_submit', 'onSubmit', 'main'],
  ['on_approve', 'onApprove', 'main'],
] as const;
```

Append `on_rework` and then custom handlers in their existing array order. Normalize `on_x` to semantic `x`, but retain the original label for rendering and edge ID compatibility. Read optional metadata from `node.data.transitionMetadata?.[label]` without requiring it in current YAML.

- [ ] **Step 4: Extend `FlowEdgeData` safely**

Export the interface and add optional fields:

```ts
semantic?: string;
layoutKind?: LayoutEdgeKind;
routingKind?: RoutingKind;
sourceRank?: number;
targetRank?: number;
geometry?: RoutedEdgeGeometry;
feedbackSide?: FeedbackSide;
feedbackLane?: number;
```

Keep all existing fields for compatibility.

- [ ] **Step 5: Run extraction tests and typecheck**

Run:

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/workflow-layout/semanticEdges.test.ts
cd frontend && npm run typecheck
```

Expected: both pass.

- [ ] **Step 6: Record the suggested atomic commit**

Suggested commit after the dirty worktree is reconciled:

```bash
git add frontend/src/domains/runtime/lib/workflow-layout frontend/src/domains/runtime/lib/types.ts frontend/src/domains/runtime/lib/index.ts
git commit -m "refactor(flow): extract semantic workflow edges"
```

---

### Task 2: Calculate deterministic ranks without feedback

**Files:**
- Create: `frontend/src/domains/runtime/lib/workflow-layout/calculateRanks.ts`
- Create: `frontend/src/domains/runtime/lib/workflow-layout/calculateRanks.test.ts`
- Create: `frontend/src/domains/runtime/lib/workflow-layout/classifyEdges.ts`
- Create: `frontend/src/domains/runtime/lib/workflow-layout/classifyEdges.test.ts`
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/index.ts`

**Interfaces:**
- Consumes: `SemanticEdge[]`, ordered node IDs, and optional explicit layout metadata.
- Produces:

```ts
export interface RankedWorkflowGraph {
  ranks: Map<string, number>;
  edges: ClassifiedWorkflowEdge[];
  forwardEdges: ClassifiedWorkflowEdge[];
}

export interface ClassifiedWorkflowEdge extends SemanticEdge {
  layoutKind: LayoutEdgeKind;
  routingKind: RoutingKind;
  sourceRank: number;
  targetRank: number;
  rankDistance: number;
}

export function calculateWorkflowRanks(
  nodeIds: string[],
  edges: SemanticEdge[],
): Map<string, number>;

export function classifyWorkflowGraph(
  nodes: FlowGraphNode[],
  edges?: SemanticEdge[],
  localFeedbackRankThreshold?: number,
): RankedWorkflowGraph;
```

- [ ] **Step 1: Write rank tests for linear, fork/join, cycles, and deterministic input order**

Key assertions:

```ts
expectRanks(linearGraph(), { A: 0, B: 1, C: 2, D: 3 });
expectRanks(localReworkGraph(), { A: 0, B: 1, C: 2 });
expectRanks(forkJoinGraph(), { A: 0, B: 1, C: 1, D: 2 });
expect(calculateWorkflowRanks(ids, shuffledEdges)).toEqual(calculateWorkflowRanks(ids, edges));
```

Also test an `on_success` edge that closes a cycle and verify it is excluded from rank topology despite its normal progression name.

- [ ] **Step 2: Run rank tests and verify RED**

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/workflow-layout/calculateRanks.test.ts
```

Expected: missing-module failure.

- [ ] **Step 3: Implement prioritized acyclic rank topology**

Use semantic priorities:

```ts
const SEMANTIC_PRIORITY: Record<string, number> = {
  success: 0,
  submit: 0,
  approve: 0,
  proceed: 0,
  failure: 2,
  inline: 2,
  addendum: 2,
  rework: 3,
};
```

Exclude explicit feedback and `rework`. Add candidates in stable priority/order/ID order only when adding the edge does not create a path from target back to source. Calculate longest-path rank over the resulting DAG with all indegree-zero nodes at rank 0.

- [ ] **Step 4: Write final classification tests**

Assert:

```ts
expect(kind('C', 'B')).toBe('feedback-local');
expect(kind('E', 'A')).toBe('feedback-global');
expect(kind('B', 'C', sameRankFixture)).toBe('lateral');
expect(layoutKind('A', 'D', longForwardFixture)).toBe('forward');
expect(layoutKind('D', 'terminal')).toBe('forward');
```

Test explicit metadata, known semantics, rank fallback, and ID fallback in priority order.

- [ ] **Step 5: Run classification tests and verify RED**

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/workflow-layout/classifyEdges.test.ts
```

- [ ] **Step 6: Implement bounded final classification**

Classify same-rank edges as lateral and backward edges as feedback. Use the configured threshold, default 2, to choose local/global. Recalculate once if final forward edges differ from the preliminary rank topology; never loop without a bound.

- [ ] **Step 7: Run both suites and typecheck**

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/workflow-layout/calculateRanks.test.ts src/domains/runtime/lib/workflow-layout/classifyEdges.test.ts
cd frontend && npm run typecheck
```

Expected: pass.

- [ ] **Step 8: Record the suggested atomic commit**

```bash
git add frontend/src/domains/runtime/lib/workflow-layout
git commit -m "feat(flow): derive stable workflow ranks"
```

---

### Task 3: Filter ELK topology and preserve rank bands

**Files:**
- Modify: `frontend/src/domains/runtime/lib/flowElkLayout.ts`
- Modify: `frontend/src/domains/runtime/lib/flowElkLayout.test.ts`
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/types.ts`

**Interfaces:**
- Consumes: `RankedWorkflowGraph` from Task 2 and the existing fixed ELK port model.
- Produces:

```ts
export interface PreparedWorkflowLayout {
  graph: RankedWorkflowGraph;
  layoutSignature: string;
}

export function prepareWorkflowLayout(nodes: FlowGraphNode[]): PreparedWorkflowLayout;
export function buildFlowLayoutSignature(nodes: FlowGraphNode[]): string;

export async function layoutFlowGraphWithElk(
  nodes: FlowGraphNode[],
  direction: EdgeDirection,
): Promise<{ nodes: FlowGraphNode[]; edges: FlowGraphEdge[] }>;
```

- [ ] **Step 1: Replace the ELK fixture expectation with forward-only edges**

The existing `start -> review -> done`, `review -> start on_rework` test must assert:

```ts
expect(graph.edges?.map((edge) => edge.id)).toEqual([
  'start-review-on_success',
  'review-done-on_approve',
]);
expect(graph.edges?.some((edge) => edge.id.includes('on_rework'))).toBe(false);
```

Also assert `'elk.edgeRouting': 'ORTHOGONAL'` and default DOWN behavior.

- [ ] **Step 2: Add mental-map regression before implementation**

Layout a forward graph, then the same graph with one rework edge. Assert identical ELK input signatures and equal node positions:

```ts
expect(buildFlowLayoutSignature(withFeedback)).toBe(buildFlowLayoutSignature(withoutFeedback));
expect(positionMap(await layout(withFeedback))).toEqual(positionMap(await layout(withoutFeedback)));
```

- [ ] **Step 3: Run the ELK suite and verify RED**

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/flowElkLayout.test.ts
```

Expected: current graph still contains rework and lacks orthogonal routing/signature separation.

- [ ] **Step 4: Refactor `buildElkLayoutGraph` to consume classified forward edges**

Keep the public helper testable, but filter defensively:

```ts
edges: edges
  .filter((edge) => edge.data?.layoutKind === 'forward')
  .map(toElkEdge)
```

Build React Flow layout edges from classified semantics before conversion. Preserve fork and join edges.

- [ ] **Step 5: Add DOWN/ORTHOGONAL options and stable model ordering**

Keep LR mapping only when explicitly requested. Sort ELK children by existing node order and ID and edges by semantic edge order and ID. Do not sort based on Map iteration produced by ELK.

- [ ] **Step 6: Add layout-only signature**

Serialize direction-independent semantic rank data and only forward edge endpoints/labels. Exclude feedback, title, status, selection, node positions, handle annotations, and routed geometry. Include positive measured dimensions because dimension changes require layout.

- [ ] **Step 7: Preserve rank bands without invalidating ELK sections**

Attach computed rank to returned node data. For uniform 300x104 nodes, accept ELK layer Y directly. When peer node centers differ beyond 1 px, normalize their Y to the minimum stable band top and mark forward geometry for deterministic fallback routing rather than using stale ELK sections.

- [ ] **Step 8: Run ELK tests and typecheck**

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/flowElkLayout.test.ts
cd frontend && npm run typecheck
```

Expected: forward-only ELK tests, fork/join tests, direction tests, and mental-map regression pass.

- [ ] **Step 9: Record the suggested atomic commit**

```bash
git add frontend/src/domains/runtime/lib/flowElkLayout.ts frontend/src/domains/runtime/lib/flowElkLayout.test.ts frontend/src/domains/runtime/lib/workflow-layout
git commit -m "feat(flow): exclude feedback from ELK layout"
```

---

### Task 4: Add pure bounds, lanes, and feedback routing

**Files:**
- Create: `frontend/src/domains/runtime/lib/workflow-layout/geometry.ts`
- Create: `frontend/src/domains/runtime/lib/workflow-layout/allocateLanes.ts`
- Create: `frontend/src/domains/runtime/lib/workflow-layout/feedbackRouting.ts`
- Create: `frontend/src/domains/runtime/lib/workflow-layout/feedbackRouting.test.ts`
- Modify: `frontend/src/domains/runtime/flow-graph/edgeRouting.ts`

**Interfaces:**
- Consumes: classified edges, ranks, node bounds, and existing fixed handle offsets.
- Produces:

```ts
export interface NodeBounds {
  id: string;
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface GraphBounds {
  minX: number;
  minY: number;
  maxX: number;
  maxY: number;
  centerX: number;
}

export interface RoutingConfig {
  nodeClearance: number;
  edgeClearance: number;
  portClearance: number;
  localCorridorPadding: number;
  globalCorridorPadding: number;
  laneSpacing: number;
  localFeedbackRankThreshold: number;
  maxLocalLaneAttempts: number;
}

export const DEFAULT_ROUTING_CONFIG: RoutingConfig;
export function calculateGraphBounds(nodes: FlowGraphNode[]): GraphBounds;
export interface RouteInterval {
  min: number;
  max: number;
}
export interface LaneReservation extends RouteInterval {
  edgeId: string;
  lane: number;
}
export function allocateReusableLane(
  reservations: LaneReservation[],
  interval: RouteInterval,
  clearance: number,
): number;
export function routeFeedbackEdges(
  nodes: FlowGraphNode[],
  edges: ClassifiedWorkflowEdge[],
  config?: Partial<RoutingConfig>,
): Map<string, RoutedEdgeGeometry>;
```

- [ ] **Step 1: Write lane allocation tests**

Test conflicting and reusable intervals:

```ts
const reservations: LaneReservation[] = [
  { edgeId: 'existing', lane: 0, min: 0, max: 100 },
];
expect(allocateReusableLane(reservations, { min: 40, max: 120 }, 0)).toBe(1);
expect(allocateReusableLane(reservations, { min: 140, max: 220 }, 0)).toBe(0);
```

Include edge clearance at interval boundaries and stable results after input reordering.

- [ ] **Step 2: Write local/global/side routing tests**

Cover:

- `C -> B` at rank distance 1 uses `feedback-local` and stays near endpoint bounds;
- `E -> A` uses a vertical lane outside graph bounds;
- a right-branch edge prefers right and a left-branch edge prefers left;
- overlapping global intervals use different lane coordinates;
- non-overlapping intervals reuse one lane;
- a blocking node forces next lane, opposite side, or global promotion;
- no final orthogonal segment crosses a node rectangle expanded by clearance.

- [ ] **Step 3: Run routing tests and verify RED**

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/workflow-layout/feedbackRouting.test.ts
```

- [ ] **Step 4: Implement geometry primitives**

Provide deterministic helpers:

```ts
calculateGraphBounds(nodes)
getNodeBounds(node)
expandBounds(rect, clearance)
segmentIntersectsRect(start, end, rect)
routeIntersectsNodes(points, bounds, excludedNodeIds)
simplifyOrthogonalPoints(points)
pointsToSvgPath(points)
```

Reject diagonal segments in routing tests.

- [ ] **Step 5: Implement reusable interval lanes**

Store all reservations per side and lane, not only the last reservation. Reuse the lowest lane whose expanded intervals do not conflict. Sort reservations by `min`, `max`, stable order, and edge ID.

- [ ] **Step 6: Implement side cost**

Use named integer weights so tests can reason about priorities:

```ts
const NODE_INTERSECTION_PENALTY = 1_000_000;
const FORWARD_CROSSING_PENALTY = 10_000;
const FEEDBACK_CROSSING_PENALTY = 1_000;
const NEW_LANE_PENALTY = 250;
const BEND_PENALTY = 10;
```

Add Manhattan horizontal distance and branch-center preference. Resolve equal totals deterministically through the endpoint's outer side, then `left`, then edge ID.

- [ ] **Step 7: Implement local route attempts**

Try preferred side lanes `0..maxLocalLaneAttempts - 1`, then the opposite side. Construct source escape, corridor, and target entry points. Validate nodes and existing primary lane reservations. Promote to global when every local candidate fails.

- [ ] **Step 8: Implement global routes**

Place the primary lane outside `minX`/`maxX`. Validate source and target horizontal access. Use the shared obstacle router from `edgeRouting.ts` for endpoint-to-corridor access when a direct horizontal segment is blocked, returning points rather than parsing SVG strings.

- [ ] **Step 9: Add deterministic feedback label candidates**

Prefer the source horizontal segment, then target entry, then longest horizontal segment. Offset by 14 px away from the route. Reject approximate label rectangles intersecting nodes, an existing label reservation, or the final 20 px arrow entry.

- [ ] **Step 10: Run routing and existing obstacle tests**

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/workflow-layout/feedbackRouting.test.ts src/domains/runtime/flow-graph/edgeRouting.test.ts
cd frontend && npm run typecheck
```

Expected: all pass.

- [ ] **Step 11: Record the suggested atomic commit**

```bash
git add frontend/src/domains/runtime/lib/workflow-layout frontend/src/domains/runtime/flow-graph/edgeRouting.ts frontend/src/domains/runtime/flow-graph/edgeRouting.test.ts
git commit -m "feat(flow): route feedback through reusable corridors"
```

---

### Task 5: Assemble all React Flow edges outside rendering

**Files:**
- Create: `frontend/src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.ts`
- Create: `frontend/src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.test.ts`
- Modify: `frontend/src/domains/runtime/lib/flowSerializer.ts`
- Modify: `frontend/src/domains/runtime/lib/workflow-layout/index.ts`
- Modify: `frontend/src/domains/runtime/lib/index.ts`

**Interfaces:**
- Consumes: classified workflow graph, final node positions, optional ELK forward sections, routing config.
- Produces:

```ts
export interface RoutedWorkflowGraph {
  nodes: FlowGraphNode[];
  edges: FlowGraphEdge[];
  ranks: Map<string, number>;
  layoutSignature: string;
  routingSignature: string;
}

export function routeWorkflowGraph(
  nodes: FlowGraphNode[],
  options?: { config?: Partial<RoutingConfig> },
): RoutedWorkflowGraph;

export function buildWorkflowRoutingSignature(
  nodes: FlowGraphNode[],
  classifiedEdges: ClassifiedWorkflowEdge[],
): string;
```

- [ ] **Step 1: Write the 15+ node mixed fixture test**

The fixture must contain:

- start and terminal nodes;
- a fork into two parallel branches;
- a join;
- human input and approval gates;
- at least five rework edges;
- local and global feedback;
- one failure/secondary transition;
- one same-rank lateral transition.

Assert edge count/labels are preserved, forward edges use main handles, feedback uses same-side handles, lateral is not feedback, both sides are used, conflicting lanes differ, and no feedback segment enters a node.

- [ ] **Step 2: Add deterministic and feedback-only signature tests**

```ts
expect(routeWorkflowGraph(nodes)).toEqual(routeWorkflowGraph(clone(nodes)));
expect(layoutSignature(withFeedback)).toBe(layoutSignature(withoutFeedback));
expect(routingSignature(withFeedback)).not.toBe(routingSignature(withoutFeedback));
```

- [ ] **Step 3: Run graph assembly test and verify RED**

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.test.ts
```

- [ ] **Step 4: Implement handle assignment after classification**

- Forward: `main-source -> main-target`.
- Left feedback: `rework-source -> rework-target`.
- Right feedback: `loop-source -> loop-target`.
- Lateral: choose the facing stable side pair based on target X and obstacle cost.

Attach existing marker/className by `visualRouteType` without changing style constants.

- [ ] **Step 5: Implement forward geometry mapping and fallback**

Use ELK orthogonal sections when endpoints still match final rank-band positions. Otherwise use the existing point-based obstacle fallback. Never route a forward edge through the global feedback corridor merely because it spans multiple ranks.

- [ ] **Step 6: Delegate `buildEdges` to the new graph assembler**

Keep the existing exported `buildEdges(nodes)` API for editor callers and serializer tests. Remove position-derived rank, side selection, and lane mutation from `flowSerializer.ts`. Preserve serialization helpers and `annotateNodeHandleRouteTypes`.

- [ ] **Step 7: Run mixed fixture, serializer, and type tests**

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.test.ts src/domains/runtime/lib/flowSerializer.test.ts
cd frontend && npm run typecheck
```

Expected: pass with all existing labels and styles preserved.

- [ ] **Step 8: Record the suggested atomic commit**

```bash
git add frontend/src/domains/runtime/lib/workflow-layout frontend/src/domains/runtime/lib/flowSerializer.ts frontend/src/domains/runtime/lib/flowSerializer.test.ts frontend/src/domains/runtime/lib/index.ts
git commit -m "refactor(flow): assemble routed edges after layout"
```

---

### Task 6: Make `FlowEdge` a geometry renderer

**Files:**
- Modify: `frontend/src/domains/runtime/flow-graph/FlowEdge.tsx`
- Modify: `frontend/src/domains/runtime/flow-graph/FlowEdge.test.tsx`
- Modify: `frontend/src/domains/runtime/flow-graph/edgeRouting.ts`

**Interfaces:**
- Consumes: `edge.data.geometry` from Task 5.
- Produces: the existing `flowEdge` React Flow renderer with no public component API change.

The existing render-time fallback is isolated behind this internal signature:

```ts
interface ExistingEdgeGeometryArgs {
  data: FlowEdgeData;
  sourceX: number;
  sourceY: number;
  sourcePosition: Position;
  targetX: number;
  targetY: number;
  targetPosition: Position;
}

function buildExistingEdgeGeometry(
  args: ExistingEdgeGeometryArgs,
): { path: string; labelX: number; labelY: number };
```

- [ ] **Step 1: Write failing supplied-geometry rendering tests**

Render a feedback edge with:

```ts
geometry: {
  points: [
    { x: 300, y: 400 },
    { x: 700, y: 400 },
    { x: 700, y: 100 },
    { x: 300, y: 100 },
  ],
  labelPosition: { x: 470, y: 386 },
  side: 'right',
  lane: 1,
}
```

Assert the `BaseEdge` path uses exactly these points and the label transform uses `470,386`, not the long vertical midpoint.

- [ ] **Step 2: Add fallback preservation tests**

Render an edge without geometry and assert the existing node-avoiding/smooth-step fallback still runs. Keep rework marker isolation, tooltip, selected-edge class, and existing style tests.

- [ ] **Step 3: Run `FlowEdge` tests and verify RED**

```bash
cd frontend && npm test -- --run src/domains/runtime/flow-graph/FlowEdge.test.tsx
```

- [ ] **Step 4: Prefer supplied geometry in `FlowEdge`**

Resolve geometry first:

```ts
const routedGeometry = edgeData.geometry;
const edgeGeometry = routedGeometry?.points?.length > 1
  ? {
      path: pointsToSvgPath(routedGeometry.points),
      labelX: routedGeometry.labelPosition?.x ?? routedGeometry.points[0]!.x,
      labelY: routedGeometry.labelPosition?.y ?? routedGeometry.points[0]!.y,
    }
  : buildExistingEdgeGeometry({
      data: edgeData,
      sourceX,
      sourceY,
      sourcePosition,
      targetX,
      targetY,
      targetPosition,
    });
```

Do not inspect ranks, other edges, lanes, or graph bounds in the component.

- [ ] **Step 5: Run renderer and routing tests**

```bash
cd frontend && npm test -- --run src/domains/runtime/flow-graph/FlowEdge.test.tsx src/domains/runtime/flow-graph/edgeRouting.test.ts src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.test.ts
cd frontend && npm run typecheck
```

- [ ] **Step 6: Record the suggested atomic commit**

```bash
git add frontend/src/domains/runtime/flow-graph/FlowEdge.tsx frontend/src/domains/runtime/flow-graph/FlowEdge.test.tsx frontend/src/domains/runtime/flow-graph/edgeRouting.ts frontend/src/domains/runtime/lib/workflow-layout
git commit -m "refactor(flow): render precomputed edge geometry"
```

---

### Task 7: Separate layout and routing invalidation in editor and LiveGraph

**Files:**
- Modify: `frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.ts`
- Modify: `frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.test.tsx`
- Modify: `frontend/src/domains/runtime/flow-graph/LiveGraph.tsx`
- Modify: `frontend/src/domains/runtime/flow-graph/LiveGraph.test.tsx`
- Modify: `frontend/src/domains/runtime/lib/flowElkLayout.ts`

**Interfaces:**
- Consumes: `buildFlowLayoutSignature`, `buildWorkflowRoutingSignature`, `layoutFlowGraphWithElk`, and `routeWorkflowGraph`.
- Produces: existing editor and LiveGraph public props plus stable node positions for feedback-only changes.

- [ ] **Step 1: Add editor feedback-only invalidation test**

Start with `A -> B -> C`, resolve ELK, then add `C -> A on_rework`. Assert:

```ts
expect(layoutFlowGraphWithElk).toHaveBeenCalledTimes(1);
expect(positionMap(result.current.nodes)).toEqual(beforePositions);
expect(result.current.edges.some((edge) => edge.data?.routingKind === 'feedback-global')).toBe(true);
```

- [ ] **Step 2: Add LiveGraph feedback-only and status-only tests**

Rerender with one added feedback handler and then new execution status. Feedback must update edges without another ELK request; status must update node badges without ELK or routing changes.

- [ ] **Step 3: Run controller tests and verify RED**

```bash
cd frontend && npm test -- --run src/domains/runtime/flow-editor/hooks/useFlowNodes.test.tsx src/domains/runtime/flow-graph/LiveGraph.test.tsx
```

- [ ] **Step 4: Use layout-only keys for ELK effects**

Replace the current all-transition `buildFlowStructureSignature` dependency with `buildFlowLayoutSignature`. Keep current request IDs, render-time current-key guards, pending state, last successful positions, and failure fallback.

- [ ] **Step 5: Memoize routing separately**

Route from the latest completed node positions with a memo keyed by routing signature. Ensure selected/highlighted edge mapping decorates routed edges rather than reconstructing graph geometry.

- [ ] **Step 6: Make TB the LiveGraph default**

Change `initialDirection` fallback from `LR` to `TB`. Keep explicit LR callers and the direction toggle functional. Editor already defaults to TB.

- [ ] **Step 7: Add development-only debug output**

When `import.meta.env.DEV` and URL query `flowLayoutDebug=1` are both true, emit one `console.table` per routing signature with node ranks and edge semantic/routing/side/lane data. Do not log on status polling or in production.

- [ ] **Step 8: Run controller/page tests and typecheck**

```bash
cd frontend && npm test -- --run src/domains/runtime/flow-editor/hooks/useFlowNodes.test.tsx src/domains/runtime/flow-editor/ui/FlowEditorPage.test.tsx src/domains/runtime/flow-graph/LiveGraph.test.tsx
cd frontend && npm run typecheck
```

- [ ] **Step 9: Record the suggested atomic commit**

```bash
git add frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.ts frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.test.tsx frontend/src/domains/runtime/flow-graph/LiveGraph.tsx frontend/src/domains/runtime/flow-graph/LiveGraph.test.tsx frontend/src/domains/runtime/lib/flowElkLayout.ts
git commit -m "feat(flow): preserve layout on feedback changes"
```

---

### Task 8: Validate the real large workflow and finish

**Files:**
- Create: `frontend/src/domains/runtime/lib/workflow-layout/largeWorkflow.test.ts`
- Modify as required by discovered defects: only files listed in Tasks 1-7.

**Interfaces:**
- Consumes: the public parse/layout/routing pipeline and `docs/aidlc/flows/aidlc-full-process-flow/1.0/FLOW.yaml`.
- Produces: regression evidence for the acceptance criteria.

- [ ] **Step 1: Write the real-workflow regression test**

Read the fixture with `node:fs`, parse it through `parseFlowYaml`, run TB layout/routing, and assert:

```ts
expect(nodes.length).toBeGreaterThanOrEqual(15);
expect(allFinite(nodes)).toBe(true);
expect(noNodeOverlaps(nodes)).toBe(true);
expect(elkInputHasNoFeedback()).toBe(true);
expect(allFeedbackSegmentsAvoidNodes()).toBe(true);
expect(conflictingFeedbackUsesDistinctLanes()).toBe(true);
expect(repeatedResult).toEqual(firstResult);
```

Remove all feedback handlers from a cloned parsed graph, lay it out again, and assert the forward node position map is unchanged.

- [ ] **Step 2: Run the large fixture and mixed fixture tests**

```bash
cd frontend && npm test -- --run src/domains/runtime/lib/workflow-layout/largeWorkflow.test.ts src/domains/runtime/lib/workflow-layout/routeWorkflowEdges.test.ts
```

Expected: pass. If a failure exposes a route-through-node or unstable lane, add the smallest focused failing unit test before changing production code.

- [ ] **Step 3: Run all focused flow tests**

```bash
cd frontend && npm test -- --run \
  src/domains/runtime/lib/workflow-layout \
  src/domains/runtime/lib/flowElkLayout.test.ts \
  src/domains/runtime/lib/flowSerializer.test.ts \
  src/domains/runtime/flow-graph/edgeRouting.test.ts \
  src/domains/runtime/flow-graph/FlowEdge.test.tsx \
  src/domains/runtime/flow-graph/FlowNode.test.tsx \
  src/domains/runtime/flow-editor/hooks/useFlowNodes.test.tsx \
  src/domains/runtime/flow-editor/ui/FlowEditorPage.test.tsx \
  src/domains/runtime/flow-graph/LiveGraph.test.tsx
```

Expected: zero failures.

- [ ] **Step 4: Run full frontend verification**

```bash
cd frontend && npm test
cd frontend && npm run typecheck
cd frontend && npm run build
git diff --check
```

Expected: all commands exit 0. Record any existing non-failing Vite chunk warning separately.

- [ ] **Step 5: Inspect the final dirty worktree carefully**

Use:

```bash
git status --short
git diff --stat
git diff -- frontend/src/domains/runtime/lib/workflow-layout frontend/src/domains/runtime/lib/flowElkLayout.ts frontend/src/domains/runtime/flow-graph/FlowEdge.tsx frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.ts frontend/src/domains/runtime/flow-graph/LiveGraph.tsx
```

Confirm no unrelated user files were changed, no existing staged changes were reset, and no debug output is active without the development query switch.

- [ ] **Step 6: Run verification-before-completion review**

Invoke `superpowers:verification-before-completion`, rerun the decisive commands it requires, and report exact test counts and any known limitations.

- [ ] **Step 7: Prepare the final handoff**

Report:

- changed files;
- new classification and routing pipeline;
- LEFT/RIGHT cost and lane reuse;
- ELK options;
- synthetic, mixed, and real-workflow tests;
- test/typecheck/build results;
- known limitations from the design spec;
- that existing user changes remain uncommitted unless the user requests a commit.
