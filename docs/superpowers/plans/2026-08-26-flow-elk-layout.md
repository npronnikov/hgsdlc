# Flow ELK Layout Migration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace every frontend Dagre flow layout with one shared, port-aware ELK layout for the editor and all LiveGraph/debug consumers.

**Architecture:** YAML/snapshot conversion remains synchronous and produces deterministic seed nodes. A shared asynchronous ELK adapter performs layered layout with fixed ordered ports, while editor and LiveGraph controllers guard against stale promises and trigger layout only when graph structure or direction changes.

**Tech Stack:** React 18, TypeScript, React Flow 11, `elkjs`, Vitest, Vite

**Spec:** `docs/superpowers/specs/2026-08-26-flow-elk-layout-design.md`

## Global Constraints

- ELK is the only automatic flow layout engine; no Dagre fallback remains.
- LR maps to ELK `RIGHT`; TB maps to ELK `DOWN`.
- Fixed handles are ordered ELK ports; Easy Connect overlay handles are excluded.
- Default node dimensions are exactly 300 by 104 px when measured dimensions are unavailable.
- Structural changes trigger layout; text/status/selection/position-only changes do not.
- Existing Easy Connect, hidden empty handles, drag marker, collision resolution, edge routing, and read-only behavior must remain intact.
- The user explicitly prohibited TDD. Implement production code first, then add regression tests.
- Preserve the current dirty/staged worktree. Do not reset, unstage, or commit overlapping frontend files.

---

## File Map

- Create `frontend/src/domains/runtime/lib/flowElkLayout.ts`: ELK graph conversion, port mapping, structure signature, stabilization, and async layout API.
- Create `frontend/src/domains/runtime/lib/flowElkLayout.test.ts`: post-implementation engine and port regression tests.
- Modify `frontend/src/domains/runtime/lib/flowSerializer.ts`: remove Dagre layout and return deterministic seed nodes from YAML parsing.
- Modify `frontend/src/domains/runtime/lib/flowLayout.ts`: convert snapshots to seed nodes without Dagre.
- Modify `frontend/src/domains/runtime/lib/index.ts`: export the new ELK and seed-graph APIs; remove obsolete Dagre relayout export.
- Modify `frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.ts`: run/cancel editor ELK requests and expose layout state.
- Modify `frontend/src/domains/runtime/flow-editor/hooks/useFlowEditor.ts`: forward layout state to the page.
- Modify `frontend/src/domains/runtime/flow-editor/ui/FlowEditorPage.tsx`: hide unlaid first-load nodes and fit after completed ELK revisions.
- Modify `frontend/src/domains/runtime/flow-graph/LiveGraph.tsx`: asynchronously lay out snapshots and suppress status-only recalculation.
- Modify existing flow serializer/editor/LiveGraph tests after implementation.
- Modify `frontend/package.json` and `frontend/package-lock.json`: add `elkjs`, remove `dagre` and `@types/dagre`.
- Modify `frontend/src/shared/i18n/locales/en.json` and `ru.json`: add one non-blocking editor layout error message.

---

### Task 1: Install ELK and implement the shared port-aware engine

**Files:**
- Modify: `frontend/package.json`
- Modify: `frontend/package-lock.json`
- Create: `frontend/src/domains/runtime/lib/flowElkLayout.ts`
- Modify: `frontend/src/domains/runtime/lib/index.ts`

**Interfaces:**
- Consumes: `FlowGraphNode`, `FlowGraphEdge`, `EdgeDirection`, `buildEdges`, and `annotateNodeHandleRouteTypes`.
- Produces:

```ts
export function buildFlowStructureSignature(nodes: FlowGraphNode[]): string;
export function buildElkLayoutGraph(
  nodes: FlowGraphNode[],
  edges: FlowGraphEdge[],
  direction: EdgeDirection,
): ElkNode;
export async function layoutFlowGraphWithElk(
  nodes: FlowGraphNode[],
  direction: EdgeDirection,
): Promise<{ nodes: FlowGraphNode[]; edges: FlowGraphEdge[] }>;
```

- [ ] **Step 1: Add the ELK dependency**

Run from `frontend`:

```bash
npm install elkjs
```

Confirm `package.json` contains `elkjs` under `dependencies`. Keep Dagre temporarily so the existing production imports continue compiling until Task 2 removes them.

- [ ] **Step 2: Create the ELK adapter constants and port model**

Implement these exact fixed handles and dimensions in `flowElkLayout.ts`:

```ts
const DEFAULT_NODE_WIDTH = 300;
const DEFAULT_NODE_HEIGHT = 104;
const MAX_STABILIZATION_PASSES = 3;

type FixedHandleId =
  | 'main-target'
  | 'main-source'
  | 'rework-target'
  | 'rework-source'
  | 'loop-target'
  | 'loop-source';

const PORTS_BY_DIRECTION: Record<EdgeDirection, Array<{
  handleId: FixedHandleId;
  side: 'NORTH' | 'SOUTH' | 'EAST' | 'WEST';
}>> = {
  LR: [
    { handleId: 'main-target', side: 'WEST' },
    { handleId: 'main-source', side: 'EAST' },
    { handleId: 'loop-target', side: 'NORTH' },
    { handleId: 'loop-source', side: 'NORTH' },
    { handleId: 'rework-target', side: 'SOUTH' },
    { handleId: 'rework-source', side: 'SOUTH' },
  ],
  TB: [
    { handleId: 'main-target', side: 'NORTH' },
    { handleId: 'main-source', side: 'SOUTH' },
    { handleId: 'rework-target', side: 'WEST' },
    { handleId: 'rework-source', side: 'WEST' },
    { handleId: 'loop-target', side: 'EAST' },
    { handleId: 'loop-source', side: 'EAST' },
  ],
};

const elkPortId = (nodeId: string, handleId: FixedHandleId): string =>
  `${nodeId}::${handleId}`;
```

Do not add `easy-connect-source` or `easy-connect-target`.

- [ ] **Step 3: Implement the structure signature**

Build a stable JSON signature from sorted nodes and only layout-relevant transition fields:

```ts
{
  id,
  onSuccess,
  onFailure,
  onSubmit,
  onApprove,
  onRework: { transition },
  customHandlers: [{ name, transition }],
}
```

Sort nodes by `id` and custom handlers by `name` plus `transition`. Exclude position, title, description, instruction, status, selection, dimensions, and handle annotations.

- [ ] **Step 4: Implement ELK graph conversion**

Use the bundled browser build and ELK graph types exposed by the installed package. Construct a root with:

```ts
layoutOptions: {
  'elk.algorithm': 'layered',
  'elk.direction': direction === 'LR' ? 'RIGHT' : 'DOWN',
  'elk.spacing.nodeNode': '80',
  'elk.layered.spacing.nodeNodeBetweenLayers': '140',
  'elk.layered.spacing.edgeNodeBetweenLayers': '80',
  'elk.layered.nodePlacement.strategy': 'SIMPLE',
}
```

Each child must use positive `node.width`/`node.height`, falling back to 300/104, declare all six ordered ports with `org.eclipse.elk.port.side`, and set:

```ts
layoutOptions: {
  'org.eclipse.elk.portConstraints': 'FIXED_ORDER',
}
```

Map every React Flow edge to its unique port endpoints:

```ts
sources: [elkPortId(edge.source, edge.sourceHandle as FixedHandleId)],
targets: [elkPortId(edge.target, edge.targetHandle as FixedHandleId)],
```

Fall back to `main-source`/`main-target` only when an edge lacks a fixed handle.

- [ ] **Step 5: Implement asynchronous layout and bounded stabilization**

For each pass:

1. Build edges from the current node positions.
2. Build and await the ELK graph.
3. Copy ELK child `x`/`y` to nodes without mutating inputs.
4. Rebuild edges and compare a sorted signature of `edge.id`, `sourceHandle`, and `targetHandle`.
5. Stop when signatures match; otherwise repeat, up to three passes.

Return final `buildEdges` output and `annotateNodeHandleRouteTypes` nodes. Empty input returns `{ nodes: [], edges: [] }` without calling ELK.

- [ ] **Step 6: Export the new APIs and run a compiler probe**

Export the three functions from `lib/index.ts`. Run:

```bash
npm run typecheck
```

Expected: exit 0. Fix ELK import/type errors now; do not add tests yet.

---

### Task 2: Remove synchronous Dagre layout and expose seed conversion

**Files:**
- Modify: `frontend/src/domains/runtime/lib/flowSerializer.ts`
- Modify: `frontend/src/domains/runtime/lib/flowLayout.ts`
- Modify: `frontend/src/domains/runtime/lib/index.ts`

**Interfaces:**
- Consumes: existing YAML parsing and `toNodeData` conversion.
- Produces:

```ts
export function buildFlowGraphSeed(
  flowSnapshot: FlowSnapshot | null | undefined,
  direction?: EdgeDirection,
): FlowGraphNode[];
```

- [ ] **Step 1: Remove Dagre from YAML parsing**

Delete the Dagre import, `layoutEditorNodes`, and `relayoutEditorNodes`. Change the internal YAML `layoutNodes` helper into a seed-node converter that assigns deterministic positions only:

```ts
position: direction === 'LR'
  ? { x: index * 360, y: 0 }
  : { x: 0, y: index * 164 }
```

Keep `edgeDirection` in node data. Keep `parseFlowYaml` and `parseFlowYamlWithMeta` synchronous and preserve their error contracts.

- [ ] **Step 2: Replace snapshot Dagre layout with seed conversion**

In `flowLayout.ts`, remove Dagre and all layout calls. Implement `buildFlowGraphSeed` using `toNodeData` and the same deterministic LR/TB seed spacing as YAML parsing.

Do not build or annotate edges in this function; the ELK engine owns final layout and edges.

- [ ] **Step 3: Remove Dagre packages**

After both production imports are gone, run from `frontend`:

```bash
npm uninstall dagre @types/dagre
```

Confirm the packages are absent from `package.json` and the lockfile.

- [ ] **Step 4: Update exports and remove obsolete APIs**

Export `buildFlowGraphSeed`. Remove `buildFlowLayout` and `relayoutEditorNodes` exports. Use `rg` to prove Dagre is gone from source:

```bash
rg -n "dagre|relayoutEditorNodes|buildFlowLayout" src
```

Expected at this checkpoint: only tests and LiveGraph/editor callers scheduled for later tasks may appear; no production implementation should import Dagre.

- [ ] **Step 5: Run typecheck and record expected caller failures**

Run `npm run typecheck`. The only remaining failures should identify Task 3/4 caller migrations, not the seed converters themselves.

---

### Task 3: Add the editor ELK layout controller

**Files:**
- Modify: `frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.ts`
- Modify: `frontend/src/domains/runtime/flow-editor/hooks/useFlowEditor.ts`
- Modify: `frontend/src/domains/runtime/flow-editor/ui/FlowEditorPage.tsx`
- Modify: `frontend/src/shared/i18n/locales/en.json`
- Modify: `frontend/src/shared/i18n/locales/ru.json`

**Interfaces:**
- Consumes: `buildFlowStructureSignature` and `layoutFlowGraphWithElk`.
- Extends `UseFlowNodesResult` and `UseFlowEditorResult` with:

```ts
layoutPending: boolean;
layoutRevision: number;
hasLayoutForCurrentNodes: boolean;
```

- [ ] **Step 1: Remove direction snapshots and add request state**

Delete `layoutSnapshotsRef` and the synchronous direction-layout effect. Add:

```ts
const layoutRequestRef = useRef(0);
const [layoutPending, setLayoutPending] = useState(false);
const [layoutRevision, setLayoutRevision] = useState(0);
const [lastLayoutNodeIds, setLastLayoutNodeIds] = useState('');
const nodeIds = useMemo(
  () => nodes.map((node) => node.id).sort().join('\u0000'),
  [nodes],
);
const layoutKey = useMemo(
  () => `${graphDirection}\u0000${buildFlowStructureSignature(nodes)}`,
  [graphDirection, nodes],
);
const hasLayoutForCurrentNodes = nodes.length === 0 || lastLayoutNodeIds === nodeIds;
```

Keep the existing public `setNodes` wrapper, but it no longer manages direction snapshots.

- [ ] **Step 2: Start ELK only when the structural key changes**

Add an effect depending on `layoutKey` and the stable layout function imports. Its behavior must be:

```ts
const requestId = ++layoutRequestRef.current;
if (nodes.length === 0) {
  setLayoutPending(false);
  setLastLayoutNodeIds('');
  return;
}
setLayoutPending(true);
void layoutFlowGraphWithElk(nodes, graphDirection)
  .then(({ nodes: layoutedNodes }) => {
    if (requestId !== layoutRequestRef.current) return;
    setNodesState(() => layoutedNodes);
    setLastLayoutNodeIds(nodeIds);
    setLayoutRevision((value) => value + 1);
    setLayoutPending(false);
  })
  .catch(() => {
    if (requestId !== layoutRequestRef.current) return;
    setLastLayoutNodeIds(nodeIds);
    setLayoutPending(false);
    message.error(t('flowEditor.toastLayoutFailed'));
  });
```

Use an unmount cleanup that increments `layoutRequestRef`. Ensure a layout result changes only positions/direction/handle annotations, so the structure signature stays stable and the effect cannot loop.

- [ ] **Step 3: Forward layout state through the editor composer**

Return the three layout fields from `useFlowNodes`, add them to `UseFlowEditorResult`, and forward them from `useFlowEditor`.

- [ ] **Step 4: Integrate pending rendering and fitView**

In `FlowEditorPage`, destructure the three fields. If layout is pending and the node ID set has never been laid out, pass an empty node array to React Flow; otherwise retain the latest positions.

Replace the old direction-only fit effect with an effect keyed by `layoutRevision`:

```ts
useEffect(() => {
  if (!flowInstance || layoutRevision === 0) return;
  const timer = setTimeout(() => {
    void flowInstance.fitView({ duration: 400, padding: 0.15 });
  }, 100);
  return () => clearTimeout(timer);
}, [flowInstance, layoutRevision]);
```

Keep `onNodeDragStop`, `dragHandle`, connection handlers, and read-only flags unchanged.

- [ ] **Step 5: Add localized failure copy**

Add parity keys:

```json
"toastLayoutFailed": "Failed to arrange flow nodes"
```

```json
"toastLayoutFailed": "Не удалось распределить ноды flow"
```

- [ ] **Step 6: Run typecheck**

Run `npm run typecheck`. Resolve production TypeScript failures before adding tests.

---

### Task 4: Migrate LiveGraph and debug consumers to the shared ELK engine

**Files:**
- Modify: `frontend/src/domains/runtime/flow-graph/LiveGraph.tsx`

**Interfaces:**
- Consumes: `buildFlowGraphSeed`, `buildFlowStructureSignature`, and `layoutFlowGraphWithElk`.
- Produces: no new public component API; all existing `LiveGraphProps` remain unchanged.

- [ ] **Step 1: Replace synchronous `buildFlowLayout` memoization**

Build seed nodes synchronously from the snapshot and direction. Compute a layout key from direction plus the seed structure signature. Store:

```ts
const layoutRequestRef = useRef(0);
const [layout, setLayout] = useState<{
  nodes: FlowGraphNode[];
  edges: FlowGraphEdge[];
  revision: number;
}>({ nodes: [], edges: [], revision: 0 });
```

- [ ] **Step 2: Add guarded asynchronous ELK layout**

On layout-key change, increment the request ID and await the shared engine. Apply only the newest result. On failure, keep an existing successful layout; if none exists, use seed nodes plus `buildEdges(seedNodes)` and annotated handles. Log one error for the failed request.

Increment `revision` only after a success or first-failure fallback becomes renderable.

- [ ] **Step 3: Keep status polling outside layout dependencies**

Continue enriching `layout.nodes` with execution status through the existing status signature. Neither `nodeExecutions` identity nor status changes may be included in the ELK effect dependencies or layout key.

- [ ] **Step 4: Fit and center only completed positions**

Make `fitView` depend on `layout.revision`, not merely node count. Keep active-node centering based on enriched completed nodes. Preserve read-only React Flow settings and direction toggle behavior.

- [ ] **Step 5: Run typecheck and production build**

Run:

```bash
npm run typecheck
npm run build
```

Expected: both exit 0. The existing Vite large-chunk warning is non-blocking.

---

### Task 5: Add regression coverage after implementation

**Files:**
- Create: `frontend/src/domains/runtime/lib/flowElkLayout.test.ts`
- Modify: `frontend/src/domains/runtime/lib/flowSerializer.test.ts`
- Modify: `frontend/src/domains/runtime/flow-editor/hooks/useFlowNodes.test.tsx`
- Modify: `frontend/src/domains/runtime/flow-editor/ui/FlowEditorPage.test.tsx`
- Test/Create if absent: `frontend/src/domains/runtime/flow-graph/LiveGraph.test.tsx`

**Interfaces:**
- Tests the completed production APIs from Tasks 1-4.
- Produces no production API.

- [ ] **Step 1: Test ELK graph construction and actual layout**

After production code exists, add tests asserting:

- LR root direction is `RIGHT`; TB is `DOWN`.
- Every node has six ports and `FIXED_ORDER`.
- Reused React Flow handles become unique `<node>::<handle>` ports.
- target-before-source order is preserved on shared sides.
- Easy Connect handles never appear.
- edge sources/targets reference exact unique ports.
- custom measured dimensions are used; null dimensions fall back to 300/104.
- an actual small ELK layout returns finite, non-overlapping LR and TB positions.

Run:

```bash
npm test -- src/domains/runtime/lib/flowElkLayout.test.ts
```

- [ ] **Step 2: Update parser and snapshot tests for seed conversion**

Replace synchronous Dagre-position assertions with deterministic seed-position assertions. Add an assertion that no parser returns a Promise and that direction metadata remains correct.

Run:

```bash
npm test -- src/domains/runtime/lib/flowSerializer.test.ts
```

- [ ] **Step 3: Test editor trigger rules and stale-result suppression**

Mock `layoutFlowGraphWithElk` with controllable deferred promises. Assert:

- initial nodes trigger one request;
- title/status/position-only updates trigger no additional request;
- transitions, node IDs, and direction changes trigger requests;
- resolving an older promise after a newer one cannot overwrite nodes;
- a rejection clears pending state, retains seed/current positions, and reports the localized error once;
- collision resolution after drag stop does not trigger ELK.

Run:

```bash
npm test -- src/domains/runtime/flow-editor/hooks/useFlowNodes.test.tsx
```

- [ ] **Step 4: Test page fit and pending wiring**

Update the editor mock with `layoutPending`, `layoutRevision`, and `hasLayoutForCurrentNodes`. Assert first-load pending nodes are hidden, later pending same-node layouts remain visible, and each completed revision schedules `fitView({ duration: 400, padding: 0.15 })`.

Run:

```bash
npm test -- src/domains/runtime/flow-editor/ui/FlowEditorPage.test.tsx
```

- [ ] **Step 5: Test LiveGraph async behavior**

Mock the shared ELK function. Assert snapshot/direction structural changes trigger layout, status-only rerenders do not, stale results are ignored, and a first-layout failure renders seed nodes without another engine.

Run the LiveGraph test file directly.

- [ ] **Step 6: Run all focused flow tests**

Run all new/modified flow test paths in one Vitest command. Expected: zero failures.

---

### Task 6: Final cleanup, verification, and review

**Files:**
- Inspect all modified frontend files.
- No new production behavior unless verification exposes a defect.

**Interfaces:**
- Consumes the completed migration.
- Produces verified, review-ready working tree changes.

- [ ] **Step 1: Prove Dagre removal**

Run:

```bash
rg -n "dagre|@types/dagre" frontend/src frontend/package.json frontend/package-lock.json
```

Expected: no matches.

- [ ] **Step 2: Run full frontend verification**

Run separately and require exit code 0:

```bash
cd frontend && npm test
cd frontend && npm run typecheck
cd frontend && npm run build
git diff --check
```

- [ ] **Step 3: Review requirements line by line**

Confirm editor and LiveGraph both import the shared ELK engine, all six fixed ports match `FlowNode.tsx`, Easy Connect ports are absent from ELK, stale results are guarded, fitView follows completed layout, and collision handling still runs only after manual drag.

- [ ] **Step 4: Request focused code review**

Ask a reviewer to inspect only ELK migration files and their interactions with the already dirty flow-editor worktree. Fix every Critical and Important finding, then rerun focused and full verification.

- [ ] **Step 5: Preserve user staging state**

Do not run `git reset`, `git restore --staged`, or a broad `git add`. Report implementation files and verification evidence without committing overlapping frontend changes.
