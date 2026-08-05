# Hide Browser Takeover Pull Diff Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Hide `Pull Diff` during Browser Editor takeover while preserving its remote-diff refresh behavior during External IDE takeover.

**Architecture:** `GatePanel` remains responsible for interpreting the active takeover mode and derives an explicit `showPullDiff` presentation flag. `GateActionRail` renders the existing action only when that flag is true; no backend, API, or editor behavior changes.

**Tech Stack:** React 18, TypeScript, Ant Design, Vitest, Testing Library.

## Global Constraints

- `Pull Diff` is hidden when `activeTakeoverMode === 'local'`.
- `Pull Diff` remains visible when takeover is active and `activeTakeoverMode === 'ide'`.
- Backend fetch, takeover completion, and Code editor permissions remain unchanged.

---

### Task 1: Gate action visibility

**Files:**
- Modify: `frontend/src/domains/runtime/gate/ui/GateActionRail.tsx:25-48,70-100,144-148`
- Modify: `frontend/src/domains/runtime/gate/ui/GatePanel.tsx:160-180`
- Test: `frontend/src/domains/runtime/gate/ui/GateActionRail.test.tsx`
- Test: `frontend/src/domains/runtime/run-detail/ui/HumanGatePanel.actions.test.tsx`

**Interfaces:**
- Consumes: `activeTakeoverMode: string` and `isTakeoverInProgress: boolean` from `useGate()`.
- Produces: required `GateActionRailProps.showPullDiff: boolean`; the existing `onPullDiff: () => void` callback is unchanged.

- [x] **Step 1: Write failing component and integration tests**

Add `showPullDiff: false` to the `GateActionRail` base fixture and verify both literal visibility states:

```tsx
it('Browser Editor takeover скрывает Pull Diff', () => {
  render(<GateActionRail {...base} isTakeoverInProgress showPullDiff={false} />);
  expect(screen.queryByRole('button', { name: /Pull Diff/i })).not.toBeInTheDocument();
});

it('External IDE takeover показывает Pull Diff', () => {
  render(<GateActionRail {...base} isTakeoverInProgress showPullDiff />);
  expect(screen.getByRole('button', { name: /Pull Diff/i })).toBeInTheDocument();
});
```

In `HumanGatePanel.actions.test.tsx`, make the existing takeover-continue fixture explicit with `takeover_mode: 'ide'`, then add a Browser Editor case:

```tsx
it('Browser Editor takeover скрывает Pull Diff', async () => {
  mockGateApi({
    gate: baseGate({
      status: 'takeover_in_progress',
      payload: { user_instructions: 'Review.', takeover_mode: 'local', human_input_artifacts: [] },
    }),
    run: baseRun({ status: 'human_takeover' }),
  });
  render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
  await screen.findByText('src/a.js');
  expect(screen.queryByRole('button', { name: /Pull Diff/i })).not.toBeInTheDocument();
});
```

- [x] **Step 2: Run the focused tests and verify RED**

Run:

```bash
cd frontend && npm test -- --run src/domains/runtime/gate/ui/GateActionRail.test.tsx src/domains/runtime/run-detail/ui/HumanGatePanel.actions.test.tsx
```

Expected: FAIL because the current rail ignores `showPullDiff` and still renders `Pull Diff` for Browser Editor takeover.

- [x] **Step 3: Implement the minimal visibility flag**

Extend `GateActionRailProps`, destructure the flag, and render the action only when both the takeover and visibility conditions hold:

```tsx
showPullDiff: boolean;

{isTakeoverInProgress && showPullDiff && (
  <Button size="small" icon={<ReloadOutlined />} onClick={onPullDiff} loading={loading}>
    Pull Diff
  </Button>
)}
```

Derive the flag at the domain-aware parent boundary:

```tsx
<GateActionRail
  // existing props
  showPullDiff={isTakeoverInProgress && activeTakeoverMode === 'ide'}
  onPullDiff={refresh}
/>
```

- [x] **Step 4: Run focused verification and typecheck**

Run:

```bash
cd frontend && npm test -- --run src/domains/runtime/gate/ui/GateActionRail.test.tsx src/domains/runtime/run-detail/ui/HumanGatePanel.actions.test.tsx
cd frontend && npm run typecheck
```

Expected: both commands exit successfully with all selected tests passing and no TypeScript errors.

- [x] **Step 5: Commit the behavior change**

```bash
git add frontend/src/domains/runtime/gate/ui/GateActionRail.tsx \
  frontend/src/domains/runtime/gate/ui/GatePanel.tsx \
  frontend/src/domains/runtime/gate/ui/GateActionRail.test.tsx \
  frontend/src/domains/runtime/run-detail/ui/HumanGatePanel.actions.test.tsx \
  docs/superpowers/plans/2026-08-05-hide-browser-takeover-pull-diff.md
git commit -m "fix(takeover): hide pull diff in browser editor"
```
