# Flow ELK Layout Migration Design

Date: 2026-08-26

## Summary

Replace every frontend Dagre-based flow layout with one shared, asynchronous ELK layout engine. The engine will lay out both the editable flow canvas and all read-only `LiveGraph`/debug canvases, preserve the existing LR/TB direction control, and model every visible fixed React Flow handle as an ordered ELK port.

The implementation follows the React Flow ELK Multiple Handles example: unique port identifiers, explicit port sides, and `org.eclipse.elk.portConstraints = FIXED_ORDER`. Easy Connect's full-node interaction handles are not graph-routing ports and therefore do not participate in ELK layout.

## Goals

- Use ELK as the only automatic flow layout engine in the frontend.
- Use the same layout implementation for the editor, runtime preview, debug views, and other `LiveGraph` consumers.
- Reduce edge crossings by giving ELK the real source and target handle used by every edge.
- Support both existing directions: LR maps to ELK `RIGHT`, and TB maps to ELK `DOWN`.
- Re-layout after graph-structure changes without destroying manual positions after unrelated text edits or node dragging.
- Ignore stale asynchronous results when the graph or direction changes during an ELK calculation.

## Non-goals

- Persisting canvas positions in flow YAML.
- Changing flow semantics, transition validation, or route selection.
- Replacing the existing custom edge renderer.
- Making Easy Connect's invisible full-node source and target handles visible or routable.
- Adding ELK compound-node/sub-flow support.

## Dependency Changes

- Add `elkjs` to frontend runtime dependencies.
- Remove `dagre` and `@types/dagre` after all imports are gone.
- Use the bundled ELK build so layout runs locally in the browser without a server dependency.

## Shared Layout Engine

Add `frontend/src/domains/runtime/lib/flowElkLayout.ts` with one primary asynchronous API:

```ts
layoutFlowGraphWithElk(
  nodes: FlowGraphNode[],
  direction: EdgeDirection,
): Promise<{ nodes: FlowGraphNode[]; edges: FlowGraphEdge[] }>
```

The function will:

1. Copy each node with the requested `edgeDirection`.
2. Build the current semantic React Flow edges with `buildEdges`.
3. Convert nodes, fixed handles, and edges to an ELK layered graph.
4. Await ELK layout and copy ELK's top-left `x`/`y` coordinates back to React Flow nodes.
5. Rebuild React Flow edges from the new positions.
6. If the rebuilt edge handle assignments differ from those given to ELK, run another bounded stabilization pass. Stop when assignments stabilize or after three passes.
7. Build final edges and annotate nodes with their occupied handle route types.

The stabilization passes are necessary because the existing router selects a rework/loop side using node geometry. ELK must receive the same ports that the final edge renderer will use.

### Layout options

Use these ELK concepts from the reference example:

- `elk.algorithm`: `layered`
- `elk.direction`: `RIGHT` for LR, `DOWN` for TB
- `elk.layered.nodePlacement.strategy`: `SIMPLE`
- `elk.spacing.nodeNode`: preserve a readable gap between nodes
- `elk.layered.spacing.edgeNodeBetweenLayers`: preserve space for routed edges
- `org.eclipse.elk.portConstraints`: `FIXED_ORDER` on every node

Spacing constants will live next to the engine and be shared by editor and LiveGraph. The initial values should remain visually close to the current canvases: 80 px between peer nodes and at least 140 px between layers.

### Node dimensions

Use a node's positive measured `width` and `height` when React Flow has supplied them. Otherwise use the fixed flow-node design dimensions, 300 by 104 px. ELK coordinates are already top-left coordinates, so no center-to-corner conversion is applied.

## Port Model

React Flow handle IDs are repeated across nodes, while ELK edge endpoints must be unambiguous. The adapter will generate internal IDs in the form `<node-id>::<handle-id>` and map them back only inside the layout operation. React Flow edge handle IDs remain unchanged.

The port sides and ordering must match `FlowNode.tsx`:

| Direction | ELK side | Ordered ports |
| --- | --- | --- |
| LR | WEST | `main-target` |
| LR | EAST | `main-source` |
| LR | NORTH | `loop-target`, `loop-source` |
| LR | SOUTH | `rework-target`, `rework-source` |
| TB | NORTH | `main-target` |
| TB | SOUTH | `main-source` |
| TB | WEST | `rework-target`, `rework-source` |
| TB | EAST | `loop-target`, `loop-source` |

The target-before-source order on shared sides matches the rendered 38%/62% offsets. `easy-connect-source` and `easy-connect-target` are interaction overlays and are excluded.

## Synchronous Parsing Boundary

ELK layout is asynchronous, but YAML parsing and editor validation do not need to become asynchronous. `parseFlowYaml` and `parseFlowYamlWithMeta` will continue returning node models synchronously with deterministic seed positions and the requested `edgeDirection`; they will no longer perform automatic layout.

Remove the synchronous `relayoutEditorNodes` Dagre API. Automatic layout becomes a state-layer concern handled after parsed nodes enter an editor or LiveGraph canvas.

This boundary keeps Monaco auto-apply and validation synchronous while ensuring every displayed automatic layout is produced by ELK.

## Editor Integration

`useFlowNodes` will own the editor layout controller:

- Compute a layout key from direction plus a graph-structure signature. The signature includes node IDs and transition targets/handlers, but excludes titles, instructions, statuses, selection, and positions.
- When that key changes, start `layoutFlowGraphWithElk` for the current nodes.
- Track a monotonically increasing request ID. Only the latest request may update node state.
- Expose `layoutPending` and a layout completion revision to `useFlowEditor` and `FlowEditorPage`.
- Do not render seed-position nodes on the first layout. Keep the last successful layout visible during later recalculations where its node set is still valid.
- After the latest layout completes, replace node positions and let the existing derived edge pipeline rebuild from them.

The controller therefore re-runs ELK for:

- initial flow load or version selection;
- YAML import that changes graph structure;
- node addition or removal;
- transition/edge structure changes;
- LR/TB direction changes.

It does not re-run ELK for:

- title, description, instruction, or status changes;
- selection changes;
- manual node dragging;
- collision-resolution position updates.

Direction snapshots used to restore old Dagre/manual positions are removed. Selecting LR or TB always produces a fresh ELK layout for that direction.

`FlowEditorPage` will call animated `fitView` only after a new ELK revision completes. Existing Easy Connect, drag-handle, hidden-empty-handle, collision-resolution, and edge-selection behavior remains intact.

## LiveGraph and Debug Integration

Split the current synchronous `buildFlowLayout` responsibility:

- A synchronous conversion function builds seed React Flow nodes from a `FlowSnapshot`.
- The shared ELK engine lays out those nodes asynchronously and returns final nodes and edges.

`LiveGraphCanvas` will hold the latest completed layout in local state and start a cancellable/request-ID-guarded ELK calculation whenever the snapshot structure or direction changes. Execution status enrichment is applied after layout, so polling status updates do not trigger ELK.

Active-node centering and `fitView` run only against the latest completed node positions. All `LiveGraph` consumers receive this behavior automatically.

## Error Handling

- A rejected ELK request must never clear a previously successful layout.
- On first-layout failure, display deterministic seed positions rather than invoking another layout engine.
- Mark the request complete so the canvas does not remain hidden indefinitely.
- The editor reports a localized non-blocking layout error once for the failed request. Read-only graphs log the failure without producing repeated user notifications during polling.
- Stale successes and stale failures are ignored.

No Dagre fallback remains.

## Interaction With Collision Resolution

ELK controls automatic distribution. The existing collision resolver remains the final guard for manual drag operations:

- ELK layout does not run merely because positions changed.
- `onNodeDragStop` continues resolving overlaps with the configured 15 px gap.
- A later structural change or direction switch may intentionally replace manual positions with a new ELK layout.

## Testing Strategy

Tests are added after implementation, not with TDD.

Focused tests will cover:

- LR and TB direction mapping;
- unique ELK port IDs, correct sides, and fixed order;
- edges targeting their exact source/target ports;
- measured dimensions and 300 by 104 px fallback;
- stabilization when routing selects a different side after the first pass;
- editor re-layout triggers and non-triggers;
- stale asynchronous result suppression;
- LiveGraph status polling without repeated layout;
- fallback behavior when ELK rejects;
- preservation of Easy Connect, collision resolution, and direction `fitView` behavior.

Verification commands:

```bash
cd frontend && npm test
cd frontend && npm run typecheck
cd frontend && npm run build
git diff --check
```

## Acceptance Criteria

- No frontend source or dependency references Dagre.
- Editor and every LiveGraph/debug canvas use the shared ELK engine.
- LR and TB layouts use ordered fixed ports matching visible handles.
- Structural changes recalculate layout; text edits, status polling, and manual position changes do not.
- Rapid direction/data changes cannot apply stale positions.
- Layout failure retains usable positions and never falls back to Dagre.
- Existing connection and node-drag interactions continue to work.
- Focused and full frontend verification passes.
