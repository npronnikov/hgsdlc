    setPurgePreview(null);
    await load();
  } finally {
    setPurgeLoading(false);
  }
};
```

- [ ] **Step 5: Render a destructive confirmation modal with preview section**

```jsx
<Modal
  title="Delete Runs Older Than Date"
  open={purgeModalOpen}
  onCancel={closePurgeModal}
  footer={[
    <Button key="cancel" onClick={closePurgeModal}>Cancel</Button>,
    <Button key="preview" onClick={previewPurge} loading={previewLoading} disabled={!purgeCutoff}>
      Preview
    </Button>,
    <Button
      key="delete"
      danger
      type="primary"
      onClick={applyPurge}
      loading={purgeLoading}
      disabled={!purgePreview || purgePreview.candidate_run_count === 0}
    >
      Delete
    </Button>,
  ]}
>
  <DatePicker showTime value={purgeCutoff} onChange={setPurgeCutoff} />
  {purgePreview && (
    <Descriptions column={1} bordered size="small">
      <Descriptions.Item label="Runs to delete">{purgePreview.candidate_run_count}</Descriptions.Item>
      <Descriptions.Item label="Benchmark refs to delete">{purgePreview.benchmark_reference_count}</Descriptions.Item>
      <Descriptions.Item label="Workspace directories">{purgePreview.workspace_directory_count}</Descriptions.Item>
    </Descriptions>
  )}
</Modal>
```

- [ ] **Step 6: Build frontend to catch JSX/runtime errors**

Run: `cd frontend && npm run build`

Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/pages/RunConsole.jsx
git commit -m "feat(ui): add run bulk delete preview flow"
```

### Task 6: Full verification and regression pass

**Files:**
- Review: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupService.java`
- Review: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Review: `frontend/src/pages/RunConsole.jsx`

- [ ] **Step 1: Run focused backend tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunCleanupServiceTest" --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest" --tests "ru.hgd.sdlc.runtime.RunRepositoryTest"`

Expected: PASS.

- [ ] **Step 2: Run full backend test suite**

Run: `cd backend && ./gradlew test`

Expected: PASS.

- [ ] **Step 3: Run frontend production build**

Run: `cd frontend && npm run build`

Expected: PASS.

- [ ] **Step 4: Manual smoke checklist**

```text
1. Open Run Console list.
2. Click "Delete old runs".
3. Pick a cutoff date with known terminal runs.
4. Preview shows run / benchmark / workspace counts.
5. Confirm delete removes rows from list after refresh.
6. A run details page for a deleted run returns not found.
7. Benchmark screen does not show broken links for deleted benchmark refs.
```

- [ ] **Step 5: Commit verification-only adjustments if needed**

```bash
git add backend/src/main/java backend/src/test/java frontend/src/pages/RunConsole.jsx
git commit -m "test(runtime): verify bulk run purge flow"
```

## Self-Review

- Spec coverage: the plan covers manual-only purge, Run Console entry point, mandatory dry-run preview, backend orchestration, benchmark reference cleanup, and disk workspace deletion.
- Placeholder scan: no `TODO` / `TBD` placeholders remain; each task names exact files, commands, and expected outcomes.
- Type consistency: plan uses one request field name (`delete_before`), one command type (`PurgeRunsBeforeCommand`), and one backend service name (`RunCleanupService`) throughout.

Plan complete and saved to `docs/superpowers/plans/2026-05-31-run-retention-bulk-delete.md`. Two execution options:

**1. Subagent-Driven (recommended)** - I dispatch a fresh subagent per task, review between tasks, fast iteration

**2. Inline Execution** - Execute tasks in this session using executing-plans, batch execution with checkpoints

Which approach?