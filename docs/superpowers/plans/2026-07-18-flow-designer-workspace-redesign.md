# Flow Designer Workspace Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the Flow Designer's two-card layout with a Run Console-style three-panel workspace containing a node library, outline, center Graph/YAML views, inspector, and validation panel.

**Architecture:** Keep `useFlowEditor` as the only editor state and mutation owner. Add two presentational flow components for library and outline, then let `FlowEditor` orchestrate shared selection, view visibility, and the existing graph/YAML/inspector behavior. Add flow-specific CSS that mirrors Run Console panel semantics without coupling the two pages.

**Tech Stack:** React 18, Ant Design 5, React Flow 11, Monaco Editor, Vitest, Testing Library, CSS custom properties.

---

## File map

- Create `frontend/src/components/flow/FlowNodeLibrary.jsx`: filtered node-type actions with readonly behavior.
- Create `frontend/src/components/flow/FlowNodeLibrary.test.jsx`: library rendering, filtering, add, and disabled tests.
- Create `frontend/src/components/flow/FlowOutline.jsx`: accessible node outline bound to shared selection.
- Create `frontend/src/components/flow/FlowOutline.test.jsx`: empty, active, and selection tests.
- Create `frontend/src/pages/FlowEditor.workspace.test.jsx`: integration coverage for Views, panel visibility, outline synchronization, and Graph/YAML switching.
- Modify `frontend/src/pages/FlowEditor.jsx`: compose the three-panel workspace and Run Console-style Views menu.
- Modify `frontend/src/styles.css`: full-height panel layout, panel internals, responsive behavior, and theme-safe states.

### Task 1: Node Library component

**Files:**
- Create: `frontend/src/components/flow/FlowNodeLibrary.jsx`
- Create: `frontend/src/components/flow/FlowNodeLibrary.test.jsx`
- Modify: `frontend/src/components/flow/FlowNode.jsx`

- [ ] **Step 1: Write the failing component tests**

```jsx
import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { FlowNodeLibrary } from './FlowNodeLibrary.jsx';

describe('FlowNodeLibrary', () => {
  it('filters node types and adds the selected type', () => {
    const onAddNode = vi.fn();
    render(<FlowNodeLibrary disabled={false} onAddNode={onAddNode} />);

    expect(screen.getAllByRole('button', { name: /add/i })).toHaveLength(5);
    fireEvent.change(screen.getByPlaceholderText('Filter node types…'), {
      target: { value: 'approval' },
    });
    expect(screen.getByRole('button', { name: 'Add Human Approval Gate' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add AI Executor' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Add Human Approval Gate' }));
    expect(onAddNode).toHaveBeenCalledWith('human_approval');
  });

  it('keeps node types visible but disables add actions in readonly mode', () => {
    render(<FlowNodeLibrary disabled onAddNode={vi.fn()} />);
    expect(screen.getByRole('button', { name: 'Add AI Executor' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Add Stop Flow' })).toBeDisabled();
  });
});
```

- [ ] **Step 2: Run the test and verify the missing component failure**

Run: `cd frontend && npm run test:components -- src/components/flow/FlowNodeLibrary.test.jsx`

Expected: FAIL because `FlowNodeLibrary.jsx` does not exist.

- [ ] **Step 3: Export reusable node metadata and implement the library**

Keep `NODE_KIND_META` exported from `FlowNode.jsx`, extend each entry with a short `description`, and create a component with this public interface:

```jsx
export function FlowNodeLibrary({ disabled, onAddNode }) {
  const [query, setQuery] = useState('');
  const entries = Object.entries(NODE_KIND_META).filter(([, meta]) =>
    `${meta.label} ${meta.description}`.toLowerCase().includes(query.trim().toLowerCase()),
  );

  return (
    <div className="flow-node-library">
      <Input
        allowClear
        size="small"
        prefix={<SearchOutlined />}
        placeholder="Filter node types…"
        value={query}
        onChange={(event) => setQuery(event.target.value)}
      />
      <div className="flow-node-library-list">
        {entries.map(([kind, meta]) => (
          <button
            key={kind}
            type="button"
            className={`flow-node-library-item ${meta.variant}`}
            disabled={disabled}
            aria-label={`Add ${meta.label}`}
            onClick={() => onAddNode(kind)}
          >
            <span className="flow-node-library-name">{meta.label}</span>
            <span className="flow-node-library-description">{meta.description}</span>
          </button>
        ))}
      </div>
    </div>
  );
}
```

Descriptions are: `Run an AI instruction`, `Execute a shell command`, `Collect human input`, `Require human approval`, and `End the workflow`.

- [ ] **Step 4: Run the focused test**

Run: `cd frontend && npm run test:components -- src/components/flow/FlowNodeLibrary.test.jsx`

Expected: PASS, 2 tests.

- [ ] **Step 5: Commit the component**

```bash
git add frontend/src/components/flow/FlowNode.jsx frontend/src/components/flow/FlowNodeLibrary.jsx frontend/src/components/flow/FlowNodeLibrary.test.jsx
git commit -m "feat(flow): add node library panel"
```

### Task 2: Flow Outline component

**Files:**
- Create: `frontend/src/components/flow/FlowOutline.jsx`
- Create: `frontend/src/components/flow/FlowOutline.test.jsx`

- [ ] **Step 1: Write the failing outline tests**

```jsx
import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { FlowOutline } from './FlowOutline.jsx';

const nodes = [
  { id: 'analyze', data: { title: 'Analyze request', nodeKind: 'ai' } },
  { id: 'approve', data: { title: 'Approve result', nodeKind: 'human_approval' } },
];

describe('FlowOutline', () => {
  it('shows node count, active selection, and selects a node', () => {
    const onSelectNode = vi.fn();
    render(<FlowOutline nodes={nodes} selectedNodeId="approve" onSelectNode={onSelectNode} />);

    expect(screen.getByText('2 nodes')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Select node approve' })).toHaveAttribute('aria-current', 'true');
    fireEvent.click(screen.getByRole('button', { name: 'Select node analyze' }));
    expect(onSelectNode).toHaveBeenCalledWith('analyze');
  });

  it('renders an explicit empty state', () => {
    render(<FlowOutline nodes={[]} selectedNodeId={null} onSelectNode={vi.fn()} />);
    expect(screen.getByText('No nodes in this flow.')).toBeInTheDocument();
  });
});
```

- [ ] **Step 2: Run the test and verify the missing component failure**

Run: `cd frontend && npm run test:components -- src/components/flow/FlowOutline.test.jsx`

Expected: FAIL because `FlowOutline.jsx` does not exist.

- [ ] **Step 3: Implement the accessible outline**

```jsx
import { NODE_KIND_META } from './FlowNode.jsx';

export function FlowOutline({ nodes, selectedNodeId, onSelectNode }) {
  return (
    <div className="flow-outline">
      <div className="flow-outline-count">{nodes.length} {nodes.length === 1 ? 'node' : 'nodes'}</div>
      {nodes.length === 0 ? (
        <div className="flow-panel-empty">No nodes in this flow.</div>
      ) : (
        <div className="flow-outline-list">
          {nodes.map((node) => {
            const meta = NODE_KIND_META[node.data?.nodeKind] || {};
            const active = node.id === selectedNodeId;
            return (
              <button
                key={node.id}
                type="button"
                className={`flow-outline-item${active ? ' is-active' : ''}`}
                aria-label={`Select node ${node.id}`}
                aria-current={active ? 'true' : undefined}
                onClick={() => onSelectNode(node.id)}
              >
                <span className={`flow-outline-kind ${meta.variant || ''}`} />
                <span className="flow-outline-copy">
                  <span className="flow-outline-title">{node.data?.title || node.id}</span>
                  <span className="flow-outline-id mono">{node.id}</span>
                </span>
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}
```

- [ ] **Step 4: Run the focused test**

Run: `cd frontend && npm run test:components -- src/components/flow/FlowOutline.test.jsx`

Expected: PASS, 2 tests.

- [ ] **Step 5: Commit the component**

```bash
git add frontend/src/components/flow/FlowOutline.jsx frontend/src/components/flow/FlowOutline.test.jsx
git commit -m "feat(flow): add synchronized node outline"
```

### Task 3: Compose the Run Console-style workspace

**Files:**
- Create: `frontend/src/pages/FlowEditor.workspace.test.jsx`
- Modify: `frontend/src/pages/FlowEditor.jsx`

- [ ] **Step 1: Write failing workspace integration tests**

Reuse the `reactflow`, Monaco, portal, fullscreen, and `useFlowEditor` mocks from `FlowEditor.publication.test.jsx`. Provide two nodes in `createEditorState` and assert:

```jsx
it('synchronizes outline selection and exposes Graph/YAML views', () => {
  const editor = createEditorState({ nodes: FLOW_NODES, selectedNodeId: 'approve' });
  useFlowEditorMock.mockReturnValue(editor);
  renderPage();

  expect(screen.getByRole('button', { name: 'Select node approve' })).toHaveAttribute('aria-current', 'true');
  fireEvent.click(screen.getByRole('button', { name: 'Select node analyze' }));
  expect(editor.setSelectedNodeId).toHaveBeenCalledWith('analyze');

  fireEvent.click(screen.getByText('YAML', { selector: '[role="tab"]' }));
  expect(editor.setShowYaml).toHaveBeenCalledWith(true);
});

it('uses Views to hide and restore workspace panels', async () => {
  useFlowEditorMock.mockReturnValue(createEditorState({ nodes: FLOW_NODES }));
  renderPage();

  fireEvent.click(screen.getByRole('button', { name: /Views/i }));
  fireEvent.click(await screen.findByText('Library'));
  expect(screen.queryByText('Filter node types…')).not.toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: /Views/i }));
  fireEvent.click(await screen.findByText('Library'));
  expect(screen.getByPlaceholderText('Filter node types…')).toBeInTheDocument();
});
```

- [ ] **Step 2: Run the integration test and verify it fails**

Run: `cd frontend && npm run test:components -- src/pages/FlowEditor.workspace.test.jsx`

Expected: FAIL because the workspace panels and Views menu are absent.

- [ ] **Step 3: Add local panel state and the Views menu**

Add imports for `Dropdown`, `DownOutlined`, `EyeInvisibleOutlined`, `EyeOutlined`, `FlowNodeLibrary`, and `FlowOutline`. Add local state:

```jsx
const [visiblePanels, setVisiblePanels] = useState(['library', 'outline', 'inspector', 'validation']);
const isPanelVisible = (key) => visiblePanels.includes(key);
const togglePanel = (key) => {
  setVisiblePanels((current) => (
    current.includes(key) ? current.filter((item) => item !== key) : [...current, key]
  ));
};
const viewsMenu = {
  items: PANEL_OPTIONS.map(({ key, label }) => ({
    key,
    icon: isPanelVisible(key) ? <EyeOutlined /> : <EyeInvisibleOutlined />,
    label: <span className={`flow-debugger-view-menu-label ${isPanelVisible(key) ? 'is-visible' : 'is-hidden'}`}>{label}</span>,
  })),
  onClick: ({ key }) => togglePanel(key),
};
```

Render `<Dropdown menu={viewsMenu}>` beside the existing header actions.

- [ ] **Step 4: Replace the two-column body with the three-panel composition**

Define `FlowWorkspacePanel` in `FlowEditor.jsx` as a page composition primitive:

```jsx
function FlowWorkspacePanel({ title, onHide, className = '', children }) {
  return (
    <Card className={`flow-workspace-panel ${className}`}>
      <div className="flow-debugger-panel-head">
        <Text strong style={{ fontSize: 12 }}>{title}</Text>
        <Button
          className="flow-debugger-hide-btn"
          type="text"
          size="small"
          icon={<EyeInvisibleOutlined />}
          onClick={onHide}
          title={`Hide ${title.toLowerCase()} panel`}
          aria-label={`Hide ${title.toLowerCase()} panel`}
        />
      </div>
      <div className="flow-workspace-panel-body">{children}</div>
    </Card>
  );
}
```

Replace `<div className="split-layout flow-editor-layout">` with `<div className="flow-editor-workspace">`. Add a conditional `flow-editor-left-column` containing `FlowNodeLibrary` and `FlowOutline`. Move the existing `flow-canvas-card-shell` block unchanged into `flow-editor-center-column`, then change its card class to `flow-editor-center-card` and its header to the Run Console panel-head treatment. Add a conditional `flow-editor-right-column`: move the existing `FlowMetaPanel`/`NodeEditPanel` conditional unchanged into the Inspector `FlowWorkspacePanel`, and move the existing validation success/list conditional unchanged into the Validation `FlowWorkspacePanel`.

Bind outline selection without introducing another state owner:

```jsx
const handleOutlineSelect = (nodeId) => {
  setSelectedNodeId(nodeId);
  setContextMenu(null);
};
```

Keep the React Flow context menu immediately after the graph inside `.flow-canvas`, and keep both existing modals after `.flow-editor-workspace` so publication and connection behavior are unchanged.

- [ ] **Step 5: Preserve YAML and graph control behavior**

Graph tab calls `setShowYaml(false)`, YAML tab prepares the existing editor value through the current effect and calls `setShowYaml(true)`. Keep `Apply YAML` conditional on `showYaml && isEditing`; keep direction controls conditional on `!showYaml`; keep fullscreen available in both center views.

- [ ] **Step 6: Run page tests**

Run: `cd frontend && npm run test:components -- src/pages/FlowEditor.workspace.test.jsx src/pages/FlowEditor.publication.test.jsx`

Expected: PASS for workspace and existing publication tests.

- [ ] **Step 7: Commit the page composition**

```bash
git add frontend/src/pages/FlowEditor.jsx frontend/src/pages/FlowEditor.workspace.test.jsx
git commit -m "ui(flow): compose three-panel designer workspace"
```

### Task 4: Apply project styling and responsive layout

**Files:**
- Modify: `frontend/src/styles.css`

- [ ] **Step 1: Add desktop workspace styles**

Add flow-specific styles beside the current flow editor block. Use existing tokens only:

```css
.flow-editor-workspace {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  gap: 12px;
  overflow: hidden;
}

.flow-editor-left-column {
  width: 264px;
  min-width: 264px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
}

.flow-editor-center-column {
  flex: 1 1 auto;
  min-width: 420px;
  min-height: 0;
}

.flow-editor-right-column {
  width: 340px;
  min-width: 340px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
}

.flow-workspace-panel,
.flow-editor-center-card {
  min-height: 0;
  display: flex;
  flex-direction: column;
}
```

Set Inspector to flex-grow, Validation and Outline to bounded scrollable sections, Node Library to flex-grow, and use `.flow-debugger-panel-head` plus `.flow-debugger-hide-btn` for matching Run Console controls. Inputs use `var(--surface-2)`, borders use `var(--border)`, selection uses `var(--surface-hover-strong-border)`, and focus uses `var(--primary)`.

- [ ] **Step 2: Add library and outline visual states**

Add explicit default, hover, focus-visible, active, and disabled selectors. Use a narrow left cue derived from existing node variants; do not add new raw palette colors. Ensure labels use `var(--text)`, descriptions and IDs use `var(--text-muted)`, and all buttons inherit the application font.

- [ ] **Step 3: Add responsive behavior**

At `@media (max-width: 1100px)`, switch `.flow-editor-workspace` to a scrolling column. Set side columns and center to `width: 100%`, `min-width: 0`, and `height: auto`; give the center card a `min-height: 480px`, library/outline a combined useful minimum height, and inspector a `min-height: 420px`. Keep fullscreen rules at `100vw` and `100dvh`.

- [ ] **Step 4: Run lint, focused tests, and production build**

Run:

```bash
cd frontend
npm run lint
npm run test:components -- src/components/flow/FlowNodeLibrary.test.jsx src/components/flow/FlowOutline.test.jsx src/pages/FlowEditor.workspace.test.jsx src/pages/FlowEditor.publication.test.jsx
npm run build
```

Expected: ESLint exits 0, all focused Vitest tests pass, and Vite finishes with `built in` output.

- [ ] **Step 5: Manually verify the local page**

Open a populated Flow Designer draft and verify: desktop three-column sizing; library filtering and add; readonly disabled actions; outline/canvas/inspector selection sync; Views hide/restore; Graph/YAML; Apply YAML; LR/TB; fullscreen; validation success/errors; 1100 px responsive stacking; light and dark themes.

- [ ] **Step 6: Commit styling and verification fixes**

```bash
git add frontend/src/styles.css frontend/src/components/flow frontend/src/pages/FlowEditor.jsx frontend/src/pages/FlowEditor.workspace.test.jsx
git commit -m "ui(flow): align designer workspace with run console"
```

## Final verification

- [ ] Run `cd frontend && npm run test:components -- src/components/flow/FlowNodeLibrary.test.jsx src/components/flow/FlowOutline.test.jsx src/pages/FlowEditor.workspace.test.jsx src/pages/FlowEditor.publication.test.jsx` and confirm all tests pass.
- [ ] Run `cd frontend && npm run build` and confirm Vite exits successfully.
- [ ] Run `git diff --check` and confirm no whitespace errors.
- [ ] Run `git status --short` and confirm only the user-provided untracked standalone HTML remains outside the implementation commits.
