# Flow Editor IDE workspace refinement

## Goal

Improve `#/flows/create` and editable `#/flows/{id}` so complex flow configuration is easier to understand and the page feels like a focused IDE. Preserve the existing flow model, editor behavior, publication lifecycle, and current in-progress workspace changes.

## User and design intent

The primary user is a developer or workflow author assembling and maintaining an SDLC execution graph. They need to understand the current flow structure, select a node, edit its behavior, and see validation problems without losing graph context.

The interface should feel dense, technical, and calm: closer to an IDE workspace than a dashboard or form builder. Its domain vocabulary is graph, node, edge, route, version, inspector, problems, runtime, and YAML. Its color world uses graphite and slate surfaces, cold blue-gray canvas tones, blue for selection and actions, green for valid states, amber for warnings and gates, and red for failures or destructive actions.

The signature interaction is synchronized selection: the active node is clearly identifiable in Outline, on the graph, and in Inspector. Selection is the visual anchor for the entire workspace.

## Chosen direction

Use a three-panel IDE workspace:

1. A compact left navigator for flow-level configuration, versions, outline, and node creation.
2. A flexible center editor with Graph and YAML views.
3. A right Inspector for the selected node.
4. A collapsible Problems area associated with the editor rather than a competing full-height card.

This replaces dashboard-like cards with tool-window panels, the long undifferentiated metadata form with semantic groups, and scattered controls with a compact command bar. Canvas-first overlays and a multi-step wizard are rejected because they hide important state or slow experienced users.

## Workspace structure

The existing application shell and header remain. The flow page occupies the available viewport height and avoids document-level scrolling on desktop; each tool window manages its own overflow.

The command bar communicates context before actions. It shows the flow display name or `New flow`, canonical ID, version, and publication/editing status. Save is the primary action only while editing. Publish, request publication, create version, delete draft, and debug retain their existing permission and state rules. Views and fullscreen remain secondary compact controls.

The left and right panels use the same base surface as the center workspace with low-contrast separators. The design uses borders and small surface shifts rather than card shadows. A 4 px spacing base drives gaps and padding. Controls are compact but retain accessible target sizes and visible focus states.

## Left navigator

The left tool window contains four sections:

- `Flow` — identity and ownership fields.
- `Versions` — version selection and publication state.
- `Outline` — node navigation and synchronized selection.
- `Nodes` — the fixed library of available node types.

Only one section needs to be expanded at a time. Section headers show compact contextual summaries where useful, such as error count, node count, or active version. The structure must remain understandable without decorative icons.

Flow metadata is grouped instead of rendered as one continuous stack:

- Identity: coding agent, name, stable ID, description.
- Ownership: team, scope, platform, tags.
- Classification: flow kind and risk level.
- Routing: start node and failure node.
- Guards: missing-output, missing-mutation, and multirepository switches.

Required fields use consistent labels and concise helper or placeholder copy. Create mode emphasizes incomplete required metadata and save readiness. Edit mode preserves immutable ID behavior and adds version/publication context without changing the layout.

## Center editor

Graph and YAML remain persistent tabs in the center editor. The tab strip, direction control, Apply YAML action, and fullscreen control share one compact editor header. The graph canvas uses the existing React Flow behavior, node and edge types, connection routing, context menu, and readonly rules.

The canvas receives the largest share of the viewport. Chrome around it is visually quiet so nodes and routes dominate. Selection, focus, connection, and validation cues use semantic color rather than decorative accents.

## Inspector

The right tool window always describes the current selection. With no node selected, it shows a concise empty state that tells the user to select a node; flow metadata remains in the left navigator.

For a selected node, the header shows its title, stable ID, and node type. Inspector fields are organized into four tabs:

- `General` — identity, description, type-specific configuration, transitions, and retry policy.
- `Context` — input execution context and expected outputs.
- `Instruction` — the primary AI, gate, or shell instruction in a fill-height editor.
- `Runtime` — linked skills, subagents, model/session configuration, and other execution dependencies.

The implementation uses all four tabs. Existing fields move between tabs only at the presentation layer; no field is removed and no persistence behavior changes.

## Problems and status

Validation is presented as an IDE-style Problems panel below the center editor. The collapsed state shows a concise summary such as `0 problems` or an error count. Expanding it shows the existing validation messages in a scrollable list. Selecting a problem selects the related node only when the existing validation data already provides a reliable node identifier; new validation parsing is out of scope.

Validation success is quiet and green. Errors are readable and actionable without large success cards or decorative illustrations.

## Visual system

- Depth: borders and restrained same-hue surface shifts; no prominent shadows.
- Surfaces: application canvas, tool-window surface, inset controls, and floating overlay surface.
- Typography: existing application family; compact medium-weight labels, strong editor titles, and monospace IDs, versions, and YAML.
- Color: existing theme tokens only, extended through semantic flow-specific aliases when needed. Light and dark themes must remain equivalent in hierarchy.
- Radius: small on controls and modest on workspace shells; internal tool-window boundaries are visually continuous.
- Motion: fast hover, focus, tab, and collapse transitions without bounce.

## Component boundaries and data flow

`FlowEditor` remains the page orchestrator. `useFlowEditor` remains the only source of editor data and mutations. Presentational grouping may be extracted into focused components under `frontend/src/components/flow/`, but no API or backend change is required.

- Navigator selection calls existing flow/version/node callbacks.
- Canvas and Outline share `selectedNodeId`.
- Inspector mutations use existing update callbacks.
- Problems consume existing `validationErrors`.
- Command bar actions preserve existing permission and publication checks.

Panel visibility is local presentation state. Persisted panel sizes, drag-to-resize, new shortcuts, and changes to serialization are out of scope.

## Responsive and interaction states

Desktop is the primary IDE layout. At the existing narrow breakpoint, panels stack without horizontal page overflow, the center editor retains a useful minimum height, and tool-window bodies use content-driven height.

Editable, read-only, loading, empty graph, no selection, validation success, validation error, disabled action, hover, focus, and dark theme states must all be coherent. Native buttons and tabs remain keyboard reachable and keep accessible names.

## Acceptance criteria

1. Create and edit modes share one coherent IDE workspace and preserve their different action and identity rules.
2. Flow metadata is grouped into scannable sections with no field loss.
3. The selected node is synchronized between Outline, canvas, and Inspector.
4. Graph and YAML retain existing behavior, including Apply YAML and fullscreen.
5. Inspector has clear semantic grouping and a fill-height instruction editor.
6. Validation reads as a compact Problems area and preserves every existing message.
7. Existing save, publication, version, routing, readonly, and permission tests remain passing.
8. Focused frontend tests cover the new grouping, mode-specific context, panel visibility, and important empty/error states.
9. `npm run build` succeeds, and the page is manually checked at desktop and narrow widths in light and dark themes.

## Out of scope

- Backend, schema, serializer, validation-rule, permission, or publication changes.
- Drag-and-drop node creation.
- Persisted panel sizes or visibility.
- A step-by-step creation wizard.
- New global typography or a redesign of the application shell.
