# Flow Designer three-panel workspace redesign

## Goal

Redesign the Flow Designer page as a dense, full-height workspace that follows the detailed Run Console layout while preserving the project's existing visual system. Use `Flow Designer (standalone).html` only as a reference for component placement, not as a source of typography, colors, shapes, or controls.

The redesign must make node discovery, graph navigation, and node editing visible at the same time without changing flow persistence, publication, validation, routing, or YAML semantics.

## Design intent

The primary user is a developer or workflow author who is assembling and troubleshooting an SDLC flow. They need to add a node, understand its place in the graph, and edit its configuration without repeatedly opening menus or losing graph context. The page should feel like the Run Console: technical, compact, calm, and grounded in the existing application shell.

Domain concepts are workflow graphs, node libraries, routing, execution context, validation, and versioning. The color world remains the project's slate surfaces with blue for action and focus, green for valid/success, amber for gates and warnings, and red for failure or destructive action. The signature interaction is synchronized node selection across the canvas, outline, and inspector.

## Layout

The page keeps its existing application header and `HeaderActionsPortal` actions. Below the header, the editor becomes a full-height three-column workspace based on the Run Console panel system:

1. A left panel contains Node Library above Outline.
2. A flexible center panel contains the graph or YAML view.
3. A right panel contains the flow/node inspector and validation status.

On desktop, the left panel is 264 px and the right panel is 340 px, matching the density of the Run Console side columns. The center consumes all remaining width with a 420 px minimum width.

Each column uses the same Ant Design `Card`, panel header, quiet border, surface, radius, and spacing patterns already used by the detailed Run Console. The page does not adopt the square Modernist styling or red palette from the standalone reference.

At the existing narrow breakpoint, the workspace becomes a vertical sequence: Node Library and Outline, center view, then inspector and validation. The canvas retains a useful minimum height. Horizontal page overflow is not allowed.

## Views and panel controls

The header exposes a `Views` dropdown matching the detailed Run Console pattern. It controls visibility of the following panels:

- Library
- Outline
- Inspector
- Validation

Visible and hidden menu items use the same eye icons and muted/active labeling as Run Console. Panels also expose the Run Console circular hide control in their headers where appropriate. At least the center panel always remains visible, so the user cannot hide the entire editor.

Graph and YAML are center-panel tabs, matching the Run Console center-card tab treatment. Existing labels remain `Graph` and `YAML`. Switching to YAML continues to use the current Monaco editor and editing behavior. `Apply YAML` appears only when YAML is visible and the flow is editable.

The Graph panel header contains fullscreen and direction controls using the compact Run Console control treatment. Existing fullscreen behavior remains scoped to the center graph/YAML card.

Panel visibility is page-local state. Persistence across reloads is out of scope.

## Left panel

### Node Library

The library shows the five existing node types:

- AI Executor
- Shell Command
- Human Input Gate
- Human Approval Gate
- Stop Flow

Selecting an item adds the node through the existing `addNode` editor action. New nodes use the existing default placement behavior and become selected. The library has no filter because its fixed five-item catalog remains directly scannable. The existing pane context menu remains available as a secondary fast path.

In read-only mode, the library stays visible for orientation but add actions are disabled and communicate their disabled state using existing Ant Design behavior. Drag-and-drop from the library is explicitly out of scope.

On desktop, Node Library uses 36% of the available left-column height and scrolls internally when its content does not fit. This keeps node creation readily available without allowing the library to dominate the column.

### Outline

Outline occupies the remaining 64% of the desktop left-column height. It lists nodes in the current editor order and shows the node ID plus a compact type cue. Clicking an item selects the same node on the React Flow canvas and opens it in the inspector. Canvas selection updates the active outline item. The list scrolls independently and exposes the current node count. At the narrow breakpoint, both panels return to content-driven sizing with their existing minimum heights.

## Center panel

The center card reuses the existing React Flow graph, edge types, node types, connection routing, context menu, background, controls, selection, and readonly behavior. The redesign changes only the containing layout and controls.

The Graph/YAML tabs live directly below the compact panel header, following Run Console. The direction toggle is available only for Graph. YAML uses the existing Monaco options and theme. Validation or import errors remain represented through the editor's existing notification behavior and validation list.

## Right panel

The Inspector panel continues to render `FlowMetaPanel` when no node is selected. When a node is selected, `NodeEditPanel` presents three tabs and opens `Config` by default:

- `Context` contains two stacked sections: input execution context and expected outputs.
- `Config` contains node identity, description, type-specific options, model, retry policy, transitions, linked skills, and linked subagents.
- `Instruction` contains the type-specific primary instruction: AI instruction, gate instruction, or Bash commands. For node types without instruction content, the tab shows an explicit empty state.

Changing the selected node resets the active Inspector tab to `Config`. Business fields and update actions remain unchanged. The panel body scrolls independently rather than scrolling the full page.

Validation becomes a compact panel below Inspector, analogous to stacked Run Console information panels. With no errors it presents a quiet success state. With errors it shows the existing validation messages in a scrollable list. Hiding Validation gives the Inspector the available vertical space.

## Component boundaries

`FlowEditor` remains the page orchestrator but does not absorb the internal markup for both new left-panel sections. Introduce focused presentational components under `frontend/src/components/flow/`:

- `FlowNodeLibrary`: disabled add actions and node type presentation.
- `FlowOutline`: node list, selection presentation, and selection callbacks.

The components receive data and callbacks from `FlowEditor`; they do not call APIs or duplicate editor state. Existing `FlowMetaPanel`, `NodeEditPanel`, `FlowDirectionToggle`, and editor hook responsibilities remain intact.

Panel visibility and center-tab state remain local to `FlowEditor` because they are page presentation state. Shared Run Console CSS classes are reused only where their semantics match; all other styling uses flow-specific classes with the same project tokens to avoid coupling unrelated page behavior.

## Data flow

- `useFlowEditor` remains the source of nodes, selected node ID, readonly state, and mutations.
- Library selection calls `addNode(type)`.
- Outline selection calls `setSelectedNodeId(id)` and clears any open context menu.
- Canvas selection continues to call `setSelectedNodeId(id)` and therefore updates Outline and Inspector through shared state.
- The Views menu changes only local visibility state.
- Graph/YAML tab selection maps to the existing `showYaml` state.

No backend contract, serializer, schema, or persistence change is required.

## States and accessibility

- Read-only: add-node controls are disabled; outline and view navigation remain usable.
- Empty graph: Outline shows an explicit empty state and Node Library remains usable when editable.
- No selection: Inspector shows flow metadata as today.
- Validation success: compact success copy without an oversized decorative status.
- Validation errors: readable list with independent scrolling.
- Hidden panels: Views menu communicates current visibility with text and eye icons.
- Keyboard: library actions and Inspector tabs are reachable; outline rows are buttons with native Enter/Space behavior; panel hide and fullscreen controls have accessible names.
- Focus, hover, disabled, light theme, and dark theme states use existing project tokens and Ant Design behavior.

## Testing and acceptance criteria

Add focused frontend tests that verify:

1. Node Library renders all existing node types without a filter control.
2. Adding a node invokes the existing editor mutation and is disabled in read-only mode.
3. Outline selection updates the shared selected node state.
4. Canvas-driven selected state is reflected in Outline.
5. Views toggles hide and restore Library, Outline, Inspector, and Validation.
6. Graph/YAML switching preserves the existing YAML edit/apply behavior.
7. Selected-node Inspector opens on Config and switches between Context, Config, and Instruction without losing edits.
8. Context contains both input context and expected outputs, while Instruction renders the content appropriate to the selected node type.

Existing flow editor and publication tests must remain passing. Run the relevant Vitest files and `npm run build`. Manually verify the desktop three-column composition, the narrow layout, fullscreen, light theme, and dark theme in the local app.

## Out of scope

- Drag-and-drop from Node Library to the canvas.
- Backend, flow schema, serializer, routing, save, publish, or validation rule changes.
- Persisting panel visibility or widths.
- Resizable left and right columns.
- Restyling the global application shell or Run Console.
- Copying fonts, red accent colors, zero-radius cards, or icon rail from the standalone reference.
