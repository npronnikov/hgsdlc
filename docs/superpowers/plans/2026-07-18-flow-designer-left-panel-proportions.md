# Flow Designer Left Panel Proportions Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give Outline 64% and Node Library 36% of the Flow Designer left-column height on desktop while preserving content-driven responsive stacking.

**Architecture:** Keep the existing panel markup and change only the flow-specific flex contract. Add a source-level CSS regression test so future workspace styling cannot silently restore the previous library-heavy proportions.

**Tech Stack:** CSS flexbox, Node.js test runner.

---

## File map

- Create `frontend/src/styles.flowWorkspace.test.mjs`: verifies desktop and narrow-screen panel flex contracts.
- Modify `frontend/src/styles.css`: assigns the 36/64 desktop ratio and resets both panels at the responsive breakpoint.

### Task 1: Rebalance the left workspace column

**Files:**
- Create: `frontend/src/styles.flowWorkspace.test.mjs`
- Modify: `frontend/src/styles.css:2170-2180`
- Modify: `frontend/src/styles.css:9989-9994`

- [ ] **Step 1: Write the failing CSS contract test**

```js
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const css = readFileSync(new URL('./styles.css', import.meta.url), 'utf8');

test('Flow Designer gives Outline more height than Node Library on desktop', () => {
  assert.match(css, /\.flow-workspace-panel--library\s*\{[^}]*flex:\s*36 1 0;/s);
  assert.match(css, /\.flow-workspace-panel--outline\s*\{[^}]*flex:\s*64 1 0;/s);
});

test('Flow Designer restores content-driven panels at the narrow breakpoint', () => {
  assert.match(
    css,
    /@media \(max-width: 1100px\)[\s\S]*\.flow-workspace-panel--library,\s*\.flow-workspace-panel--outline[^}]*flex:\s*0 0 auto;/,
  );
});
```

- [ ] **Step 2: Run the test and verify the old proportions fail**

Run: `cd frontend && node --test src/styles.flowWorkspace.test.mjs`

Expected: FAIL because Library currently grows automatically and Outline uses `34%`.

- [ ] **Step 3: Implement the desktop and responsive flex contracts**

```css
.flow-workspace-panel--library {
  flex: 36 1 0;
}

.flow-workspace-panel--outline {
  flex: 64 1 0;
}

@media (max-width: 1100px) {
  .flow-workspace-panel--library,
  .flow-workspace-panel--outline {
    flex: 0 0 auto;
    min-height: 180px;
  }
}
```

- [ ] **Step 4: Run focused and full verification**

Run: `cd frontend && node --test src/styles.flowWorkspace.test.mjs`

Expected: PASS, 2 tests.

Run: `cd frontend && npm test && npm run build`

Expected: all tests and production build pass.

- [ ] **Step 5: Commit the implementation**

```bash
git add frontend/src/styles.flowWorkspace.test.mjs frontend/src/styles.css docs/superpowers/plans/2026-07-18-flow-designer-left-panel-proportions.md
git commit -m "ui(flow): rebalance left workspace panels"
```
