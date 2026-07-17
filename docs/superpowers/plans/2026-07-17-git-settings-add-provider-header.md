# Git Settings Add Provider Header Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Move `Add SCM provider` into the Git Settings page header immediately before `Save` without changing provider modal behavior.

**Architecture:** Reuse the existing `HeaderActionsPortal` and its `Space` action group in `Settings.jsx`. A focused component test will verify both the header placement/order and the existing modal interaction before the section-level button is removed.

**Tech Stack:** React 18, Ant Design 5, Vitest, Testing Library

## Global Constraints

- Show `Add SCM provider` only while `Git Settings` is active.
- Render it as a secondary button before the primary `Save` button.
- Preserve the existing click handler, read-only disabled state, and provider modal behavior.
- Do not change provider CRUD, form saving, or other Settings sections.

---

### Task 1: Move the SCM provider action into the page header

**Files:**
- Modify: `frontend/src/pages/Settings.jsx:1198-1208,1409-1419`
- Test: `frontend/src/pages/Settings.bitbucket.test.jsx`

**Interfaces:**
- Consumes: `activeSection`, `openProviderModal()`, and `isReadOnlySettings` from the existing `Settings` component.
- Produces: A secondary `Add SCM provider` header button rendered before the existing primary `Save` button on Git Settings.

- [ ] **Step 1: Write the failing header-placement test**

Add this test after `renders configured SCM providers in Git settings`:

```jsx
it('renders Add SCM provider before Save in the Git settings header', async () => {
  const user = userEvent.setup();
  renderPage();

  await user.click(await screen.findByText('Git Settings'));

  const addProviderButton = screen.getByRole('button', { name: 'Add SCM provider' });
  const saveButton = screen.getByRole('button', { name: 'Save' });
  const headerActions = saveButton.closest('.ant-space');

  expect(headerActions).toContainElement(addProviderButton);
  expect([...headerActions.querySelectorAll('button')]).toEqual([addProviderButton, saveButton]);

  await user.click(addProviderButton);
  expect(screen.getByRole('dialog')).toHaveTextContent('Add SCM provider');
});
```

- [ ] **Step 2: Run the focused test and verify RED**

Run:

```bash
cd frontend && npm test -- Settings.bitbucket.test.jsx
```

Expected: the new test fails because the current section-level `Add SCM provider` button is not contained by the header `Space` that contains `Save`.

- [ ] **Step 3: Implement the minimal JSX move**

Add the conditional action before `Save` inside the existing header `Space`:

```jsx
{activeSection === 'Git Settings' && (
  <Button onClick={() => openProviderModal()} disabled={isReadOnlySettings}>Add SCM provider</Button>
)}
<Button type="primary" onClick={handleSave} loading={saving} disabled={isReadOnlySettings}>Save</Button>
```

Replace the SCM Providers section declaration with:

```jsx
<SettingSection
  title="SCM Providers"
  desc="Reusable provider credentials for projects and catalog publication."
>
```

- [ ] **Step 4: Run the focused test and verify GREEN**

Run:

```bash
cd frontend && npm test -- Settings.bitbucket.test.jsx
```

Expected: all tests in `Settings.bitbucket.test.jsx` pass, including the new placement and modal assertion.

- [ ] **Step 5: Run production verification**

Run:

```bash
cd frontend && npm run build
```

Expected: Vite exits with code 0 and produces the production bundle.

- [ ] **Step 6: Review and commit the implementation**

Run:

```bash
git diff --check
git diff -- frontend/src/pages/Settings.jsx frontend/src/pages/Settings.bitbucket.test.jsx
git add frontend/src/pages/Settings.jsx frontend/src/pages/Settings.bitbucket.test.jsx docs/superpowers/plans/2026-07-17-git-settings-add-provider-header.md
git commit -m "ui(settings): move scm provider action to header"
```

Expected: the diff contains only the focused test, the JSX move, and this implementation plan; the commit succeeds with the conventional commit message shown above.
