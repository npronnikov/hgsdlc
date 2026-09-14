# Run Launch Attachments Composer Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the separate `Attached files` field on `/run-launch` with an integrated request composer that keeps the textarea, attachment action, file chips, count/size summary, and validation in one coherent field.

**Architecture:** Keep `feature_request` and `user_files` as independent Ant Design form values and preserve the existing API payload. An unnamed outer `Form.Item` supplies the visible `Feature request` label; nested `noStyle` items bind the textarea and upload control, while a small local upload-control component renders the tray and derives count/size from its controlled `fileList`. Existing validators remain unchanged; CSS provides the shared frame, chip layout, focus/error states, and narrow-screen wrapping.

**Tech Stack:** React 18, TypeScript 5.6, Ant Design 5, react-i18next, Vitest, Testing Library, CSS custom properties.

**Requirement update (2026-09-14):** The final implementation uses a white `var(--surface)`
textarea in the light theme, removes the permanent formats/limits hint, and labels the Russian
attachment action `Добавить вложение`. This update supersedes hint-related examples in the
original task breakdown below.

---

## Execution preflight

At plan-writing time the worktree contains an unrelated deletion of `docs/assistant-concept.md`.
Do not restore, stage, or commit that deletion. Before implementation, run `git status --short`
and preserve any other user changes. If isolation is desired, create it with the
`using-git-worktrees` skill before Task 1.

No backend, API, database, migration, or data-conversion changes are required. The current
`user_files` array and `feature_request` string remain the transport contract.

## File map

- Modify `frontend/src/domains/runtime/run-launch/ui/ParamsSection.tsx:11-157`:
  add the controlled attachment tray, count/size formatting, shared composer markup, and
  combined feedback without changing `userFilesValidator`.
- Modify `frontend/src/domains/runtime/run-launch/ui/ParamsSection.test.tsx:1-225`:
  cover the new DOM contract, absence of helper text, file summary, removal, accessibility, and preserved
  validation.
- Modify `frontend/src/shared/i18n/locales/en.json:1875-1885`:
  add tray action and summary strings and remove the obsolete English hint.
- Modify `frontend/src/shared/i18n/locales/ru.json:1877-1887`:
  add matching Russian strings and remove the obsolete Russian hint.
- Modify `frontend/src/styles/styles.css:4175-4194`:
  add Run Launch composer, tray, Upload-list chip, focus/error, and responsive rules using
  existing design tokens.
- Modify `frontend/src/styles/runLaunch.test.ts:15-25`:
  lock the key composer and 320 px wrapping CSS contract.

## Architectural decisions

- **Keep form fields independent:** visual grouping must not combine `feature_request` and
  `user_files` into a new DTO or local state object.
- **Keep validation unchanged:** `userFilesValidator`, `beforeUpload={() => false}`, absence of
  `maxCount`, accepted extensions, duplicate checks, UTF-8 checks, and Office magic checks remain
  the source of truth.
- **Use controlled Upload data:** the tray receives `fileList`/`onChange` from the nested
  `Form.Item`; count and size are derived on render, so there is no second React state to drift.
- **Use Ant Design removal semantics:** custom chip rendering calls `actions.remove()` from
  `Upload.itemRender`; it must not mutate the form array directly.
- **Avoid persistent helper copy:** formats, limits, and conversion rules are enforced by the
  existing validator but are not repeated as a permanent line under the composer.
- **Use local formatting:** a small `formatUserFilesTotal` helper belongs beside the component.
  Do not import `formatBytes` from the unrelated `platform/settings` domain or move that utility as
  part of this UI change.

## Exact localized copy

- English attachment action: `Attach`.
- Russian attachment action: `Добавить вложение`.
- No permanent formats/limits/conversion helper is rendered below the composer.

---

### Task 1: Lock the composer behavior with failing component tests

**Files:**

- Modify: `frontend/src/domains/runtime/run-launch/ui/ParamsSection.test.tsx:1-107`

- [ ] **Step 1: Add user-event and update the render contract test**

Import `userEvent` and replace the existing long-hint assertion with an absence assertion.
Assert that there is one visible `Feature request` label, no separate visible `Attached files`
label, and an accessible attachment trigger:

```tsx
import userEvent from '@testing-library/user-event';

it('renders one request composer without attachment helper text', () => {
  const { container } = renderSection();

  expect(screen.getByText('Feature request')).toBeInTheDocument();
  expect(screen.queryByText('Attached files')).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Attached files' })).toHaveTextContent('Attach');
  expect(screen.queryByText(/max 10 files/)).not.toBeInTheDocument();

  const composer = container.querySelector('.run-launch-request-composer')!;
  expect(composer).toContainElement(screen.getByRole('textbox', { name: 'Feature request' }));
});
```

- [ ] **Step 2: Add failing empty/selected summary and removal tests**

Use a 1.5 MB file so the expected summary is stable and readable:

```tsx
it('shows an empty attachment count inside the composer', () => {
  renderSection();
  expect(screen.getByText('0/10')).toBeInTheDocument();
});

it('shows selected files, total size, and removes a file through the chip action', async () => {
  const user = userEvent.setup();
  const { container, form } = renderSection();
  const file = new File(
    [new Uint8Array(1.5 * 1024 * 1024)],
    'requirements.md',
    { type: 'text/markdown' },
  );
  const input = container.querySelector<HTMLInputElement>('input[type="file"]')!;

  await user.upload(input, file);

  expect(await screen.findByText('requirements.md')).toBeInTheDocument();
  expect(screen.getByText('1/10 · 1.5 MB')).toBeInTheDocument();

  await user.click(screen.getByRole('button', { name: 'Remove requirements.md' }));

  await waitFor(() => expect(form().getFieldValue('user_files')).toEqual([]));
  expect(screen.getByText('0/10')).toBeInTheDocument();
});
```

- [ ] **Step 3: Extend the inline-error test to cover the shared frame**

After the current invalid UTF-8 upload assertion, verify that the single shared frame exposes the
error state, ARIA feedback is linked to the upload action, and the chosen file remains in the form:

```tsx
expect(container.querySelector('.run-launch-request-composer-item'))
  .toHaveClass('ant-form-item-with-help');
expect(screen.getByRole('button', { name: 'Attached files' }))
  .toHaveAttribute('aria-describedby', 'user_files_help');
expect(form().getFieldValue('user_files')).toEqual([
  expect.objectContaining({ name: 'notes.txt' }),
]);
```

Use Ant Design's aggregated `ant-form-item-with-help` state as the shared styling contract.

- [ ] **Step 4: Run the focused component test and confirm the new assertions fail**

Run:

```bash
cd frontend && npm test -- src/domains/runtime/run-launch/ui/ParamsSection.test.tsx
```

Expected: FAIL because `Attach`, `.run-launch-request-composer`, count/size summary,
chip removal label, and shared error marker are not implemented. Existing validator cases should
continue to pass.

---

### Task 2: Implement the controlled composer and localized text

**Files:**

- Modify: `frontend/src/domains/runtime/run-launch/ui/ParamsSection.tsx:11-157`
- Modify: `frontend/src/shared/i18n/locales/en.json:1875-1885`
- Modify: `frontend/src/shared/i18n/locales/ru.json:1877-1887`
- Test: `frontend/src/domains/runtime/run-launch/ui/ParamsSection.test.tsx`

**Depends on:** Task 1.

- [ ] **Step 1: Add exact i18n keys for actions and summaries**

Use these English entries:

```json
"fieldUserFiles": "Attached files",
"attachUserFiles": "Attach",
"removeUserFile": "Remove {{name}}",
"userFilesEmptySummary": "0/10",
"userFilesSummary": "{{count}}/10 · {{size}} MB"
```

Use the matching Russian entries:

```json
"fieldUserFiles": "Приложенные файлы",
"attachUserFiles": "Добавить вложение",
"removeUserFile": "Удалить {{name}}",
"userFilesEmptySummary": "0/10",
"userFilesSummary": "{{count}}/10 · {{size}} МБ"
```

Do not change validator error strings; tests and server-aligned behavior depend on them.

- [ ] **Step 2: Add deterministic total-size formatting**

Keep the helper local to `ParamsSection.tsx`; do not export it:

```tsx
function formatUserFilesTotal(files: UploadFile[], language: string): string | null {
  if (files.length === 0) return null;
  const totalBytes = files.reduce((sum, file) => sum + (file.size ?? 0), 0);
  const megabytes = totalBytes / USER_FILE_MAX_SIZE_BYTES * 5;
  const displayMegabytes = megabytes > 0 && megabytes < 0.1 ? 0.1 : megabytes;
  const locale = language.toLowerCase().startsWith('ru') ? 'ru-RU' : 'en-US';
  return new Intl.NumberFormat(locale, {
    minimumFractionDigits: 0,
    maximumFractionDigits: 1,
  }).format(displayMegabytes);
}
```

Prefer replacing the arithmetic with a dedicated constant for clarity:

```tsx
const BYTES_PER_MEGABYTE = 1024 * 1024;
const megabytes = totalBytes / BYTES_PER_MEGABYTE;
```

The final implementation must use the dedicated constant. A non-empty total below 0.1 MB is
displayed as `0.1 MB`/`0,1 МБ`; the validator still uses exact bytes.

- [ ] **Step 3: Add a controlled upload-tray component**

Extend imports with `CloseOutlined`, `FileTextOutlined`, and `type UploadProps`. Keep the control
in `ParamsSection.tsx` because it is specific to this single form and does not change the public
domain API.

Use this component boundary:

```tsx
interface UserFilesUploadControlProps {
  fileList?: UploadFile[];
  onChange?: UploadProps['onChange'];
}

function UserFilesUploadControl({
  fileList = [],
  onChange,
}: UserFilesUploadControlProps): JSX.Element {
  const { t, i18n } = useTranslation();
  const total = formatUserFilesTotal(fileList, i18n.resolvedLanguage || i18n.language);
  const summary = total === null
    ? t('runLaunch.userFilesEmptySummary')
    : t('runLaunch.userFilesSummary', { count: fileList.length, size: total });

  return (
    <div className="run-launch-request-composer-tray">
      <Upload
        multiple
        fileList={fileList}
        accept=".md,.txt,.json,.xml,.xsd,.yaml,.yml,.docx,.doc,.xlsx,.xls"
        beforeUpload={() => false}
        onChange={onChange}
        showUploadList={{ showPreviewIcon: false, showDownloadIcon: false }}
        itemRender={(_originNode, file, _files, actions) => (
          <span className="run-launch-request-file" title={file.name}>
            <FileTextOutlined aria-hidden />
            <span className="run-launch-request-file-name">{file.name}</span>
            <Button
              type="text"
              size="small"
              icon={<CloseOutlined />}
              aria-label={t('runLaunch.removeUserFile', { name: file.name })}
              onClick={() => actions.remove()}
            />
          </span>
        )}
      >
        <Button
          type="text"
          icon={<PaperClipOutlined />}
          aria-label={t('runLaunch.fieldUserFiles')}
        >
          {t('runLaunch.attachUserFiles')}
        </Button>
      </Upload>
      <span className="run-launch-request-composer-summary" aria-live="polite">
        {summary}
      </span>
    </div>
  );
}
```

Forward Ant Design's injected `id` and ARIA props from the custom upload control to both the
hidden file input and visible trigger. Render a visually hidden element with the matching help ID
so each nested field has a valid `aria-describedby` target; the outer item remains the visible
error presentation.

- [ ] **Step 4: Replace the two separate fields with one outer composer item**

Render both independent fields as nested `noStyle` items. Ant Design aggregates their visible
errors into the outer item, while each control retains its own validation and ARIA state:

```tsx
<Form.Item
  label={t('runLaunch.fieldFeatureRequest')}
  htmlFor="run-launch-feature-request"
  required
  className="run-launch-request-composer-item"
>
  <div className="run-launch-request-composer">
    <Form.Item
      name="feature_request"
      noStyle
      rules={[{ required: true, message: t('runLaunch.validationDescribeFeature') }]}
    >
      <FeatureRequestControl
        id="run-launch-feature-request"
        rows={6}
        placeholder={t('runLaunch.placeholderDescribeChange')}
      />
    </Form.Item>
    <Form.Item
      name="user_files"
      noStyle
      valuePropName="fileList"
      getValueFromEvent={normalizeUserFilesEvent}
      rules={[userFilesValidator(t)]}
    >
      <UserFilesUploadControl />
    </Form.Item>
  </div>
</Form.Item>
```

Keep the hidden `prev_user_files` field and its source-run `Tag` immediately after the composer.

- [ ] **Step 5: Run the focused test and make it pass without changing validation semantics**

Run:

```bash
cd frontend && npm test -- src/domains/runtime/run-launch/ui/ParamsSection.test.tsx
```

Expected: all `ParamsSection` tests PASS, including unsupported type, size, duplicate, UTF-8,
Office magic, inline error, selected file persistence, summary, and removal.

- [ ] **Step 6: Commit the behavioral change**

```bash
git add frontend/src/domains/runtime/run-launch/ui/ParamsSection.tsx \
  frontend/src/domains/runtime/run-launch/ui/ParamsSection.test.tsx \
  frontend/src/shared/i18n/locales/en.json \
  frontend/src/shared/i18n/locales/ru.json
git commit -m "ui(run-launch): integrate attachments into request composer"
```

Before committing, verify `git diff --cached --name-only` contains exactly those four files.

---

### Task 3: Add the shared-frame, chip, and responsive styling with CSS tests

**Files:**

- Modify: `frontend/src/styles/runLaunch.test.ts:15-25`
- Modify: `frontend/src/styles/styles.css:4175-4194`

**Depends on:** Task 2.

- [ ] **Step 1: Write failing CSS-contract tests**

Add focused assertions rather than snapshotting the whole stylesheet:

```tsx
it('renders request text and attachments as one bordered composer', () => {
  const composerRule = cssRule('.run-launch-request-composer');
  const trayRule = cssRule('.run-launch-request-composer-tray');

  expect(composerRule).toMatch(/border:\s*1px solid var\(--border\)/);
  expect(composerRule).toMatch(/overflow:\s*hidden/);
  expect(trayRule).toMatch(/border-top:\s*1px solid var\(--border\)/);
  expect(trayRule).toMatch(/flex-wrap:\s*wrap/);
  expect(css).not.toContain('.run-launch-request-composer-hint');
});

it('reflows attachment chips at narrow widths', () => {
  expect(css).toContain('@media (max-width: 560px)');
  expect(css).toContain('.run-launch-request-composer-tray');
  expect(css).toContain('.run-launch-request-composer-summary');
  expect(css).toContain('.run-launch-request-file-name');
});
```

- [ ] **Step 2: Run the CSS test and confirm it fails**

Run:

```bash
cd frontend && npm test -- src/styles/runLaunch.test.ts
```

Expected: FAIL because the composer selectors do not exist.

- [ ] **Step 3: Add token-based composer styles**

Place the rules next to the existing `.run-launch-section` form rules. Use this structure and
existing tokens; adjust only measurements required by the actual Ant Design DOM:

```css
.run-launch-request-composer-item .ant-form-item-control-input {
  min-height: 0;
}

.run-launch-request-composer {
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: var(--radius-md);
  background: var(--surface);
}

.run-launch-request-composer:focus-within {
  border-color: var(--border-strong);
  box-shadow: 0 0 0 2px var(--focus-ring-primary);
}

.run-launch-request-composer-item.ant-form-item-with-help .run-launch-request-composer {
  border-color: var(--danger) !important;
}

.run-launch-request-composer-item.ant-form-item-with-help .run-launch-request-composer:focus-within {
  box-shadow: 0 0 0 2px var(--focus-ring-danger);
}

.run-launch-request-composer .ant-input {
  display: block;
  border: 0 !important;
  border-radius: 0 !important;
  box-shadow: none !important;
  background: var(--surface) !important;
  resize: vertical;
}

.run-launch-request-composer-tray {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  min-height: 44px;
  padding: 6px 8px;
  border-top: 1px solid var(--border);
  background: var(--surface-2);
}

.run-launch-request-composer-tray .ant-upload-wrapper {
  display: flex;
  align-items: center;
  flex: 1 1 auto;
  flex-wrap: wrap;
  gap: 6px;
  min-width: 0;
}

.run-launch-request-composer-tray .ant-upload-list {
  display: flex;
  flex: 1 1 auto;
  flex-wrap: wrap;
  gap: 6px;
  margin: 0;
}

.run-launch-request-file {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 240px;
  padding: 3px 4px 3px 8px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--surface-inset);
  color: var(--text-secondary);
}

.run-launch-request-file-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.run-launch-request-composer-summary {
  flex: 0 0 auto;
  margin-left: auto;
  color: var(--text-muted);
  font-family: var(--font-mono);
  font-size: var(--fs-12);
  white-space: nowrap;
}

@media (max-width: 560px) {
  .run-launch-request-composer-tray .ant-upload-wrapper {
    flex-basis: 100%;
  }

  .run-launch-request-composer-summary {
    margin-left: 0;
  }

  .run-launch-request-file {
    max-width: 100%;
  }
}
```

Check the actual token name for focus and danger near the top of `styles.css`; use the existing
semantic variables rather than introducing new colors. Do not add a fixed height or internal
horizontal scrolling. Do not render a permanent helper line below `.run-launch-request-composer`.

- [ ] **Step 4: Run focused component and style tests**

Run:

```bash
cd frontend && npm test -- \
  src/domains/runtime/run-launch/ui/ParamsSection.test.tsx \
  src/styles/runLaunch.test.ts
```

Expected: both test files PASS.

- [ ] **Step 5: Commit the visual change**

```bash
git add frontend/src/styles/styles.css frontend/src/styles/runLaunch.test.ts
git commit -m "ui(run-launch): style attachments composer"
```

Before committing, verify `git diff --cached --name-only` contains exactly those two files.

---

### Task 4: Verify integration and perform visual QA

**Files:**

- Verify: `frontend/src/domains/runtime/run-launch/ui/ParamsSection.tsx`
- Verify: `frontend/src/domains/runtime/run-launch/ui/ParamsSection.test.tsx`
- Verify: `frontend/src/shared/i18n/locales/en.json`
- Verify: `frontend/src/shared/i18n/locales/ru.json`
- Verify: `frontend/src/styles/styles.css`
- Verify: `frontend/src/styles/runLaunch.test.ts`

**Depends on:** Tasks 1-3.

- [ ] **Step 1: Run the full frontend test suite**

```bash
cd frontend && npm test
```

Expected: Vitest exits with code 0 and reports no failed test files or tests.

- [ ] **Step 2: Run static validation and production compilation**

```bash
cd frontend && npm run typecheck
cd frontend && npm run lint
cd frontend && npm run build
```

Expected: all commands exit with code 0. Existing repository warnings must be reported exactly;
do not claim a clean run if lint or build fails outside the changed files.

- [ ] **Step 3: Verify the API contract remains unchanged**

Run the existing payload and action tests:

```bash
cd frontend && npm test -- \
  src/domains/runtime/run-launch/api/runLaunchApi.test.ts \
  src/domains/runtime/run-launch/hooks/useRunLaunchActions.test.tsx \
  src/domains/runtime/run-launch/hooks/useRunLaunchPrefill.composed.test.tsx
```

Expected: all tests PASS; `feature_request`, `user_files`, and `prev_user_files` behavior is
unchanged.

- [ ] **Step 4: Perform light/dark and narrow-width visual QA**

Open `http://localhost:5173/#/run-launch` and verify all of the following:

1. At desktop width, `Feature request` and the tray share one border; there is no second
   `Attached files` label.
2. No permanent formats, limits, or conversion hint appears below the bordered area.
3. Empty, one-file, multi-file, ten-file, and invalid-file states do not overlap the textarea.
4. Long file names ellipsize; the full name remains available and removal is keyboard-operable.
5. At 320 px, action, chips, and count/size wrap without horizontal scrolling.
6. The textarea uses a white surface in the light theme; light and dark themes preserve readable
   borders, focus, and danger states.
7. `Ctrl/Cmd+Enter` launch handling still works from the textarea because the existing form-level
   `onKeyDown` remains untouched.

- [ ] **Step 5: Inspect the final diff and repository state**

```bash
git diff development...HEAD -- frontend/src/domains/runtime/run-launch frontend/src/shared/i18n/locales frontend/src/styles
git status --short
```

Expected: only the planned frontend files and implementation commits are present. The unrelated
`docs/assistant-concept.md` deletion remains unstaged and untouched.

---

## Risks and mitigations

| Risk | Probability | Impact | Mitigation |
|---|---|---|---|
| Nested `Form.Item noStyle` loses or delays validation feedback | Medium | High | Render one explicit `Form.ErrorList` from current form errors and keep the existing invalid-file test asynchronous |
| Custom `Upload.itemRender` removal does not update the form | Medium | High | Call only `actions.remove()` and assert `form.getFieldValue('user_files')` becomes empty |
| Ant Design list wrappers break the tray flex layout | Medium | Medium | Inspect rendered DOM, scope selectors below `.run-launch-request-composer-tray`, and cover key rules in `runLaunch.test.ts` |
| Long filenames overflow at 320 px | Medium | Medium | Ellipsize filenames and perform explicit narrow-width QA |
| Shared error border does not update after async file validation | Medium | Medium | Use the outer Ant Design help state and assert the post-validation class/ARIA attributes |
| Count/size diverges from submitted files | Low | High | Derive both directly from controlled `fileList`; do not introduce local file state |
| Existing file caps are accidentally enforced with `maxCount` | Low | High | Preserve the no-`maxCount` comment and the test that validates an 11th file with a visible error |
| Changing global Ant Design styles affects other forms | Low | High | Prefix every new selector with `run-launch-request-`; do not edit global `.ant-upload` rules |

## Critical points

- Task 2 is the behavioral boundary: form binding, custom removal, error rendering, and summary
  must pass before styling starts.
- `userFilesValidator` and `createRun` are not refactoring targets. Any need to change either is a
  signal that the implementation has expanded beyond the approved design.
- The formats/limits/conversion helper must not be rendered below or inside the composer.

## Final acceptance criteria

- [ ] One visible `Feature request` field contains the textarea and attachment tray inside a shared frame.
- [ ] No separate visible `Attached files` field remains.
- [ ] No permanent formats/limits/conversion helper is rendered.
- [ ] Empty state shows `0/10`; selected state shows count and total MB.
- [ ] Each selected file is visible, ellipsizes safely, exposes its full name, and can be removed.
- [ ] Existing file types, caps, duplicate detection, UTF-8 checks, Office checks, and API payload remain unchanged.
- [ ] Focus and validation states apply to the shared composer in light and dark themes.
- [ ] The component remains usable without horizontal scrolling at 320 px.
- [ ] Focused tests, full `npm test`, `npm run typecheck`, `npm run lint`, and `npm run build` pass.
- [ ] Unrelated worktree changes are not staged or committed.
