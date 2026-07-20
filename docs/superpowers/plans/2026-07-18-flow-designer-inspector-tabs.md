# Flow Designer Inspector Tabs Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Split selected-node Inspector fields into Context, Config, and Instruction tabs and remove the unnecessary Node Library filter.

**Architecture:** Keep `NodeEditPanel` connected to the existing editor object and introduce only local presentation state for the active tab. Preserve form values by keeping section markup mounted and hiding inactive semantic groups with flow-specific CSS; reset the presentation state to Config when the selected node ID changes. Simplify `FlowNodeLibrary` back to a fixed five-action catalog.

**Tech Stack:** React 18, Ant Design Tabs, Vitest, Testing Library, CSS.

---

## File map

- Create `frontend/src/components/flow/NodeEditPanel.test.jsx`: verifies tab labels, default/reset behavior, and section assignment.
- Modify `frontend/src/components/flow/NodeEditPanel.jsx`: adds controlled tabs and semantic section groups.
- Modify `frontend/src/components/flow/FlowNodeLibrary.jsx`: removes filter state, input, and icon.
- Modify `frontend/src/components/flow/FlowNodeLibrary.test.jsx`: verifies the fixed catalog and add behavior.
- Modify `frontend/src/styles.css`: styles Inspector tabs and hides inactive section groups.

### Task 1: Remove the Node Library filter

**Files:**
- Modify: `frontend/src/components/flow/FlowNodeLibrary.test.jsx`
- Modify: `frontend/src/components/flow/FlowNodeLibrary.jsx`

- [ ] **Step 1: Replace the filter test with a failing fixed-catalog test**

Assert that all five add buttons render, `Filter node types…` is absent, and clicking `Add Human Approval Gate` calls `onAddNode('human_approval')`.

- [ ] **Step 2: Run the focused test and verify it fails**

Run: `cd frontend && npm run test:components -- src/components/flow/FlowNodeLibrary.test.jsx`

Expected: FAIL because the filter input still renders.

- [ ] **Step 3: Remove filter state and render `Object.entries(NODE_KIND_META)` directly**

Remove `useState`, Ant `Input`, and `SearchOutlined`. Keep the current button markup and readonly behavior.

- [ ] **Step 4: Re-run the focused test**

Expected: PASS, 2 tests.

### Task 2: Add selected-node Inspector tabs

**Files:**
- Create: `frontend/src/components/flow/NodeEditPanel.test.jsx`
- Modify: `frontend/src/components/flow/NodeEditPanel.jsx`
- Modify: `frontend/src/styles.css`

- [ ] **Step 1: Write failing tab-state tests**

Render an AI node with a complete editor fixture and assert:

- `Context`, `Config`, and `Instruction` tabs exist.
- `Config` is selected by default and the root content exposes `data-active-tab="config"`.
- Clicking `Instruction` changes the active key without losing the mounted instruction field.
- Rerendering with another selected node ID resets the active key to `config`.
- Semantic groups are labeled `context`, `config`, or `instruction` and Context includes both Execution context and Expected outputs.

- [ ] **Step 2: Run the test and verify missing tabs fail**

Run: `cd frontend && npm run test:components -- src/components/flow/NodeEditPanel.test.jsx`

Expected: FAIL because `NodeEditPanel` has no tabs.

- [ ] **Step 3: Add controlled Ant Design tabs and reset behavior**

Import `useEffect`, `useState`, and `Tabs`. Initialize `activeTab` to `config`; reset it in an effect keyed by `selectedNode.id`. Render tab items for Context, Config, and Instruction above the existing form stack.

- [ ] **Step 4: Assign existing fields to semantic groups**

- Context: Execution context and Expected outputs/modified artifacts.
- Config: identity fields, role, model/schema, retry, transitions, skills, and subagents.
- Instruction: AI instruction, gate instruction, or Bash commands.

Keep all groups mounted. Add an explicit instruction empty state for terminal nodes.

- [ ] **Step 5: Add flow-specific visibility and tab styling**

Hide inactive `.node-inspector-tab-group` elements based on the form stack's `data-active-tab`. Reuse project surface, border, text, and focus tokens; add no new colors.

- [ ] **Step 6: Run focused tests**

Run: `cd frontend && npm run test:components -- src/components/flow/NodeEditPanel.test.jsx src/components/flow/FlowNodeLibrary.test.jsx src/pages/FlowEditor.workspace.test.jsx`

Expected: all focused tests pass.

### Task 3: Verify and commit

**Files:**
- Modify: all files above plus the already-approved workspace proportion files.

- [ ] **Step 1: Run full verification**

Run: `cd frontend && npm test`

Expected: all Node and Vitest tests pass.

Run: `cd frontend && npm run lint`

Expected: zero errors; existing project warnings may remain.

Run: `cd frontend && npm run build`

Expected: production build succeeds.

- [ ] **Step 2: Inspect the final diff and commit**

```bash
git diff --check
git add frontend/src/components/flow/NodeEditPanel.jsx frontend/src/components/flow/NodeEditPanel.test.jsx frontend/src/components/flow/FlowNodeLibrary.jsx frontend/src/components/flow/FlowNodeLibrary.test.jsx frontend/src/styles.css frontend/src/styles.flowWorkspace.test.mjs docs/superpowers/plans/2026-07-18-flow-designer-inspector-tabs.md
git commit -m "ui(flow): organize inspector into tabs"
```
