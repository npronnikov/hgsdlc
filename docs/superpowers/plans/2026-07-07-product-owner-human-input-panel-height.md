# Product Owner Human Input Panel Height Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Keep the Product Pipeline center panel at the standard compact height when a `PRODUCT_OWNER` opens a run whose current `human_input` gate is assigned to `TEAM_MEMBER`.

**Architecture:** Reuse the existing gate authorization decision in `ProductPipelineMvp.jsx` and only enable the full-height human-input layout when the current user can actually act on that gate. Lock the behavior with a page-level test so the layout class does not regress.

**Tech Stack:** React, Vitest, Testing Library, existing Product Pipeline page styles

---

### Task 1: Lock the broken layout scenario with a failing test

**Files:**
- Modify: `frontend/src/pages/ProductPipelineMvp.gateRole.test.jsx`
- Test: `frontend/src/pages/ProductPipelineMvp.gateRole.test.jsx`

- [ ] **Step 1: Write the failing test**

```jsx
it('keeps the run panel compact when the user cannot act on a team-member human-input gate', async () => {
  authState.user = { roles: ['PRODUCT_OWNER'] };
  mockApi('TEAM_MEMBER');

  const { container } = renderPage();

  await screen.findByText(/Waiting for team member input to continue/i);

  expect(container.querySelector('.vp-live-run-panel.is-human-input')).toBeNull();
  expect(container.querySelector('.vp-stage-center.is-human-input-gate')).toBeNull();
});
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd frontend && npx vitest run src/pages/ProductPipelineMvp.gateRole.test.jsx`
Expected: FAIL because the current page still applies `.is-human-input` and `.is-human-input-gate` for any `human_input` gate, even when the current user cannot act on it.

### Task 2: Apply the minimal authorization-aware layout fix

**Files:**
- Modify: `frontend/src/pages/ProductPipelineMvp.jsx`
- Test: `frontend/src/pages/ProductPipelineMvp.gateRole.test.jsx`

- [ ] **Step 1: Write minimal implementation**

```jsx
const showsInlineHumanInputPanel = hasHumanInputGate && canActOnCurrentGate;
```

Then use `showsInlineHumanInputPanel` instead of `hasHumanInputGate` when adding:
- `vp-live-run-panel is-human-input`
- `vp-stage-center ... is-human-input-gate`

- [ ] **Step 2: Run targeted test to verify it passes**

Run: `cd frontend && npx vitest run src/pages/ProductPipelineMvp.gateRole.test.jsx`
Expected: PASS

- [ ] **Step 3: Run one adjacent regression test**

Run: `cd frontend && npx vitest run src/pages/ProductPipelineMvp.runs.test.jsx`
Expected: PASS
