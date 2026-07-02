# Product Owner Catalog Read-Only Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Allow `PRODUCT_OWNER` to open rule and skill detail routes in read-only mode while preserving catalog mutation rights for platform operators only.

**Architecture:** The change stays in frontend routing. `RuleEditor` and `SkillEditor` already support a non-editing state when the user lacks catalog-management roles, so the implementation only needs to relax detail-route guards and verify that a product owner reaches those screens instead of being redirected.

**Tech Stack:** React, React Router, Vitest, Testing Library

---

### Task 1: Add route-access regression coverage

**Files:**
- Create: `frontend/src/App.productOwnerCatalogAccess.test.jsx`
- Modify: none
- Test: `frontend/src/App.productOwnerCatalogAccess.test.jsx`

- [ ] **Step 1: Write the failing test**

```jsx
it('lets product owner open rule and skill detail routes without redirecting to overview', async () => {
  window.location.hash = '#/rules/sample-rule';
  render(<App />);
  expect(await screen.findByText('Rule detail page')).toBeInTheDocument();
});
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd frontend && npx vitest run src/App.productOwnerCatalogAccess.test.jsx`
Expected: FAIL because `PRODUCT_OWNER` is redirected to `/overview`.

- [ ] **Step 3: Extend the same test file for both catalog types**

```jsx
it('lets product owner open skill detail routes without redirecting to overview', async () => {
  window.location.hash = '#/skills/sample-skill';
  render(<App />);
  expect(await screen.findByText('Skill detail page')).toBeInTheDocument();
});
```

- [ ] **Step 4: Re-run the focused test file**

Run: `cd frontend && npx vitest run src/App.productOwnerCatalogAccess.test.jsx`
Expected: FAIL for both routes until routing is updated.

### Task 2: Relax detail-route guards only

**Files:**
- Modify: `frontend/src/App.jsx`
- Test: `frontend/src/App.productOwnerCatalogAccess.test.jsx`

- [ ] **Step 1: Update the detail route guards**

```jsx
<Route path="rules/:ruleId" element={<RuleEditor />} />
<Route path="skills/:skillId" element={<SkillEditor />} />
```

- [ ] **Step 2: Keep create and direct editor routes restricted**

```jsx
<Route
  path="rules/create"
  element={(
    <RequireAnyRole roles={['ADMIN', 'FLOW_CONFIGURATOR']}>
      <RuleEditor />
    </RequireAnyRole>
  )}
/>
```

- [ ] **Step 3: Run the focused route test to verify green**

Run: `cd frontend && npx vitest run src/App.productOwnerCatalogAccess.test.jsx`
Expected: PASS

### Task 3: Verify no regression in read-only catalog behavior

**Files:**
- Modify: none
- Test: `frontend/src/pages/RuleEditor.publication.test.jsx`, `frontend/src/pages/SkillEditor.publication.test.jsx`

- [ ] **Step 1: Run existing catalog editor tests**

Run: `cd frontend && npx vitest run src/pages/RuleEditor.publication.test.jsx src/pages/SkillEditor.publication.test.jsx`
Expected: PASS

- [ ] **Step 2: Report results without committing**

```text
Route access verified for PRODUCT_OWNER.
Existing rule/skill editor publication tests still pass.
No commit created.
```
