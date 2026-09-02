# Takeover Diff Display Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** После IDE takeover автоматически открыть первый изменённый файл как настоящий diff и не показывать ложное empty-state, пока содержимое diff загружается.

**Architecture:** REST-контракт остаётся неизменным. `gateCodeDataSource` приводит repo-relative `focus_file_path` к тому же workspace-relative пути, который используется в нормализованном списке изменений; общий `useCodeWorkbench` управляет race-safe состояниями загрузки и ошибки, а `FileEditorPane` отображает их раньше empty-state.

**Tech Stack:** React 18, TypeScript, Vitest, Testing Library, Ant Design, существующий `CodeChangesWorkbench`.

---

## File map

- `frontend/src/domains/runtime/code/api/gateCodeDataSource.ts` — нормализация gate API, включая focus path.
- `frontend/src/domains/runtime/code/api/gateCodeDataSource.test.ts` — unit-регрессия repo-relative focus path.
- `frontend/src/domains/runtime/run-detail/ui/HumanGatePanel.characterization.test.tsx` — интеграционная регрессия takeover auto-focus → Diff.
- `frontend/src/domains/runtime/code/hooks/useCodeWorkbench.ts` — lifecycle загрузки содержимого выбранного файла.
- `frontend/src/domains/runtime/code/hooks/useCodeWorkbench.test.ts` — RED/GREEN проверки pending/success/error.
- `frontend/src/domains/runtime/code/ui/CodeChangesWorkbench.tsx` — передача нового состояния правому pane.
- `frontend/src/domains/runtime/code/ui/FileEditorPane.tsx` — loading/error UI до ветки пустого diff.
- `frontend/src/domains/runtime/code/ui/FileEditorPane.test.tsx` — UI-регрессии loading/error/empty.

### Task 1: Normalize takeover focus path

**Files:**
- Modify: `frontend/src/domains/runtime/code/api/gateCodeDataSource.test.ts`
- Modify: `frontend/src/domains/runtime/run-detail/ui/HumanGatePanel.characterization.test.tsx`
- Modify: `frontend/src/domains/runtime/code/api/gateCodeDataSource.ts`

- [ ] **Step 1: Write the failing data-source test**

Добавить в `gateCodeDataSource.test.ts` сценарий, где backend отдаёт repo-relative focus и
workspace-relative changes:

```ts
it('normalizes repo-relative focus_file_path to the matching workspace path', async () => {
  vi.mocked(apiRequest).mockResolvedValueOnce({
    git_changes: [
      {
        repo_alias: 'repo',
        path: 'README.md',
        workspace_path: 'repo/README.md',
        status: 'modified',
      },
    ],
    git_summary: { files_changed: 1, added_lines: 1, removed_lines: 1 },
    focus_file_path: 'README.md',
  });

  const result = await createGateCodeDataSource('gate-1').loadChanges();

  expect(result.changes?.[0]?.path).toBe('repo/README.md');
  expect(result.focusFilePath).toBe('repo/README.md');
});
```

- [ ] **Step 2: Run the unit test and verify RED**

Run:

```bash
cd frontend && npm test -- src/domains/runtime/code/api/gateCodeDataSource.test.ts
```

Expected: FAIL because `focusFilePath` is still `README.md`.

- [ ] **Step 3: Write the failing gate integration test**

Добавить в `HumanGatePanel.characterization.test.tsx` takeover-сценарий с
`workspace_path: 'repo/README.md'`, `focus_file_path: 'README.md'`, status
`takeover_in_progress` и непустым diff-ответом. Проверка должна ждать именно DiffEditor:

```ts
it('IDE takeover auto-focuses a repo-prefixed modified file in Diff', async () => {
  const run = {
    run_id: 'run-1',
    status: 'human_takeover',
    ai_session_mode: 'shared_run_session',
    current_gate: {
      gate_id: 'gate-1',
      run_id: 'run-1',
      node_id: 'review',
      gate_kind: 'human_approval',
      status: 'takeover_in_progress',
      assignee_role: '',
      resource_version: 1,
      payload: { takeover_mode: 'ide', user_instructions: 'Review.' },
    },
  };
  const changes = {
    git_changes: [{
      repo_alias: 'repo',
      path: 'README.md',
      workspace_path: 'repo/README.md',
      status: 'modified',
      added: 1,
      removed: 1,
      is_binary: false,
    }],
    repositories: [{
      alias: 'repo',
      changes: [{
        repo_alias: 'repo',
        path: 'README.md',
        workspace_path: 'repo/README.md',
        status: 'modified',
        added: 1,
        removed: 1,
      }],
      files_changed: 1,
      added_lines: 1,
      removed_lines: 1,
    }],
    git_summary: { files_changed: 1, added_lines: 1, removed_lines: 1 },
    focus_file_path: 'README.md',
    review_base_head_sha: 'base',
    review_head_sha: 'head',
  };
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run-1') return run;
    if (path === '/gates/gate-1/changes') return changes;
    if (String(path).startsWith('/gates/gate-1/diff?')) {
      return { patch: '@@', original_content: '# Old', modified_content: '# New' };
    }
    throw new Error(`Unexpected API path: ${String(path)}`);
  });

  render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

  expect(await screen.findByTestId('monaco-diff-editor')).toBeInTheDocument();
  expect(
    vi.mocked(apiRequest).mock.calls.some(([path]) =>
      String(path).includes('path=repo%2FREADME.md'),
    ),
  ).toBe(true);
});
```

- [ ] **Step 4: Run the integration test and verify RED**

Run:

```bash
cd frontend && npm test -- src/domains/runtime/run-detail/ui/HumanGatePanel.characterization.test.tsx
```

Expected: FAIL because auto-focus opens repo-relative `README.md` as Source, not Diff.

- [ ] **Step 5: Implement focus normalization**

Добавить рядом с `createGateCodeDataSource` чистый helper:

```ts
function normalizeFocusFilePath(value: unknown, changes: CodeChange[]): string {
  const focusPath = String(value ?? '').trim();
  if (!focusPath) return '';
  return (
    changes.find((change) => change.path === focusPath)?.path ||
    changes.find((change) => change.repo_path === focusPath)?.path ||
    focusPath
  );
}
```

В `loadChanges()` сначала сохранить `const normalizedChanges = Array.from(byPath.values())`,
использовать его для `changes`, а `focusFilePath` вычислять так:

```ts
focusFilePath: normalizeFocusFilePath(data.focus_file_path, normalizedChanges),
```

Не менять run-scope path: если сопоставления нет, helper возвращает исходное значение.

- [ ] **Step 6: Run both tests and verify GREEN**

Run:

```bash
cd frontend && npm test -- \
  src/domains/runtime/code/api/gateCodeDataSource.test.ts \
  src/domains/runtime/run-detail/ui/HumanGatePanel.characterization.test.tsx
```

Expected: PASS.

- [ ] **Step 7: Commit Task 1**

```bash
git add \
  frontend/src/domains/runtime/code/api/gateCodeDataSource.ts \
  frontend/src/domains/runtime/code/api/gateCodeDataSource.test.ts \
  frontend/src/domains/runtime/run-detail/ui/HumanGatePanel.characterization.test.tsx
git commit -m "fix(gate): normalize takeover diff focus path"
```

### Task 2: Track selected-view loading and errors

**Files:**
- Modify: `frontend/src/domains/runtime/code/hooks/useCodeWorkbench.test.ts`
- Modify: `frontend/src/domains/runtime/code/hooks/useCodeWorkbench.ts`

- [ ] **Step 1: Write the failing pending-request test**

Import `waitFor` and add a deferred `loadDiff` test:

```ts
it('marks a selected diff as loading until the current request resolves', async () => {
  let resolveDiff!: (value: { patch: string; original_content: string; modified_content: string }) => void;
  vi.mocked(ds.loadDiff).mockImplementationOnce(
    () => new Promise((resolve) => { resolveDiff = resolve; }),
  );
  const { result } = renderHook(() => useCodeWorkbench({ dataSource: ds }));

  act(() => result.current.openDiff('README.md'));

  expect(result.current.viewLoading).toBe(true);
  expect(result.current.viewData).toBeNull();

  await act(async () => {
    resolveDiff({ patch: '@@', original_content: 'old', modified_content: 'new' });
  });
  expect(result.current.viewLoading).toBe(false);
  expect(result.current.viewData?.patch).toBe('@@');
});
```

- [ ] **Step 2: Write the failing error test**

```ts
it('exposes a load error separately from an empty diff', async () => {
  vi.mocked(ds.loadDiff).mockRejectedValueOnce(new Error('network down'));
  const { result } = renderHook(() => useCodeWorkbench({ dataSource: ds }));

  act(() => result.current.openDiff('README.md'));
  await waitFor(() => expect(result.current.viewLoading).toBe(false));

  expect(result.current.viewData).toBeNull();
  expect(result.current.viewError).toBe('network down');
});
```

- [ ] **Step 3: Run hook tests and verify RED**

Run:

```bash
cd frontend && npm test -- src/domains/runtime/code/hooks/useCodeWorkbench.test.ts
```

Expected: TypeScript/test failure because `viewLoading` and `viewError` do not exist.

- [ ] **Step 4: Implement race-safe lifecycle state**

В `UseCodeWorkbenchResult` добавить:

```ts
viewLoading: boolean;
viewError: string;
```

В hook state добавить:

```ts
const [viewLoading, setViewLoading] = useState(false);
const [viewError, setViewError] = useState('');
```

В начале `openDiff` и `openFile`, после увеличения `requestRef`, очистить старый результат:

```ts
setViewLoading(true);
setViewError('');
setViewData(null);
```

Обе promise-цепочки должны обновлять только актуальный request:

```ts
.then((data) => {
  if (reqId === requestRef.current) setViewData(data as DiffResult & FileData);
})
.catch((error: unknown) => {
  if (reqId === requestRef.current) {
    setViewData(null);
    setViewError((error as Error)?.message || 'Failed to load file');
  }
})
.finally(() => {
  if (reqId === requestRef.current) setViewLoading(false);
});
```

Сохранить существующий возвращаемый `Promise<void>` у `openFile`, а из hook return вернуть оба
новых поля.

- [ ] **Step 5: Run hook tests and verify GREEN**

Run:

```bash
cd frontend && npm test -- src/domains/runtime/code/hooks/useCodeWorkbench.test.ts
```

Expected: PASS.

- [ ] **Step 6: Commit Task 2**

```bash
git add \
  frontend/src/domains/runtime/code/hooks/useCodeWorkbench.ts \
  frontend/src/domains/runtime/code/hooks/useCodeWorkbench.test.ts
git commit -m "fix(code): track diff loading state"
```

### Task 3: Render loading and load errors before empty diff

**Files:**
- Modify: `frontend/src/domains/runtime/code/ui/FileEditorPane.test.tsx`
- Modify: `frontend/src/domains/runtime/code/ui/FileEditorPane.tsx`
- Modify: `frontend/src/domains/runtime/code/ui/CodeChangesWorkbench.tsx`

- [ ] **Step 1: Write the failing loading UI test**

Добавить в `FileEditorPane.test.tsx`:

```tsx
it('shows loading instead of the empty-diff message while content is pending', () => {
  render(
    <FileEditorPane
      {...base}
      viewMode="diff"
      viewData={null}
      viewLoading
    />,
  );

  expect(screen.getByText(/loading/i)).toBeInTheDocument();
  expect(screen.queryByText(/no changes in this file/i)).toBeNull();
});
```

- [ ] **Step 2: Write the failing error UI test**

```tsx
it('shows a load error instead of the empty-diff message', () => {
  render(
    <FileEditorPane
      {...base}
      viewMode="diff"
      viewData={null}
      viewError="network down"
    />,
  );

  expect(screen.getByText('network down')).toBeInTheDocument();
  expect(screen.queryByText(/no changes in this file/i)).toBeNull();
});
```

- [ ] **Step 3: Confirm the existing true-empty behavior**

Добавить контрольный тест без loading/error:

```tsx
it('keeps the empty-diff message after a successful empty response', () => {
  render(
    <FileEditorPane
      {...base}
      viewMode="diff"
      viewData={{ patch: '', original_content: '', modified_content: '' }}
    />,
  );

  expect(screen.getByText(/no changes in this file/i)).toBeInTheDocument();
});
```

- [ ] **Step 4: Run pane tests and verify RED**

Run:

```bash
cd frontend && npm test -- src/domains/runtime/code/ui/FileEditorPane.test.tsx
```

Expected: compile/test failure because `viewLoading` and `viewError` are not props.

- [ ] **Step 5: Implement loading/error rendering**

В `FileEditorPane.tsx` импортировать `Alert` и `Spin`, добавить optional props:

```ts
viewLoading?: boolean;
viewError?: string;
```

С default-значениями:

```ts
viewLoading = false,
viewError = '',
```

В body правого pane расположить состояния до form/source/diff:

```tsx
{!selectedPath ? (
  <DiffViewer mode="file" content={null} emptyText={t('code.selectFileToViewChanges')} />
) : viewLoading ? (
  <div role="status" style={{ height: '100%', display: 'grid', placeItems: 'center' }}>
    <Space direction="vertical" align="center">
      <Spin />
      <Text type="secondary">{t('common.loading')}</Text>
    </Space>
  </div>
) : viewError ? (
  <div style={{ padding: 16 }}>
    <Alert type="error" showIcon message={t('code.failedToLoadFile')} description={viewError} />
  </div>
) : isFormRecord ? (
  <FormArtifactEditor
    content={editable ? (editedContent ?? '') : (viewData?.content ?? '')}
    onChange={editable ? onEdit : undefined}
    readOnly={!editable}
  />
) : activeTab === 'preview' ? (
  <div style={{ padding: 12 }}>
    <FilePreview path={selectedPath} dataSource={dataSource} />
  </div>
```

Остальные существующие `source` и `diff` ветки остаются после показанного блока без изменения.

В `CodeChangesWorkbench.tsx` передать новые значения:

```tsx
viewLoading={wb.viewLoading}
viewError={wb.viewError}
```

- [ ] **Step 6: Run pane and workbench tests and verify GREEN**

Run:

```bash
cd frontend && npm test -- \
  src/domains/runtime/code/ui/FileEditorPane.test.tsx \
  src/domains/runtime/code/ui/CodeChangesWorkbench.test.tsx \
  src/domains/runtime/code/ui/CodeChangesWorkbench.gateCaps.test.tsx
```

Expected: PASS, including the true-empty control.

- [ ] **Step 7: Commit Task 3**

```bash
git add \
  frontend/src/domains/runtime/code/ui/FileEditorPane.tsx \
  frontend/src/domains/runtime/code/ui/FileEditorPane.test.tsx \
  frontend/src/domains/runtime/code/ui/CodeChangesWorkbench.tsx
git commit -m "fix(code): show takeover diff loading state"
```

### Task 4: Full verification and live regression check

**Files:**
- Verify only; no production edits expected.

- [ ] **Step 1: Run the focused regression suite**

```bash
cd frontend && npm test -- \
  src/domains/runtime/code/api/gateCodeDataSource.test.ts \
  src/domains/runtime/code/hooks/useCodeWorkbench.test.ts \
  src/domains/runtime/code/ui/FileEditorPane.test.tsx \
  src/domains/runtime/code/ui/CodeChangesWorkbench.test.tsx \
  src/domains/runtime/code/ui/CodeChangesWorkbench.gateCaps.test.tsx \
  src/domains/runtime/run-detail/ui/HumanGatePanel.characterization.test.tsx
```

Expected: all listed files PASS with no unhandled rejection or React warning.

- [ ] **Step 2: Run static verification**

```bash
cd frontend && npm run typecheck
cd frontend && npm run build
```

Expected: both commands exit 0.

- [ ] **Step 3: Recheck the real run in the local UI**

Open `/#/run-console?runId=3b69e2ef-1023-4fa9-a87a-911a6713a239`, select Gate and press
`Pull Diff`.

Expected:

- summary shows 2 changed files, +2/−2;
- `repo/README.md` auto-opens on Diff, not Source;
- while selecting `repo/docs/architecture.md`, the pane shows Loading rather than No changes;
- after the request completes, both original and modified headings are visible;
- a genuine successful empty diff still renders the normal empty message.

- [ ] **Step 4: Inspect the final diff and status**

```bash
git diff --check
git status --short
git log --oneline -4
```

Expected: no whitespace errors; only the planned source/test files plus pre-existing unrelated
user changes remain; the three implementation commits are present.
