# Workflow Hybrid ELK Layout and Feedback Routing Design

Date: 2026-08-27

## Summary

Replace the current all-edges ELK input with a hybrid workflow graph pipeline. ELK remains responsible for the compact top-to-bottom structure of normal process transitions, while feedback edges are excluded from the ELK graph and routed after node placement through deterministic local or global side corridors.

The existing React Flow nodes, fixed semantic handles, edge styles, markers, labels, asynchronous layout controllers, Easy Connect interaction, and obstacle-routing geometry are retained where they fit the new pipeline. Business transition meaning is separated from geometric routing strategy.

The primary and default workflow direction is `TB`, mapped to ELK `DOWN`. The existing `LR` switch remains available as an optional compatibility mode, but the acceptance tests and the full-workflow validation target `TB`.

## Goals

- Keep the main workflow readable from top to bottom.
- Place parallel work in compact horizontal layer bands and preserve fork/join structure.
- Prevent rework and other feedback transitions from changing node ranks or ELK placement.
- Route nearby feedback locally and long feedback outside the main graph bounds.
- Distribute long feedback between left and right sides and reuse non-conflicting lanes.
- Avoid edge-through-node paths and long coincident feedback segments.
- Preserve the visual styling and interaction behavior of existing nodes and edges.
- Produce deterministic layout and routing for the same workflow topology.
- Avoid rerunning ELK for feedback-only changes, status polling, selection, or mouse movement.

## Non-goals

- Finding a mathematically minimal crossing count for an arbitrary directed graph.
- Introducing stage bands as visible UI elements.
- Adding persisted canvas coordinates to workflow YAML.
- Adding stage metadata to the backend workflow schema in this change.
- Replacing React Flow or the existing node editor interactions.
- Implementing edge bundling or a general-purpose global constraint solver in the first version.

## Current Implementation

The current dirty worktree already contains an in-progress Dagre-to-ELK migration and obstacle-aware edge routing:

- `useFlowNodes` and `LiveGraph` run a shared asynchronous `layoutFlowGraphWithElk` operation and ignore stale results.
- `flowElkLayout.ts` models the six visible fixed handles as ordered ELK ports.
- `buildEdges` extracts transitions, chooses handles, infers backward transitions from current positions, allocates rework lanes, and attaches rendering data.
- `FlowEdge` computes paths during render using `edgeRouting.ts` and renders labels through `EdgeLabelRenderer`.
- All semantic edges, including `on_rework` and custom backward transitions, are currently passed to ELK.

The implementation will preserve these changes and refactor their responsibilities rather than replace the graph UI from scratch.

## Workflow Model Constraints

The current frontend model exposes:

- `onSuccess`;
- `onFailure`;
- `onSubmit`;
- `onApprove`;
- `onRework`;
- `customHandlers[].name` and `customHandlers[].transition`;
- node kind, terminal status, start status, and YAML node order.

It does not expose a persisted `stage`, `phase`, `rank`, `order`, `group`, or section field. Phase and step comments in repository YAML fixtures are not semantic data and disappear during parsing. Consequently, ranks must be calculated from the forward semantic graph. YAML node order is retained only as a deterministic tie-breaker and ambiguity fallback, never as a hardcoded stage map.

## Data Model

Business meaning and geometric routing use separate types:

```ts
type TransitionSemantic =
  | 'success'
  | 'failure'
  | 'submit'
  | 'approve'
  | 'proceed'
  | 'rework'
  | 'inline'
  | 'addendum'
  | string;

type LayoutEdgeKind =
  | 'forward'
  | 'feedback'
  | 'secondary';

type RoutingKind =
  | 'forward'
  | 'lateral'
  | 'feedback-local'
  | 'feedback-global';

type FeedbackSide = 'left' | 'right';

interface RoutedEdgeGeometry {
  points: Array<{ x: number; y: number }>;
  labelPosition?: { x: number; y: number };
  side?: FeedbackSide;
  lane?: number;
}
```

The semantic edge representation also carries stable source order, edge order, source/target IDs, transition label, explicit metadata when available, and the existing visual `routeType`. React Flow edge data receives the final routing kind and geometry, but rendering components do not calculate graph-wide decisions.

## Pipeline

```text
workflow nodes and handlers
        |
        v
extract semantic edges
        |
        v
preliminary semantic classification
        |
        v
calculate stable forward ranks
        |
        v
final layout/routing classification
        |
        +--------------------+
        |                    |
        v                    v
forward layout edges    feedback/secondary edges
        |                    |
        v                    |
       ELK                   |
        |                    |
        v                    |
node positions and           |
forward edge sections        |
        |                    |
        +--------------------+
        |
        v
normalize rank bands and calculate bounds
        |
        v
route lateral and feedback edges
        |
        v
React Flow nodes and edges
```

The semantic graph is built once per topology change. Layout and routing signatures are separate. A feedback-only change invalidates routing but does not invalidate the ELK layout signature.

## Semantic Edge Extraction

Transition extraction remains based on the existing node fields and custom handlers. Every transition becomes a semantic edge before handles, lanes, bounds, or SVG paths are considered.

Classification priority is:

1. explicit edge or transition metadata, if supplied by an existing caller;
2. known workflow semantics;
3. stable source/target rank analysis;
4. original node order and edge ID fallback.

The current YAML model has no explicit layout metadata. The classifier still accepts it on semantic or React Flow edges so future callers do not require a hardcoded event-name switch.

Known initial semantics are intentionally small:

- `on_rework` is an explicit feedback candidate;
- `on_success`, `on_submit`, `on_approve`, and `on_proceed` are normal progression candidates;
- `on_failure`, `on_inline`, `on_addendum`, and other custom handlers are secondary candidates whose final treatment depends on topology and rank;
- an edge to a terminal node remains normal progression unless explicit semantic information says otherwise.

A known progression name does not override a proven backward rank. This supports cycles expressed through `on_success` or a custom handler.

## Rank Calculation

Rank calculation never uses final feedback edges or React Flow `position.y`.

Because current workflows do not contain explicit stage data, the algorithm uses a deterministic prioritized forward graph:

1. Exclude explicit feedback edges such as `on_rework`.
2. Sort remaining candidates by semantic priority, existing edge order, source ID, target ID, and edge ID.
3. Build a stable acyclic forward graph. An ambiguous lower-priority edge that would create a cycle is not used to determine rank.
4. Calculate longest-path ranks from start/root nodes across the retained forward graph.
5. Assign unreachable nodes deterministically after reachable ranks, using their existing node order and ID.
6. Reclassify edges against the resulting ranks.
7. Perform one bounded recomputation if the final forward set differs from the preliminary set.

For an edge `source -> target`:

- `targetRank > sourceRank`: forward or secondary-forward according to semantics;
- `targetRank === sourceRank`: lateral, never automatically feedback;
- `targetRank < sourceRank`: feedback unless explicit valid metadata requires another treatment.

Long forward jumps remain forward and may span multiple ranks. Fork branches receive the same rank where their forward topology permits it; joins receive a later common rank.

## ELK Graph

Only edges with final layout kind `forward` are added to the ELK root. Secondary edges participate only when their final semantic/topology classification says they define forward progression. Feedback and lateral edges remain in the React Flow result but are absent from the ELK input.

The primary options are:

```ts
{
  'elk.algorithm': 'layered',
  'elk.direction': 'DOWN',
  'elk.edgeRouting': 'ORTHOGONAL',
  'elk.spacing.nodeNode': '80',
  'elk.layered.spacing.nodeNodeBetweenLayers': '140',
  'elk.layered.spacing.edgeNodeBetweenLayers': '80',
  'elk.layered.nodePlacement.strategy': 'SIMPLE',
}
```

Each node keeps `org.eclipse.elk.portConstraints = FIXED_ORDER`. Default node dimensions remain 300 by 104 px when measured React Flow dimensions are unavailable.

ELK receives unique port IDs in `<node-id>::<handle-id>` form. Easy Connect overlay handles are excluded. The optional LR compatibility mode maps direction to `RIGHT` and uses the equivalent port sides, but it is not the default or the target full-workflow presentation.

ELK edge sections are mapped to routed geometry for forward edges when available. A deterministic existing forward-edge fallback remains for missing or incomplete ELK sections.

## Stage Bands

Ranks are logical horizontal layer bands, not rendered objects. After ELK returns node positions, nodes in the same semantic rank are normalized to a common band center while preserving ELK's horizontal order and spacing. This prevents varying node dimensions from making peers look like separate stages.

Normalization must not reorder parallel branches. Stable node order and node ID resolve equivalent positions. Feedback changes do not participate in normalization.

## Handles and Ports

The existing six fixed handles are retained:

- main target on top and main source on bottom in TB mode;
- two stable side target/source pairs on left and right;
- Easy Connect full-node source/target overlays for editing only.

Forward edges use bottom-to-top main ports. Feedback edges use same-side left-to-left or right-to-right ports. Lateral edges choose the closer stable side pair according to relative X position and obstacle cost.

No handle is created per edge. Multiple transitions share ordered semantic ports, and lane separation begins after a short common escape segment.

## Graph Bounds and Obstacles

After ELK placement and rank normalization, calculate the main workflow bounds from measured or fallback node rectangles:

```ts
interface GraphBounds {
  minX: number;
  minY: number;
  maxX: number;
  maxY: number;
}
```

Routing uses configurable constants for:

- node clearance;
- edge-to-edge interval clearance;
- port escape distance;
- local corridor spacing;
- global corridor padding;
- lane spacing;
- local feedback rank threshold, initially 2.

The existing obstacle geometry and segment/rectangle intersection functions are reused or extracted into focused pure modules.

## Local Feedback Routing

Feedback with rank distance at or below the configured threshold starts as local feedback. The router:

1. evaluates the preferred left and right side using endpoint positions and nearby obstacles;
2. tries the nearest reusable local lane;
3. validates every orthogonal segment against node rectangles with clearance;
4. validates the main lane segment against already allocated overlapping routes;
5. tries the next lane and then the opposite side if blocked;
6. promotes the edge to global routing if no safe local candidate exists.

Local corridors are calculated from the source/target obstacle envelope rather than the whole graph bounds, so an unrelated distant node cannot inflate a short loop.

## Global Feedback Routing

Feedback whose rank distance exceeds the threshold, or a local edge that cannot be routed safely, uses a global corridor.

For a right-side lane:

```ts
laneX = bounds.maxX + globalPadding + laneIndex * laneSpacing;
```

For a left-side lane:

```ts
laneX = bounds.minX - globalPadding - laneIndex * laneSpacing;
```

The global vertical segment always lies outside the main workflow bounds. The path consists of a short source escape, a horizontal move to the lane, the global vertical segment, and a horizontal target entry.

## Side Selection

`chooseFeedbackSide` evaluates both sides for every feedback edge. The deterministic cost includes:

- horizontal distance from source and target ports to the candidate corridor;
- the first reusable lane index;
- interval conflicts and required new lanes;
- node intersections or traversal through neighbouring branches;
- estimated feedback-forward and feedback-feedback crossings;
- existing side load;
- endpoint position relative to graph center;
- stable source/target handle preference.

Node intersection has effectively prohibitive cost. Feedback-forward crossings have a higher penalty than feedback-feedback crossings, path length, or one additional bend. Equal costs resolve through the endpoint's outer side, then side name and edge ID.

This makes a right-side branch prefer the right corridor and a left-side branch prefer the left corridor without hardcoding all `on_rework` transitions to one side.

## Lane Allocation and Overlap

Every routed feedback edge has a vertical interval expanded by edge clearance. Lanes are allocated per side.

A lane can be reused when the new interval does not intersect any interval already assigned to that lane. Allocation uses a stable interval ordering followed by edge order and edge ID. If intervals conflict, the edge receives the next candidate lane.

Long coincident main segments are forbidden. A short shared port escape is allowed, but overlapping intervals cannot use the same primary lane coordinate. Local and global reservations are tracked independently and considered by side selection where their paths share space.

## Lateral Routing

Same-rank edges use `lateral` routing. The router chooses the facing or nearest stable side handles, builds a short orthogonal path within or just outside the rank band, and checks node obstacles. It does not promote a lateral transition to a global feedback corridor unless no safe short route exists.

## Labels

The router returns label candidates rather than placing every label at the path midpoint.

Feedback label priority is:

1. the source horizontal segment after the port escape;
2. the target horizontal entry segment;
3. the longest safe horizontal segment.

Candidate positions include a deterministic perpendicular offset. A candidate is rejected if its approximate label rectangle intersects a node, an already reserved label rectangle, the arrow entry area, or a known crossing point. The first safe candidate is used; the fallback remains deterministic. A full label constraint solver is not part of this change.

## Rendering

The routing layer produces all graph-wide decisions. `FlowEdge` receives `RoutedEdgeGeometry` and converts `points` to an SVG path. It keeps the current `BaseEdge`, `EdgeLabelRenderer`, edge classes, markers, highlighted-edge classes, and tooltips.

The current path builders remain as a safe fallback during incomplete interactive states, first-load failure, or an edge without routed geometry. They do not inspect the whole workflow when final geometry is present.

Existing visual semantics remain unchanged:

- main edges keep the current primary style;
- outcome edges keep the current warning dashed style;
- rework edges keep the current danger dashed style and marker;
- custom edges keep the current muted dashed style.

## Editor and LiveGraph Integration

The editor and LiveGraph keep their asynchronous request-ID guards and last-successful-layout behavior.

Two stable signatures replace the current single all-transition layout signature:

- layout signature: node IDs, measured dimensions, direction, ranks, and ELK forward topology only;
- routing signature: all semantic edges, node positions/dimensions, ranks, and routing configuration.

Changing title, status, selection, execution polling data, or manual selection does not run ELK. Adding or removing a pure feedback edge changes only routed edges. Adding a forward branch, changing a join, changing node dimensions, or switching direction reruns ELK.

Routing is calculated outside React rendering and memoized by the routing signature. It is not recalculated on mouse move or edge selection.

## Determinism and Mental Map

All graph operations sort equivalently ranked inputs by existing order, node ID, and edge ID. No randomness or iteration-order-dependent decision is allowed.

Feedback edges are absent from the ELK graph and the ELK layout signature. Therefore adding or removing one feedback transition preserves node positions, rank bands, and parallel branch ordering for the same forward topology.

Repeated calculation of the same topology must return identical ranks, positions within the tolerance of ELK output, side assignments, lane indices, and routed point sequences.

## Debug Mode

A development-only debug switch exposes a structured console table or overlay containing:

- node ID and rank;
- edge ID and transition semantic;
- layout and routing kind;
- feedback side;
- lane index;
- local-to-global promotion reason.

The switch is guarded by `import.meta.env.DEV` and is absent from production behavior. The initial implementation may use a query parameter plus `console.table`; no permanent user-facing controls are added.

## Module Boundaries

The exact paths may follow the existing runtime `lib` conventions, but responsibilities remain separated:

- semantic edge extraction and classification;
- rank calculation;
- ELK graph construction and result mapping;
- bounds and reusable geometry primitives;
- side choice and lane allocation;
- local, global, and lateral routers;
- React Flow edge assembly;
- `FlowEdge` rendering.

`flowSerializer.ts` remains responsible for YAML conversion and transition serialization. It delegates graph layout/routing work instead of accumulating the full algorithm. `FlowEdge.tsx` remains a renderer rather than becoming a layout controller.

## Error Handling

- Stale ELK results and stale errors remain ignored.
- A failed layout preserves the last successful layout; first-load failure keeps deterministic seed positions.
- A routing failure for one edge falls back to the existing safe edge renderer and records a development diagnostic without failing the entire graph.
- A local route that intersects a node is promoted to another side/lane or global routing; it is not accepted as final geometry.
- Unknown transition semantics remain visible and receive deterministic secondary classification.

## Testing Strategy

Pure algorithm tests are written before or alongside each implementation unit and cover:

- linear flow;
- fork and join;
- local rework;
- global rework;
- multiple overlapping and reusable global lanes;
- feedback distributed across both sides;
- same-stage lateral transition;
- long forward transition across ranks;
- terminal transition classification;
- unknown and explicit semantic metadata priority;
- node obstacle avoidance and local-to-global promotion;
- label candidate rejection near nodes and arrow entries;
- deterministic output under repeated calculations and reordered input collections;
- unchanged node positions after adding or removing a pure feedback edge.

A mixed fixture contains at least 15 nodes, parallel branches, gates, a terminal node, merges, failure/secondary transitions, and at least five local and global feedback transitions.

The repository's `docs/aidlc/flows/aidlc-full-process-flow/1.0/FLOW.yaml` is also parsed and laid out as a large real-workflow regression. Verification checks finite non-overlapping nodes, stable ranks, feedback exclusion from ELK, no routed segment crossing node interiors, distinguishable conflicting lanes, and position stability after feedback-only changes.

Rendering tests verify that `FlowEdge` consumes supplied geometry, keeps markers/styles/labels, and retains fallback behavior. Editor and LiveGraph tests verify layout/routing trigger separation and stale request suppression.

Final verification commands are:

```bash
cd frontend && npm test
cd frontend && npm run typecheck
cd frontend && npm run build
git diff --check
```

If the repository provides no separate lint script, TypeScript, Vitest, the production Vite build, and `git diff --check` form the frontend verification set.

## Phased Delivery

Phase 1 establishes DOWN layout, semantic ranks, feedback exclusion from ELK, local/global routing, both sides, fixed handles, and node intersection prevention.

Phase 2 adds interval lane reuse, stronger side costs, label candidates, overlap reservations, and reduced feedback-feedback crossings.

Phase 3 is only undertaken if full-workflow evidence shows a remaining need for bundling, more complex obstacle pathfinding, or crossing optimization.

## Acceptance Criteria

- The main process reads from top to bottom and parallel actions share compact rank bands.
- Forks and joins are determined by forward topology seen by ELK.
- Feedback edges are absent from the ELK input and rank graph.
- Adding or removing one feedback edge leaves forward node positions unchanged.
- Nearby feedback uses local routes; long feedback uses outer global corridors.
- Both left and right sides are used according to deterministic cost.
- Conflicting Y-intervals cannot share a global lane; non-conflicting intervals can.
- Final feedback paths do not cross node interiors.
- Same-rank edges are lateral, not automatically feedback.
- Long forward transitions remain forward.
- Labels remain visible and avoid nodes using deterministic candidates.
- Existing colors, dash patterns, markers, handles, editor interactions, and edge highlighting remain intact.
- Repeated layout and routing of the same workflow produce the same result.
- The mixed fixture and the repository full-process workflow pass algorithmic and rendering verification before completion is claimed.

## Known Initial Limitations

- Without persisted stage metadata, inferred ranks can only reflect transition topology and deterministic ordering. A future workflow-schema stage field can override inferred ranks without changing the router architecture.
- Label collision handling uses candidate placement and approximate rectangles rather than text measurement constraints.
- Crossing costs are heuristics; the design prioritizes readability and node avoidance over global optimality.
- The LR compatibility mode remains supported but does not receive the same full-workflow tuning priority as TB/DOWN.
