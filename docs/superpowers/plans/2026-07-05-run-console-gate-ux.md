# Run-console / gate UX (3 части) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Три UX-изменения run-console: (A) вкладки Editable/Changes в human_input-гейте, (B) Code-вкладка read-only кроме human_takeover + дефолт дерево, (C) убрать дублирующую карточку Node instruction из ворот, авто-выбирать активную ноду, показать instruction в standalone-страницах гейта.

**Architecture:** Изменения фронтовые (React/AntD, Vitest). Общий `CodeChangesWorkbench` уже имеет переключатель панелей (`panel` state: changes/tree) и фильтр изменений по editable-путям (`visibleChanges`) — Часть A/B расширяют его. `GatePanel` рендерит воркбенч и карточку Node instruction; `RunCodeEditor` — Code-вкладку; `RunDetailView` — выбор ноды; `GateApproval`/`GateInput` — standalone-страницы.

**Tech Stack:** React + Vite (JSX, без TS), AntD, Vitest (`*.test.jsx`).

## Global Constraints

- Только frontend. Vitest подхватывает лишь `*.test.jsx` (`.test.js` молча пропускается).
- Часть A касается только `human_input`; `human_approval` — без переключателя (один список Changes).
- Часть B (read-only кроме `human_takeover`, дефолт tree) касается только Code-вкладки (`RunCodeEditor`); гейтовое submit-input редактирование не трогаем.
- Часть C: node instruction убрать из встроенного `GatePanel`; оставить в `NodeDetailPanel` (уже рендерит); показать в `GateApproval`/`GateInput`. Авто-выбор активной ноды не должен перетирать ручной выбор и не вызывать лишних ре-рендеров мемоизированных `LiveGraph`/`NodeDetailPanel`.
- Известные факты: `CodeChangesWorkbench` — `panel` state дефолт `'changes'`, опции строятся в `panelOptions` (`Changes (N)` + `Files` при `showFullTree`); `visibleChanges` фильтрует `wb.changes` по editable-путям через `matchesAnyEditablePath`. `RunCodeEditor` вычисляет `editMode = TERMINAL_STATUSES.includes(runStatus) ? 'readonly' : 'direct-save'` и передаёт `showFullTree`. `GatePanel` рендерит `<Card title="Node instruction">` (≈ строки 191-193) и `CodeChangesWorkbench` с `editablePaths={isInput ? editablePaths : null}`, `forms={isInput}`. Статус takeover — `run.status === 'human_takeover'`. Активная нода — `run.current_node_id`.

---

### Task 1 (Часть A): вкладки Editable / Changes в human_input-гейте

Deliverable: в `human_input`-гейте переключатель списков `[Editable | Changes]`, Editable по умолчанию и показывает только декларированные editable-артефакты; Changes — весь дифф. В `human_approval` переключателя нет.

**Files:**
- Modify: `frontend/src/components/code/CodeChangesWorkbench.jsx`
- Modify: `frontend/src/components/run/gate/GatePanel.jsx`
- Test: `frontend/src/components/code/CodeChangesWorkbench.test.jsx` (создать или дополнить)

**Interfaces:**
- Produces: `CodeChangesWorkbench` принимает новый проп `editableTab` (boolean, дефолт `false`). Когда `editableTab && Array.isArray(editablePaths)`: добавить опцию панели `{ label: 'Editable (N)', value: 'editable' }` первой и сделать её начальной; панель `editable` показывает `wb.changes.filter((c) => matchesAnyEditablePath(c.path, editablePaths))`, панель `changes` — весь `wb.changes`.

- [ ] **Step 1: Discovery — точная механика фильтра и панелей**

Прочитать `CodeChangesWorkbench.jsx`: как объявлен `filterPaths` (проп или производное от `editablePaths`/`actionPaths`), как `visibleChanges`/`hasFilter`/`changesCount` используются, и как `panel`/`panelOptions` управляют списком (`ChangedFilesList` vs `CodeFileTree`). Зафиксировать, чтобы новая опция `editable` встроилась в существующий механизм, не ломая текущее поведение (когда `editableTab=false` — всё как сейчас).

- [ ] **Step 2: Написать падающий тест**

`CodeChangesWorkbench.test.jsx`:
```jsx
// editableTab=true + editablePaths → есть таб 'Editable', он активен по умолчанию и показывает только editable-файлы;
// переключение на 'Changes' показывает все.
it('human_input: Editable по умолчанию показывает только editable-файлы, Changes — все', async () => {
  const dataSource = makeDataSource([
    { path: 'input/questionnaire.json', status: 'M' },
    { path: 'src/other.java', status: 'M' },
  ]);
  render(<CodeChangesWorkbench dataSource={dataSource} editableTab editablePaths={['input/questionnaire.json']} />);
  // Editable активна: виден questionnaire, не виден other
  expect(await screen.findByText('input/questionnaire.json')).toBeInTheDocument();
  expect(screen.queryByText('src/other.java')).not.toBeInTheDocument();
  // переключаемся на Changes → видны оба
  fireEvent.click(screen.getByText(/^Changes/));
  expect(await screen.findByText('src/other.java')).toBeInTheDocument();
});
it('без editableTab поведение не меняется (нет таба Editable)', async () => {
  const dataSource = makeDataSource([{ path: 'a.js', status: 'M' }]);
  render(<CodeChangesWorkbench dataSource={dataSource} />);
  expect(screen.queryByText(/^Editable/)).not.toBeInTheDocument();
});
```
`makeDataSource` — по образцу существующих тестов воркбенча (найти в `CodeChangesWorkbench.test.jsx`/`gateCodeDataSource.test.jsx`); точная форма dataSource — из Step 1.

- [ ] **Step 3: Запустить тест — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/CodeChangesWorkbench.test.jsx`
Expected: FAIL (нет таба Editable / фильтрация не переключается).

- [ ] **Step 4: Реализовать `editableTab` в `CodeChangesWorkbench.jsx`**

Добавить проп `editableTab = false`. В `panelOptions`: если `editableTab && Array.isArray(editablePaths) && editablePaths.length`, добавить `{ label: \`Editable (${editableCount})\`, value: 'editable' }` первой опцией. Начальное значение `panel` — `'editable'` в этом случае (иначе как сейчас `'changes'`). Для `panel === 'editable'` список = `wb.changes.filter((c) => matchesAnyEditablePath(c.path, editablePaths))`; для `'changes'` — весь `wb.changes` (НЕ применять editable-фильтр в режиме Changes). Сохранить текущее поведение при `editableTab=false`.

- [ ] **Step 5: Включить таб для human_input в `GatePanel.jsx`**

В `CodeChangesWorkbench` внутри `GatePanel` добавить `editableTab={isInput}`. `editablePaths={isInput ? editablePaths : null}` уже передаётся.

- [ ] **Step 6: Запустить тест + полный фронт-набор**

Run: `cd frontend && npx vitest run src/components/code/CodeChangesWorkbench.test.jsx && npm test`
Expected: PASS; полный набор зелёный.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/components/code/CodeChangesWorkbench.jsx frontend/src/components/run/gate/GatePanel.jsx frontend/src/components/code/CodeChangesWorkbench.test.jsx
git commit -m "feat(gate): human_input Editable/Changes tabs (editable by default)"
```

---

### Task 2 (Часть B): Code-вкладка read-only кроме human_takeover + дефолт tree + текст takeover

Deliverable: `RunCodeEditor` редактируем только при `human_takeover`, дефолтный вид — дерево; текст takeover упоминает редактирование кода.

**Files:**
- Modify: `frontend/src/components/run/RunCodeEditor.jsx`
- Modify: `frontend/src/components/code/CodeChangesWorkbench.jsx` (проп начального вида)
- Modify: `frontend/src/components/run/gate/GateTakeoverPanel.jsx` (текст)
- Test: `frontend/src/components/run/RunCodeEditor.test.jsx` (создать или дополнить)

**Interfaces:**
- Consumes: `CodeChangesWorkbench` `editMode`/`showFullTree` (существуют).
- Produces: `CodeChangesWorkbench` принимает `defaultPanel` (`'changes' | 'tree'`, дефолт `'changes'`) — начальное значение `panel` (если опция доступна). `RunCodeEditor` передаёт `defaultPanel="tree"` и `editMode`, вычисленный из статуса.

- [ ] **Step 1: Написать падающий тест `RunCodeEditor.test.jsx`**

```jsx
// editMode: human_takeover → 'direct-save'; иначе → 'readonly'.
it('Code редактируем только в human_takeover, иначе read-only', () => {
  const { rerender } = render(<RunCodeEditor runId="r1" runStatus="running" />);
  // воркбенч получил editMode='readonly' (проверяем через мок CodeChangesWorkbench, фиксирующий проп)
  expect(lastWorkbenchProps().editMode).toBe('readonly');
  rerender(<RunCodeEditor runId="r1" runStatus="human_takeover" />);
  expect(lastWorkbenchProps().editMode).toBe('direct-save');
});
it('Code-вкладка по умолчанию показывает дерево', () => {
  render(<RunCodeEditor runId="r1" runStatus="running" />);
  expect(lastWorkbenchProps().defaultPanel).toBe('tree');
});
```
Замокать `CodeChangesWorkbench` (`vi.mock('../../code/CodeChangesWorkbench.jsx', ...)`) с фиксацией последних пропов — по образцу существующих тестов, мокающих дочерние компоненты.

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/run/RunCodeEditor.test.jsx`
Expected: FAIL.

- [ ] **Step 3: Обновить `RunCodeEditor.jsx`**

Заменить вычисление `editMode` на: `const editMode = runStatus === 'human_takeover' ? 'direct-save' : 'readonly';`. Передать `defaultPanel="tree"` в `CodeChangesWorkbench`. `showFullTree` оставить `true`. (Поллинг обновления оставить как есть — read-only не мешает опросу.)

- [ ] **Step 4: Добавить `defaultPanel` в `CodeChangesWorkbench.jsx`**

Проп `defaultPanel = 'changes'`. Начальное значение `panel` брать из `defaultPanel`, если такая опция реально доступна (для `'tree'` — только при `showFullTree`); иначе fallback на `'changes'`. Не конфликтовать с `editableTab` из Task 1 (если оба заданы — приоритет у явного сценария; для Code-вкладки `editableTab` не передаётся, так что конфликта нет — задокументировать порядок: `editableTab` → `'editable'`, иначе `defaultPanel`).

- [ ] **Step 5: Поправить текст takeover в `GateTakeoverPanel.jsx`**

Найти описательный текст takeover (drawer body / config `title`/`description`) и дополнить формулировкой, что редактировать можно и в **коде**, не только в ветке (напр. добавить строку описания «Во время takeover можно редактировать файлы прямо в коде (Code-вкладка), не только в ветке.»). Точное место — по факту компонента.

- [ ] **Step 6: Запустить тест + полный набор**

Run: `cd frontend && npx vitest run src/components/run/RunCodeEditor.test.jsx && npm test`
Expected: PASS; полный набор зелёный.

- [ ] **Step 7: Commit**

```bash
git add frontend/src/components/run/RunCodeEditor.jsx frontend/src/components/code/CodeChangesWorkbench.jsx frontend/src/components/run/gate/GateTakeoverPanel.jsx frontend/src/components/run/RunCodeEditor.test.jsx
git commit -m "feat(code): Code tab read-only except human_takeover + default tree; takeover copy"
```

---

### Task 3 (Часть C): убрать Node instruction из ворот + авто-выбор активной ноды + показ в standalone

Deliverable: `GatePanel` не рендерит карточку «Node instruction»; при смене `current_node_id` авто-выбирается активная нода (ручной выбор сохраняется); `GateApproval`/`GateInput` показывают node instruction.

**Files:**
- Modify: `frontend/src/components/run/gate/GatePanel.jsx` (убрать карточку)
- Modify: `frontend/src/components/run/RunDetailView.jsx` (авто-выбор активной ноды)
- Modify: `frontend/src/pages/GateApproval.jsx`, `frontend/src/pages/GateInput.jsx` (показ instruction)
- Test: `frontend/src/components/run/RunDetailView.test.jsx` или существующий gate/panel тест (создать/дополнить)

**Interfaces:**
- Consumes: `run.current_node_id`, существующий `setSelectedNodeId` (RunDetailView), `userInstructions`/node instruction в GatePanel.

- [ ] **Step 1: Discovery — авто-выбор активной ноды и показ instruction в standalone**

Прочитать `RunDetailView.jsx`: как сейчас устанавливается `selectedNodeId` (колбэки клика по графу, сброс), и где взять `run.current_node_id`. Определить точку для эффекта авто-выбора: при изменении `run.current_node_id` вызывать `setSelectedNodeId(run.current_node_id)`, но не перетирать ручной выбор без смены активной ноды (напр. хранить `prevActiveNodeRef` и авто-выбирать только когда активная нода реально сменилась). Прочитать `GateApproval.jsx`/`GateInput.jsx`: где взять и как показать node instruction (payload `user_instructions` / node model) — есть ли уже поле для показа (не путать с полем ввода комментария апрувера).

- [ ] **Step 2: Написать падающий тест (авто-выбор активной ноды)**

В `RunDetailView.test.jsx` (или ближайшем): при рендере с `run.current_node_id = 'nodeA'` и последующем изменении на `'nodeB'` — `selectedNodeId` следует за активной нодой (проверить через видимый заголовок info-панели `Node: …` или проп, переданный в `NodeDetailPanel`-мок). Каркас — по образцу существующих тестов RunDetailView (найти).

- [ ] **Step 3: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/run/RunDetailView.test.jsx`
Expected: FAIL (нода не авто-выбирается).

- [ ] **Step 4: Реализовать авто-выбор в `RunDetailView.jsx`**

Добавить `useEffect`, следящий за `run?.current_node_id`; при его изменении (сравнение с `prevActiveNodeRef`) вызывать `setSelectedNodeId(run.current_node_id)` и обновлять реф. Не сбрасывать ручной выбор, когда активная нода не менялась. Использовать стабильные мемоизированные колбэки (не ломать мемоизацию `LiveGraph`/`NodeDetailPanel`).

- [ ] **Step 5: Убрать карточку Node instruction из `GatePanel.jsx`**

Удалить блок `<Card title="Node instruction">…</Card>` вместе с обёрткой (сайдбар-`Col`/стек), перестроив `Row`/`Col` так, чтобы основной воркбенч занял ширину (напр. основной `Col` на всю ширину). Убедиться, что `userInstructions` больше нигде в GatePanel не требуется (или оставить переменную неиспользуемой убрать во избежание lint-warning).

- [ ] **Step 6: Показать node instruction в `GateApproval.jsx` и `GateInput.jsx`**

Добавить отображение node instruction (read-only блок с `user_instructions`/instruction ноды) в обе standalone-страницы, если его там нет. Формулировка/место — по образцу существующего показа инструкций/полей на этих страницах (из Step 1). Не удалять существующий ввод комментария апрувера.

- [ ] **Step 7: Запустить тесты + полный набор**

Run: `cd frontend && npx vitest run src/components/run/RunDetailView.test.jsx && npm test`
Expected: PASS; полный набор зелёный. Lint: `npm run lint` — 0 errors.

- [ ] **Step 8: Commit**

```bash
git add frontend/src/components/run/gate/GatePanel.jsx frontend/src/components/run/RunDetailView.jsx frontend/src/pages/GateApproval.jsx frontend/src/pages/GateInput.jsx frontend/src/components/run/RunDetailView.test.jsx
git commit -m "feat(gate): drop node-instruction card from console gate; auto-select active node; show instruction on standalone gate pages"
```

---

## Self-Review

**Spec coverage:**
- Часть A (Editable/Changes tabs, human_input, editable по умолчанию) — Task 1. ✅
- Часть B (Code read-only кроме takeover, дефолт tree, текст takeover) — Task 2. ✅
- Часть C (убрать карточку из ворот, авто-выбор ноды, показ в standalone) — Task 3. ✅
- Границы (B только Code-вкладка; A только human_input; C оставляет NodeDetailPanel) — в Global Constraints и задачах. ✅
- YAGNI (без backend, без изменения submit-input, без объединения standalone) — соблюдено. ✅

**Placeholder scan:** Discovery-шаги (Task 1 Step 1 — механика filter/panel; Task 3 Step 1 — точки авто-выбора и показа instruction в standalone) намеренны: точные имена пропов (`filterPaths`) и место показа instruction определяются по существующему коду, как в предыдущих планах. Известные факты (panel state, visibleChanges, editMode-формула, current_node_id) даны вербатим. Каркасы тестов приведены; `makeDataSource`/моки — по образцу существующих тестов.

**Type consistency:** `editableTab` (boolean) вводится в Task 1 (CodeChangesWorkbench), передаётся из GatePanel; `defaultPanel` ('changes'|'tree') вводится в Task 2, передаётся из RunCodeEditor. Оба — новые пропы одного `CodeChangesWorkbench`, порядок приоритета (`editableTab`→'editable', иначе `defaultPanel`) задокументирован в Task 2 Step 4. `editMode` значения ('readonly'|'direct-save'|'buffered') — существующие. `setSelectedNodeId(nodeId)` — существующая сигнатура (Task 3).
