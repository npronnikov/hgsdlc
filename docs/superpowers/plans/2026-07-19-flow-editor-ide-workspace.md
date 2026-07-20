# Flow Editor IDE Workspace Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn `#/flows/create` and editable `#/flows/{id}` into a clearer, denser IDE-style workspace without changing flow data or behavior.

**Architecture:** Keep `FlowEditor` and `useFlowEditor` as the orchestration boundary. Refine four presentation areas: command context, grouped flow metadata, four-tab node inspector, and a collapsible Problems tool window below the center editor. Preserve all existing mutations, permission checks, and in-progress workspace changes.

**Tech Stack:** React 18, React Flow, Ant Design 5, Monaco Editor, Vitest, Testing Library, CSS, Node.js test runner.

---

## File map

- Modify `frontend/src/pages/FlowEditor.jsx`: workspace context and Problems tool window.
- Modify `frontend/src/pages/FlowEditor.workspace.test.jsx`: create/edit context and Problems behavior.
- Modify `frontend/src/components/flow/FlowMetaPanel.jsx`: semantic metadata groups.
- Create `frontend/src/components/flow/FlowMetaPanel.test.jsx`: grouping and mode coverage.
- Modify `frontend/src/components/flow/NodeEditPanel.jsx`: node identity and four inspector tabs.
- Modify `frontend/src/components/flow/NodeEditPanel.test.jsx`: inspector grouping coverage.
- Modify `frontend/src/styles.css`: IDE surfaces, density, Problems, and responsive rules.
- Modify `frontend/src/styles.flowWorkspace.test.mjs`: CSS contracts.

### Task 1: Contextual command bar

**Files:**
- Modify: `frontend/src/pages/FlowEditor.workspace.test.jsx`
- Modify: `frontend/src/pages/FlowEditor.jsx`

- [ ] **Step 1: Write failing create/edit context tests**

Add these expectations to route-specific page tests:

```jsx
expect(screen.getByText('New flow')).toBeInTheDocument();
expect(screen.getByText('Unsaved draft')).toBeInTheDocument();

expect(screen.getByText('My flow')).toBeInTheDocument();
expect(screen.getByText('my-flow@1.1')).toBeInTheDocument();
expect(screen.getByText('Editing draft')).toBeInTheDocument();
```

- [ ] **Step 2: Verify the test fails**

Run: `cd frontend && npm run test:components -- src/pages/FlowEditor.workspace.test.jsx`

Expected: FAIL because the context labels do not exist.

- [ ] **Step 3: Implement presentation-only workspace labels**

Derive and render before the existing header actions:

```jsx
const workspaceTitle = isCreateMode ? 'New flow' : (flowMeta.title || flowMeta.flowId || 'Flow');
const workspaceIdentity = isCreateMode ? 'Create mode' : `${flowMeta.flowId || 'flow'}@${flowVersionLabel}`;
const workspaceStatus = isCreateMode
  ? 'Unsaved draft'
  : isEditing ? 'Editing draft' : String(currentStatus || 'draft');

<div className="flow-command-context" aria-label="Flow workspace context">
  <span className="flow-command-title">{workspaceTitle}</span>
  <span className="flow-command-id mono">{workspaceIdentity}</span>
  <span className="flow-command-status">{workspaceStatus}</span>
</div>
```

Do not change existing action callbacks or permission conditions.

- [ ] **Step 4: Re-run the focused test**

Expected: PASS.

### Task 2: Semantic flow metadata groups

**Files:**
- Create: `frontend/src/components/flow/FlowMetaPanel.test.jsx`
- Modify: `frontend/src/components/flow/FlowMetaPanel.jsx`
- Modify: `frontend/src/styles.css`

- [ ] **Step 1: Write failing group and mode tests**

Use a minimal editor fixture and assert:

```jsx
for (const name of ['Identity', 'Ownership', 'Classification', 'Routing', 'Guards']) {
  expect(screen.getByRole('group', { name })).toBeInTheDocument();
}
expect(screen.getByLabelText('Flow ID')).toBeEnabled();
```

Rerender with `isCreateMode: false` and assert `Flow ID` is disabled and Publication is visible.

- [ ] **Step 2: Verify the new test fails**

Run: `cd frontend && npm run test:components -- src/components/flow/FlowMetaPanel.test.jsx`

Expected: FAIL because semantic groups do not exist.

- [ ] **Step 3: Add the local group primitive**

```jsx
function FlowMetaGroup({ title, description, children }) {
  return (
    <section className="flow-meta-group" role="group" aria-label={title}>
      <div className="flow-meta-group-heading">
        <Text strong>{title}</Text>
        <Text className="flow-meta-group-description">{description}</Text>
      </div>
      <div className="form-stack">{children}</div>
    </section>
  );
}
```

- [ ] **Step 4: Move existing fields without changing their bindings**

Use exactly these groups:

```jsx
<FlowMetaGroup title="Identity" description="Name and stable catalog identity">
  {/* Coding agent, Name, Flow ID, Description */}
</FlowMetaGroup>
<FlowMetaGroup title="Ownership" description="Ownership and reuse boundary">
  {/* Team code, Scope, Platform, Tags */}
</FlowMetaGroup>
<FlowMetaGroup title="Classification" description="Search and risk context">
  {/* Flow kind, Risk level, edit-only Publication */}
</FlowMetaGroup>
<FlowMetaGroup title="Routing" description="Entry and failure paths">
  {/* Start node, Failure node */}
</FlowMetaGroup>
<FlowMetaGroup title="Guards" description="Runtime integrity checks">
  {/* The three existing switches */}
</FlowMetaGroup>
```

Change only the visible label `ID Flow` to `Flow ID` and add `aria-label="Flow ID"`; preserve `flowMeta.flowId`, disabled rules, values, options, and callbacks.

- [ ] **Step 5: Style the groups**

```css
.flow-meta-panel { padding: 0; }
.flow-meta-group { padding: 12px; border-bottom: 1px solid var(--border); }
.flow-meta-group:last-child { border-bottom: 0; }
.flow-meta-group-heading { display: flex; flex-direction: column; gap: 2px; margin-bottom: 10px; }
.flow-meta-group-description { color: var(--text-muted); font-size: var(--fs-12); }
```

- [ ] **Step 6: Run metadata and workspace tests**

Run: `cd frontend && npm run test:components -- src/components/flow/FlowMetaPanel.test.jsx src/pages/FlowEditor.workspace.test.jsx`

Expected: PASS.

### Task 3: Four-tab node Inspector

**Files:**
- Modify: `frontend/src/components/flow/NodeEditPanel.test.jsx`
- Modify: `frontend/src/components/flow/NodeEditPanel.jsx`
- Modify: `frontend/src/styles.css`

- [ ] **Step 1: Write failing tab and identity expectations**

```jsx
expect(screen.getByRole('tab', { name: 'General' })).toHaveAttribute('aria-selected', 'true');
expect(screen.getByRole('tab', { name: 'Context' })).toBeInTheDocument();
expect(screen.getByRole('tab', { name: 'Instruction' })).toBeInTheDocument();
expect(screen.getByRole('tab', { name: 'Runtime' })).toBeInTheDocument();
expect(screen.getByText('analyze')).toBeInTheDocument();
expect(screen.getByText('AI Executor')).toBeInTheDocument();

fireEvent.click(screen.getByRole('tab', { name: 'Runtime' }));
expect(within(screen.getByTestId('node-inspector-tab-content')).getByText('Model (optional)')).toBeInTheDocument();
expect(within(screen.getByTestId('node-inspector-tab-content')).getByText('Skills')).toBeInTheDocument();
expect(within(screen.getByTestId('node-inspector-tab-content')).getByText('Subagents')).toBeInTheDocument();
```

- [ ] **Step 2: Verify the inspector test fails**

Run: `cd frontend && npm run test:components -- src/components/flow/NodeEditPanel.test.jsx`

Expected: FAIL because Config exists instead of General/Runtime.

- [ ] **Step 3: Implement identity and four controlled tabs**

```jsx
const NODE_TYPE_LABELS = {
  ai: 'AI Executor', command: 'Shell Command', human_input: 'Human Input Gate',
  human_approval: 'Human Approval Gate', terminal: 'Stop Flow',
};
const [activeTab, setActiveTab] = useState('general');
useEffect(() => setActiveTab('general'), [selectedNode?.id]);

<div className="node-inspector-heading">
  <Title level={5}>{selectedNodeTitle}</Title>
  <div className="node-inspector-meta">
    <span className="mono">{selectedNode?.id}</span>
    <span>{NODE_TYPE_LABELS[selectedNodeKind]}</span>
  </div>
</div>
<Tabs items={[
  { key: 'general', label: 'General' },
  { key: 'context', label: 'Context' },
  { key: 'instruction', label: 'Instruction' },
  { key: 'runtime', label: 'Runtime' },
]} />
```

- [ ] **Step 4: Reassign existing section markers**

Change only `data-inspector-tab-section` attributes:

- `general`: identity, role, retry, routing, transitions, and rework.
- `context`: execution context and expected outputs/mutations.
- `instruction`: AI, gate, command, and terminal instruction blocks.
- `runtime`: model/schema/session configuration, Skills, and Subagents.

At minimum, move Model and the two linked blocks from `config` to `runtime`. Keep every field mounted and preserve every callback.

- [ ] **Step 5: Extend visibility CSS**

```css
.node-inspector-tab-content[data-active-tab="context"] > [data-inspector-tab-section]:not([data-inspector-tab-section="context"]),
.node-inspector-tab-content[data-active-tab="general"] > [data-inspector-tab-section]:not([data-inspector-tab-section="general"]),
.node-inspector-tab-content[data-active-tab="instruction"] > [data-inspector-tab-section]:not([data-inspector-tab-section="instruction"]),
.node-inspector-tab-content[data-active-tab="runtime"] > [data-inspector-tab-section]:not([data-inspector-tab-section="runtime"]) { display: none; }
.node-inspector-heading h5 { margin: 0; }
.node-inspector-meta { display: flex; gap: 8px; color: var(--text-muted); font-size: var(--fs-12); }
```

- [ ] **Step 6: Run the inspector tests**

Expected: PASS.

### Task 4: Collapsible Problems tool window

**Files:**
- Modify: `frontend/src/pages/FlowEditor.workspace.test.jsx`
- Modify: `frontend/src/pages/FlowEditor.jsx`
- Modify: `frontend/src/styles.css`
- Modify: `frontend/src/styles.flowWorkspace.test.mjs`

- [ ] **Step 1: Write failing Problems tests**

```jsx
const problems = screen.getByRole('region', { name: 'Problems' });
expect(within(problems).getByText('0 problems')).toBeInTheDocument();
fireEvent.click(within(problems).getByRole('button', { name: 'Expand Problems' }));
expect(within(problems).getByText('No validation errors found.')).toBeInTheDocument();
```

Add an error fixture with two messages and assert `2 problems` plus both messages after expansion.

- [ ] **Step 2: Verify failure**

Run: `cd frontend && npm run test:components -- src/pages/FlowEditor.workspace.test.jsx`

Expected: FAIL because Validation is still a right card.

- [ ] **Step 3: Implement Problems below the center card**

Relabel `PANEL_OPTIONS.validation` to `Problems`, remove the right-column Validation card, and add:

```jsx
const [problemsExpanded, setProblemsExpanded] = useState(false);
const problemCount = validationErrors.length;
const problemsLabel = `${problemCount} ${problemCount === 1 ? 'problem' : 'problems'}`;

<section className={`flow-problems${problemsExpanded ? ' is-expanded' : ''}`} aria-label="Problems">
  <button
    type="button"
    className="flow-problems-bar"
    aria-label={`${problemsExpanded ? 'Collapse' : 'Expand'} Problems`}
    aria-expanded={problemsExpanded}
    onClick={() => setProblemsExpanded((value) => !value)}
  >
    <span>Problems</span><span>{problemsLabel}</span>
  </button>
  {problemsExpanded && (
    <div className="flow-problems-body">
      {problemCount === 0
        ? <div className="flow-validation-success">No validation errors found.</div>
        : <List dataSource={validationErrors} renderItem={(item) => <List.Item>{item}</List.Item>} />}
    </div>
  )}
</section>
```

Render it only while `isPanelVisible('validation')`. The right column now depends only on Inspector visibility.

- [ ] **Step 4: Add Problems layout**

```css
.flow-editor-center-column { display: flex; flex-direction: column; gap: 0; }
.flow-editor-center-card { flex: 1 1 auto; }
.flow-problems { flex: 0 0 auto; border: 1px solid var(--border); border-top: 0; background: var(--surface-1); }
.flow-problems-bar { width: 100%; min-height: 32px; padding: 0 10px; border: 0; background: transparent; color: var(--text-secondary); display: flex; align-items: center; justify-content: space-between; font: inherit; font-size: var(--fs-12); cursor: pointer; }
.flow-problems-body { max-height: 180px; overflow: auto; border-top: 1px solid var(--border); }
```

- [ ] **Step 5: Add the CSS contract**

```js
test('Flow Editor connects the editor and Problems as one tool window', () => {
  assert.match(css, /\.flow-editor-center-column\s*\{[^}]*display:\s*flex;[^}]*flex-direction:\s*column;/s);
  assert.match(css, /\.flow-editor-center-card\s*\{[^}]*flex:\s*1 1 auto;/s);
  assert.match(css, /\.flow-problems\s*\{[^}]*border:\s*1px solid var\(--border\);/s);
});
```

- [ ] **Step 6: Run page and CSS tests**

Run: `cd frontend && npm run test:components -- src/pages/FlowEditor.workspace.test.jsx && node --test src/styles.flowWorkspace.test.mjs`

Expected: PASS.

### Task 5: IDE visual system and responsive verification

**Files:**
- Modify: `frontend/src/styles.css`
- Modify: `frontend/src/styles.flowWorkspace.test.mjs`

- [ ] **Step 1: Add a failing compact-workspace CSS contract**

```js
test('Flow Editor uses continuous compact tool-window surfaces', () => {
  assert.match(css, /\.flow-editor-workspace\s*\{[^}]*gap:\s*8px;/s);
  assert.match(css, /\.flow-workspace-panel[^}]*box-shadow:\s*none;/s);
  assert.match(css, /\.flow-debugger-panel-head[^}]*min-height:\s*36px;/s);
});
```

- [ ] **Step 2: Verify failure**

Run: `cd frontend && node --test src/styles.flowWorkspace.test.mjs`

Expected: FAIL because current spacing is 12 px.

- [ ] **Step 3: Apply the approved visual checkpoint**

```text
Intent: developer editing a complex graph; dense, technical, calm.
Palette: existing slate/graphite surfaces, blue selection, green valid, amber warning/gate, red failure.
Depth: borders and restrained surface shifts, no card shadows.
Surfaces: app canvas -> tool window -> inset control -> overlay.
Typography: existing family, compact labels, monospace IDs and versions.
Spacing: 4 px base with 8/12/16 px steps.
```

Set workspace gap to 8 px, left/right widths to 272/360 px, panel headers to 36 px, remove flow-card shadows, use compact row padding, keep visible focus rings, and remove redundant inner canvas radius. Use only existing theme tokens.

- [ ] **Step 4: Preserve narrow behavior**

```css
@media (max-width: 1100px) {
  .flow-editor-workspace { overflow: visible; }
  .flow-editor-left-column,
  .flow-editor-right-column,
  .flow-editor-center-column { width: 100%; min-width: 0; height: auto; }
  .flow-editor-center-column { min-height: 620px; }
}
```

- [ ] **Step 5: Run focused verification**

Run: `cd frontend && node --test src/styles.flowWorkspace.test.mjs`

Expected: PASS.

Run: `cd frontend && npm run test:components -- src/pages/FlowEditor.workspace.test.jsx src/components/flow/FlowMetaPanel.test.jsx src/components/flow/NodeEditPanel.test.jsx`

Expected: PASS.

### Task 6: Full verification and commit

**Files:** all files listed above.

- [ ] **Step 1: Run full tests**

Run: `cd frontend && npm test`

Expected: all tests pass.

- [ ] **Step 2: Run lint and build**

Run: `cd frontend && npm run lint && npm run build`

Expected: zero lint errors and a successful production build.

- [ ] **Step 3: Manually verify both modes**

Inspect `#/flows/create` and an editable `#/flows/{id}` at desktop and narrow widths in light and dark themes. Verify navigator sections, synchronized node selection, Graph/YAML, Problems, Inspector tabs, fullscreen, and readonly states.

- [ ] **Step 4: Check scope and commit only this work**

```bash
git diff --check
git status --short
git add frontend/src/pages/FlowEditor.jsx frontend/src/pages/FlowEditor.workspace.test.jsx frontend/src/components/flow/FlowMetaPanel.jsx frontend/src/components/flow/FlowMetaPanel.test.jsx frontend/src/components/flow/NodeEditPanel.jsx frontend/src/components/flow/NodeEditPanel.test.jsx frontend/src/styles.css frontend/src/styles.flowWorkspace.test.mjs docs/superpowers/plans/2026-07-19-flow-editor-ide-workspace.md
git commit -m "ui(flow): refine editor as IDE workspace"
```

Before committing, inspect the staged diff and exclude unrelated user changes.
