# Human Takeover Browser Editor Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** После успешного запуска Human Takeover в режиме Browser Editor открыть существующую вкладку Code в Run Console.

**Architecture:** `useGateActions` возвращает типизированный результат команды, `GatePanel` преобразует успешный результат в событие `onTakeoverStarted`, а владеющий состоянием вкладок `RunDetailView` решает, что режим `local` открывает `Code`. Ошибка API и режим `ide` не меняют навигацию.

**Tech Stack:** React 18, TypeScript, Vitest, Testing Library, Ant Design.

## Global Constraints

- Новое окно или вкладка браузера не создаётся.
- Формат backend API не изменяется.
- Вкладка переключается только после успешного ответа `/takeover/start` для режима `local`.
- При `ide` и при ошибке API активная вкладка не меняется.

---

### Task 1: Типизированный результат и событие успешного запуска takeover

**Files:**
- Modify: `frontend/src/domains/runtime/gate/model/types.ts`
- Modify: `frontend/src/domains/runtime/gate/hooks/useGateActions.ts`
- Modify: `frontend/src/domains/runtime/gate/ui/GatePanel.tsx`
- Test: `frontend/src/domains/runtime/run-detail/ui/HumanGatePanel.actions.test.tsx`

**Interfaces:**
- Produces: `StartTakeoverResult = { status: 'started'; mode: TakeoverStartMode } | { status: 'failed' }`.
- Produces: `GatePanelProps.onTakeoverStarted?: (result: { mode: TakeoverStartMode }) => void`.
- Preserves: payload `{ expected_gate_version, comment, takeover_mode }`.

- [x] **Step 1: Write the failing component tests**

Добавить успешный сценарий с `onTakeoverStarted`:

```tsx
const onTakeoverStarted = vi.fn();
render(<HumanGatePanel runId="run-1" gateId="gate-1" onTakeoverStarted={onTakeoverStarted} />);
// выбрать Browser Editor и подтвердить Start takeover
await waitFor(() => expect(onTakeoverStarted).toHaveBeenCalledWith({ mode: 'local' }));
```

Добавить ошибочный ответ `/takeover/start` и проверить:

```tsx
await waitFor(() => expect(state.takeoverStart).toBeTruthy());
expect(onTakeoverStarted).not.toHaveBeenCalled();
```

Изменение production-кода, которое должны ловить тесты: удаление события после успешной команды или вызов события в ветке ошибки.

- [x] **Step 2: Run tests to verify RED**

Run: `cd frontend && npm test -- --run src/domains/runtime/run-detail/ui/HumanGatePanel.actions.test.tsx`

Expected: FAIL, потому что `onTakeoverStarted` отсутствует в контракте и не вызывается.

- [x] **Step 3: Implement the typed result and event**

В `model/types.ts` определить:

```ts
export type StartTakeoverResult =
  | { status: 'started'; mode: TakeoverStartMode }
  | { status: 'failed' };
```

В `useGateActions.ts` изменить контракт на
`startTakeover: (mode?: TakeoverStartMode) => Promise<StartTakeoverResult>`, вернуть
`{ status: 'started', mode }` после успешного API-вызова и `{ status: 'failed' }` при
отсутствии идентификаторов или ошибке.

В `GatePanelProps` добавить событие и обработать подтверждение:

```tsx
onTakeoverStarted?: (result: { mode: TakeoverStartMode }) => void;

onSubmit={async () => {
  if (takeoverPanelMode === 'continue') {
    await continueTakeover();
    return;
  }
  const result = await startTakeover(takeoverStartMode);
  if (result.status === 'started') {
    onTakeoverStarted?.({ mode: result.mode });
  }
}}
```

- [x] **Step 4: Run tests to verify GREEN**

Run: `cd frontend && npm test -- --run src/domains/runtime/run-detail/ui/HumanGatePanel.actions.test.tsx`

Expected: PASS, включая успешный, ошибочный и существующие takeover-сценарии.

### Task 2: Навигация в принадлежащем ей контейнере Run Console

**Files:**
- Modify: `frontend/src/domains/runtime/run-console/ui/RunDetailView.tsx`
- Test: `frontend/src/domains/runtime/run-console/ui/RunDetailView.test.tsx`

**Interfaces:**
- Consumes: `GatePanelProps.onTakeoverStarted({ mode: TakeoverStartMode })` из Task 1.
- Preserves: `RunDetailView` остаётся единственным владельцем `centerTab`.

- [x] **Step 1: Write failing navigation tests**

Расширить mock `HumanGatePanel`, чтобы он вызывал callback кнопками `Start local takeover` и
`Start IDE takeover`. Для run со статусом `waiting_gate` и текущим human gate проверить:

```tsx
fireEvent.click(await screen.findByRole('button', { name: 'Start local takeover' }));
expect(await screen.findByText('Run code editor')).toBeInTheDocument();
```

В отдельном тесте вызвать `Start IDE takeover` и проверить, что `Run code editor` отсутствует,
а панель gate остаётся видимой. Эти тесты ловят игнорирование `local` и ошибочное переключение
при `ide`.

- [x] **Step 2: Run tests to verify RED**

Run: `cd frontend && npm test -- --run src/domains/runtime/run-console/ui/RunDetailView.test.tsx`

Expected: тест `local` FAIL, потому что `RunDetailView` ещё не передаёт обработчик события.

- [x] **Step 3: Implement owner-controlled navigation**

Передать в `HumanGatePanel`:

```tsx
onTakeoverStarted={({ mode }) => {
  if (mode === 'local') {
    setCenterTab('code');
  }
}}
```

- [x] **Step 4: Run focused tests to verify GREEN**

Run: `cd frontend && npm test -- --run src/domains/runtime/run-console/ui/RunDetailView.test.tsx`

Expected: PASS для `local`, `ide` и существующих тестов RunDetailView.

### Task 3: Полная проверка и коммит

**Files:**
- Verify: `frontend/src/domains/runtime/gate/**`
- Verify: `frontend/src/domains/runtime/run-detail/**`
- Verify: `frontend/src/domains/runtime/run-console/**`

**Interfaces:**
- Consumes: завершённые контракты и тесты Tasks 1–2.
- Produces: проверенный коммит в ветке `fix/human-takeover-browser-editor`.

- [x] **Step 1: Run the complete frontend test suite**

Run: `cd frontend && npm test -- --run`

Expected: exit code 0, no failed tests.

- [x] **Step 2: Run typecheck and production build**

Run: `cd frontend && npm run typecheck`, затем `cd frontend && npm run build`.

Expected: обе команды завершаются с exit code 0.

- [x] **Step 3: Check the final diff**

Run: `git diff --check`, `git status --short`, `git diff --stat`, `git diff`.

Expected: только файлы текущего исправления, без whitespace errors и посторонних изменений.

- [x] **Step 4: Commit the implementation**

Добавить перечисленные production/test-файлы и этот план, затем создать коммит:

```bash
git commit -m "fix(takeover): открывать браузерный редактор после запуска"
```
