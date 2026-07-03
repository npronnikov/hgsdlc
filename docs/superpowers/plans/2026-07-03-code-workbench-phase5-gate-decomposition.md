# Phase 5 — Декомпозиция гейт-обвязки (`components/run/gate/`) — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Разобрать монолит `HumanGatePanel.jsx` (~1930 строк) на набор мелких компонентов + хук состояния `useGate` в каталоге `frontend/src/components/run/gate/`, **строго сохранив поведение** (behavior-preserving рефакторинг). Итог: тонкий оркестратор `GatePanel.jsx` (workbench + action-rail), а `HumanGatePanel.jsx` превращается в реэкспорт для обратной совместимости импортов.

**Architecture:** Опирается на **Фазу 4** — гейт уже рендерит код-поверхность через `CodeChangesWorkbench` с `editMode='buffered'` и gate-расширениями (`viewedTracking`, `decorations`, `contextMenu`, `filterPaths`). В Фазе 5 из монолита выносятся:
- вся state-логика (загрузка run/gate/changes/diff, submit/approve/rework/takeover/chat, буферы) → хук `useGate`;
- визуальные обвязки вокруг workbench → компоненты `GateChat`, `GateTakeoverPanel`, `GateReworkPanel`, `GateActionRail`;
- сборка → тонкий `GatePanel`.

Извлечение идёт **по одному компоненту за задачу**, тесты остаются зелёными после каждого шага. `GatePanel` сохраняет пропы `{ runId, gateId, onResolved, compact }` и остаётся default-экспортом; `HumanGatePanel.jsx` реэкспортирует `GatePanel`, чтобы 4 существующих импорта не сломались.

**Tech Stack:** React + Vite + Ant Design + Monaco (frontend, JSX без TypeScript). Тесты: Vitest + Testing Library (`environment: jsdom`, `setupFiles: ['./src/test-setup.js']`, include `src/**/*.test.jsx`). API — через `apiRequest` из `frontend/src/api/request.js`.

**Спека:** `docs/superpowers/specs/2026-07-03-code-workbench-gate-unification-design.md` (это Фаза 5 из 5, раздел «Frontend — структура после декомпозиции» и «Anti-regression гейта»).

---

## Global Constraints

- Ветка работы ответвлена от `experimental` (`feature/code-workbench-gate-unification`). Мёржим в `experimental`. Фаза 5 стартует **после мёржа Фазы 4**.
- **Никаких новых npm-зависимостей** в Фазе 5 (декомпозиция без новых фич).
- **Никаких backend-изменений и Liquibase-миграций** в Фазе 5 — только фронтовый рефакторинг. Все endpoint-вызовы гейта сохраняются один-в-один (пути, методы, тела запросов).
- **Behavior-preserving:** ни один сценарий из чек-листа «Anti-regression гейта» (спека, раздел «Тестирование») не должен измениться. После каждого извлечения — полный прогон `src/components/run/`.
- Frontend-тесты: JSX без TypeScript, вызовы API мокаются на `../../api/request.js`; Monaco мокается на `@monaco-editor/react` (`default` → `<div data-testid="monaco-editor" />`, `DiffEditor` → `<div data-testid="monaco-diff-editor" />`); тема — на `../../theme/ThemeContext.jsx` (`useThemeMode: () => ({ isDark: false })`); auth — на `../../auth/AuthContext.jsx`.
- Все новые файлы — в `frontend/src/components/run/gate/`. Относительные импорты из `gate/` в общие модули поднимаются на уровень: `../../../api/request.js`, `../../../auth/AuthContext.jsx`, `../../../theme/ThemeContext.jsx`, `../../HumanFormViewer.jsx`, `../HeaderBreadcrumbChipsPortal.jsx` и т.п. (проверяй фактический уровень при написании импорта).
- Успешный ответ `apiRequest` уже развёрнут в `.data`; ошибка кидает `Error("code: message")`. Никакой доп. обработки формата в компонентах не добавляем.
- `pathSegments/normalizePath/matchesEditablePath/detectLanguage/formatRange/buildReworkInstruction/composeReworkInstruction/encodeBase64/shortSha/...` — чистые функции; при выносе их место — модуль `gate/gateUtils.js` (переиспользуется хуком и подпанелями).

### Точки сверки с Фазой 4 (SYNC-POINT)

Фаза 4 переводит гейт на `CodeChangesWorkbench` и вводит контракты `dataSource`/`capabilities` (спека, «Контракты интерфейсов»). Точные имена ниже — **репрезентативные**; перед реализацией сверься с фактическим кодом после мёржа Фазы 4 и поправь:

1. **`createGateCodeDataSource(gateId)`** — gate-адаптер (`loadChanges/loadTree/loadDiff/loadFile/loadRaw/submitBuffer`). Предполагаем, что он уже есть в `frontend/src/components/code/gateCodeDataSource.js` (или соседнем файле). `useGate` создаёт его и передаёт в workbench.
2. **`capabilities`-объект** для gate: `{ editMode: 'buffered', showFullTree: false, forms: true, preview: true, viewedTracking: true, decorations, contextMenu, filterPaths }`. `useGate` формирует его; подпанели (`GateReworkPanel`) поставляют `decorations`/`contextMenu`.
3. **Проп `CodeChangesWorkbench`, через который приходят gate-расширения** — предполагаем `capabilities` (объект). Если Фаза 4 назвала иначе (напр. отдельные пропы) — адаптируй сборку в `GatePanel`.
4. **Механизм передачи buffered-правок в submit** — предполагаем, что workbench отдаёт наружу dirty-буфер через колбэк `onBufferChange(editedByPath)` **или** через ref/`submitBuffer`. `useGate.submitInput` собирает изменённые артефакты из этого буфера. Точный механизм — из Фазы 4.
5. **Rework-декорации и контекстное меню** в Фазе 4 подаются в workbench как `capabilities.decorations` / `capabilities.contextMenu`. `GateReworkPanel` — владелец их вычисления; сверь сигнатуру `contextMenu(ctx) => Item[]` и формат `Decoration`.

Если Фаза 4 ещё **не** развела монолит на workbench (гейт остался со своим inline-Monaco), то Task 0 останавливает работу: Фаза 5 без Фазы 4 не выполнима — сначала мёржим Фазу 4.

---

## Файловая структура (Фаза 5)

**Создать:**
- `frontend/src/components/run/gate/gateUtils.js` — чистые хелперы (пути, base64, rework-инструкции, конфиг takeover-панели).
- `frontend/src/components/run/gate/useGate.js` — хук состояния гейта (загрузка + submit/approve/rework/takeover/chat + буферы).
- `frontend/src/components/run/gate/GateChat.jsx` — Drawer «Ask agent» (история + отправка).
- `frontend/src/components/run/gate/GateTakeoverPanel.jsx` — Drawer start/continue takeover + empty-diff состояние.
- `frontend/src/components/run/gate/GateReworkPanel.jsx` — Modal «Request Rework», Collapse-список запросов, декорации/контекстное меню, session policy.
- `frontend/src/components/run/gate/GateActionRail.jsx` — верхняя панель действий (Ask/Pull/Approve/Submit/Rework/Takeover) + approve/rework Drawer.
- `frontend/src/components/run/gate/GatePanel.jsx` — тонкий оркестратор.
- Тест-файлы (по задаче): `useGate.test.jsx`, `GateChat.test.jsx`, `GateTakeoverPanel.test.jsx`, `GateReworkPanel.test.jsx`, `GateActionRail.test.jsx`, `GatePanel.test.jsx`.

**Изменить:**
- `frontend/src/components/run/HumanGatePanel.jsx` — в конце превращается в реэкспорт `GatePanel`.
- `frontend/src/components/run/HumanGatePanel.test.jsx` — переносится/дополняется как `GatePanel.test.jsx` (или остаётся указывать на реэкспорт).

**Импорты `HumanGatePanel` (сохранить рабочими):**
- `frontend/src/components/run/RunDetailView.jsx` (`import HumanGatePanel from "./HumanGatePanel.jsx"`)
- `frontend/src/pages/HumanGate.jsx`
- `frontend/src/pages/FlowDebugger.jsx`
- `frontend/src/components/run/RunDetailView.test.jsx` (мокает `./HumanGatePanel.jsx`)

---

## Инвентаризация монолита (что куда уходит)

**Endpoint-вызовы (сохранить дословно) → `useGate`:**

| Действие | Вызов |
|---|---|
| refresh | `apiRequest('/runs/${runId}')`, затем `apiRequest('/gates/${gateId}/changes')` |
| diff | `apiRequest('/gates/${gateId}/diff?path=...&review_head_sha=...')` (через workbench-dataSource в Фазе 4) |
| approve | `POST /gates/${gateId}/approve` `{ expected_gate_version, comment, reviewed_artifact_version_ids: [] }` |
| rework | `POST /gates/${gateId}/request-rework` `{ expected_gate_version, comment, instruction, keep_changes, session_policy, reviewed_artifact_version_ids: [] }` |
| submit-input | `POST /gates/${gateId}/submit-input` `{ expected_gate_version, artifacts: [{ artifact_key, path, scope, content_base64 }], comment }` |
| takeover start | `POST /gates/${gateId}/takeover/start` `{ expected_gate_version, comment }` |
| takeover continue | `POST /gates/${gateId}/takeover/continue` `{ expected_gate_version, comment, expected_remote_head_sha, allow_unchanged_takeover }` |
| chat load | `GET /gates/${gateId}/chat` |
| ask | `POST /gates/${gateId}/ask` `{ question }` |

**State → `useGate`:** `run, gate, changes, summary, takeoverReview, viewedFiles, selectedPath, loading, loadingDiff, approveComment, reworkComment, reworkInstruction, takeoverComment, takeoverExpectedRemoteHeadSha, takeoverPanelMode, submitting, editedByPath, chatOpen, chatHistory, chatInput, chatLoading, reworkRequests, addRequestModalOpen, requestDraft, contextMenuState, keepChanges, reworkSessionPolicy` + все derived (`isInput/isApproval/canUseRework/effectiveKeepChanges/reworkMode/effectiveSessionPolicy/canSubmitRework/isTakeoverInProgress/canStartTakeover/canContinueTakeover/editableArtifacts/editablePaths/showTakeoverEmptyDiffState/...`).

**JSX-чанки → компоненты:**

| Чанк монолита (строки) | Целевой компонент |
|---|---|
| Drawer «Ask agent» (~1853-1925) + `openChat/sendChatMessage/chatBottomRef`-эффект | `GateChat` |
| Drawer takeover (~1771-1851) + empty-diff Empty (~1497-1510) + `TAKEOVER_PANEL_CONFIG`/`startTakeover/continueTakeover` | `GateTakeoverPanel` |
| Modal «Request Rework» (~1590-1624) + `reworkItems` Collapse (~1056-1080) + session policy блок в rework-Drawer + декорации + контекстное меню | `GateReworkPanel` |
| Summary-строка с кнопками (~1099-1161) + approve/rework Drawer (~1626-1769) | `GateActionRail` |
| Каркас страницы + `<CodeChangesWorkbench .../>` (после Фазы 4) + сборка подпанелей | `GatePanel` |

---

## Task 0: Убедиться в готовности Фазы 4 и закрепить characterization-тесты

**Первая задача — anti-regression фундамент.** До любой декомпозиции убеждаемся, что Фаза 4 в ветке и что поведенческие тесты покрывают approve/rework/takeover/chat/submit-input. Существующий `HumanGatePanel.test.jsx` покрывает только role-aware warnings (2 теста) — этого мало. Дополняем характеризацией **до** извлечения.

**Files:**
- Read: `frontend/src/components/run/HumanGatePanel.jsx`, `frontend/src/components/code/CodeChangesWorkbench.jsx`, gate-dataSource из Фазы 4.
- Modify: `frontend/src/components/run/HumanGatePanel.test.jsx` (дополнить сценариями).

**Interfaces:**
- Consumes: текущий default-экспорт `HumanGatePanel({ runId, gateId, onResolved, compact })`.
- Produces: набор зелёных характеризационных тестов, фиксирующих endpoint-контракты approve/rework/takeover/chat/submit.

- [ ] **Step 1: Проверить, что Фаза 4 смёржена (SYNC-POINT)**

Run: `grep -n "CodeChangesWorkbench\|createGateCodeDataSource\|capabilities\|editMode" frontend/src/components/run/HumanGatePanel.jsx`
Expected: гейт уже импортирует и рендерит `CodeChangesWorkbench` (Фаза 4). Если нет — **остановиться**: сначала выполнить Фазу 4. Зафиксировать в отчёте фактические имена `dataSource`-фабрики и способа подачи gate-расширений (SYNC-POINT из Global Constraints).

- [ ] **Step 2: Написать характеризационные тесты (approve / rework / submit-input / takeover / chat)**

Добавить в `HumanGatePanel.test.jsx` (мок `apiRequest` уже настроен). Тесты фиксируют **фактическое поведение** — пути, тела, порядок вызовов. Пример (репрезентативно; допиши под фактический DOM после Фазы 4):

```jsx
import { fireEvent, waitFor } from '@testing-library/react';

// Хелпер: пользователь-оператор, чтобы видеть все кнопки.
function operatorAuth() { authState.user = { roles: ['PLATFORM_OPERATOR'] }; }

function mockGate(overrides = {}) {
  const gate = {
    gate_id: 'gate-1', run_id: 'run-1', node_id: 'n1',
    gate_kind: 'human_approval', status: 'awaiting_decision',
    assignee_role: '', resource_version: 3,
    payload: { user_instructions: 'Review.', human_input_artifacts: [] },
    ...overrides.gate,
  };
  apiRequest.mockImplementation(async (path, opts) => {
    if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: gate };
    if (path === '/gates/gate-1/changes') return { git_changes: [], git_summary: {}, ... };
    if (path.startsWith('/gates/gate-1/diff')) return { original_content: '', modified_content: '', patch: '' };
    if (path === '/gates/gate-1/chat') return [];
    if (path === '/gates/gate-1/approve') return {};
    if (path === '/gates/gate-1/request-rework') return {};
    if (path === '/gates/gate-1/ask') return { answer: 'ok' };
    throw new Error(`unexpected ${path}`);
  });
}

it('approve отправляет expected_gate_version и comment', async () => {
  operatorAuth();
  mockGate();
  const onResolved = vi.fn();
  render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
  fireEvent.click(await screen.findByRole('button', { name: 'Approve' }));
  // ввод комментария в Drawer + подтверждение
  fireEvent.click(await screen.findByRole('button', { name: /^Approve$/ }));
  await waitFor(() => expect(apiRequest).toHaveBeenCalledWith(
    '/gates/gate-1/approve',
    expect.objectContaining({ method: 'POST' }),
  ));
  const body = JSON.parse(apiRequest.mock.calls.find((c) => c[0] === '/gates/gate-1/approve')[1].body);
  expect(body).toMatchObject({ expected_gate_version: 3, reviewed_artifact_version_ids: [] });
});

it('ask шлёт вопрос и добавляет ответ агента в историю', async () => {
  operatorAuth();
  mockGate();
  render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
  fireEvent.click(await screen.findByRole('button', { name: /Ask Agent/i }));
  fireEvent.change(await screen.findByPlaceholderText(/Ask about the changes/i), { target: { value: 'why?' } });
  fireEvent.click(screen.getByRole('button', { name: /^Send$/ }));
  await waitFor(() => expect(apiRequest).toHaveBeenCalledWith(
    '/gates/gate-1/ask', expect.objectContaining({ method: 'POST' }),
  ));
});
```

Аналогично добавить характеризацию:
- **rework**: `human_approval`, keep vs discard (Switch), `session_policy` (`shared_run_session` → фиксированная политика; `isolated_attempt_sessions` → селектор), тело `/request-rework`.
- **submit-input**: `human_input` с одним `human_input_artifacts` артефактом; правка → base64 в `content_base64` (мок `HumanFormViewer` как в текущем тесте).
- **takeover**: `canStartTakeover` (`awaiting_decision` + `waiting_gate`) → `/takeover/start`; `isTakeoverInProgress` → `/takeover/continue`; конфликт «no new commits» → `Modal.confirm` → повтор с `allow_unchanged_takeover: true`; empty-diff Empty-состояние.

- [ ] **Step 3: Запустить характеризацию — все зелёные на текущем монолите**

Run: `cd frontend && npx vitest run src/components/run/HumanGatePanel.test.jsx`
Expected: PASS. Эти тесты — **золотой эталон**: не меняем их асершены в ходе декомпозиции; после каждого извлечения они должны оставаться зелёными.

- [ ] **Step 4: Commit**

```bash
git add frontend/src/components/run/HumanGatePanel.test.jsx
git commit -m "test(gate): characterization tests for approve/rework/submit/takeover/chat before decomposition"
```

---

## Task 1: Вынести чистые хелперы в `gateUtils.js`

Извлечь чистые функции и константы (без React/state) в отдельный модуль — общий для хука и подпанелей. Поведение не меняется: монолит начинает импортировать их из `gate/gateUtils.js`.

**Files:**
- Create: `frontend/src/components/run/gate/gateUtils.js`
- Create: `frontend/src/components/run/gate/gateUtils.test.jsx`
- Modify: `frontend/src/components/run/HumanGatePanel.jsx` (импорт хелперов вместо локальных определений)

**Interfaces:**
- Produces (экспорты `gateUtils.js`): `encodeBase64`, `pathSegments`, `normalizePath`, `truncateMiddle`, `compactPathForHeader`, `shortSha`, `formatGateAssigneeRoleLabel`, `isNoNewTakeoverCommitsConflict`, `buildTree`, `matchesEditablePath`, `matchesAnyEditablePath`, `artifactEditablePath`, `detectLanguage`, `formatRange`, `buildReworkInstruction`, `composeReworkInstruction`, `resolveDiscardUnavailableReason`, `resolveReworkDiscardBlockedReason`, и константы `TAKEOVER_NO_NEW_COMMITS_CONFLICT`, `TAKEOVER_PANEL_CONFIG`, `STATUS_LABELS`, `DISCARD_DESTRUCTIVE_WARNING`, `EMPTY_REQUEST_DRAFT`, `resolvePortalContainer`.

- [ ] **Step 1: Написать тест на извлечённые хелперы**

Create `frontend/src/components/run/gate/gateUtils.test.jsx`:

```jsx
import { describe, it, expect } from 'vitest';
import {
  encodeBase64, normalizePath, matchesEditablePath, matchesAnyEditablePath,
  detectLanguage, formatRange, composeReworkInstruction, isNoNewTakeoverCommitsConflict,
  shortSha, formatGateAssigneeRoleLabel,
} from './gateUtils.js';

describe('gateUtils', () => {
  it('encodeBase64 UTF-8', () => {
    expect(encodeBase64('héllo')).toBe(btoa(String.fromCharCode(...new TextEncoder().encode('héllo'))));
  });
  it('normalizePath приводит слеши', () => {
    expect(normalizePath('a\\b\\c')).toBe('a/b/c');
  });
  it('matchesEditablePath по суффиксу', () => {
    expect(matchesEditablePath('project/docs/plan.md', 'docs/plan.md')).toBe(true);
    expect(matchesAnyEditablePath('project/docs/plan.md', ['docs/plan.md'])).toBe(true);
  });
  it('detectLanguage по расширению', () => {
    expect(detectLanguage('x.md')).toBe('markdown');
    expect(detectLanguage('x.java')).toBe('java');
    expect(detectLanguage('x.unknown')).toBe('plaintext');
  });
  it('formatRange', () => {
    expect(formatRange({ startLineNumber: 1, startColumn: 2, endLineNumber: 3, endColumn: 4 }))
      .toBe('L1:C2 - L3:C4');
  });
  it('composeReworkInstruction склеивает ручную и списочную', () => {
    const out = composeReworkInstruction('manual', [{ path: 'a', scope: 'file', instruction: 'fix' }]);
    expect(out).toMatch(/manual/);
    expect(out).toMatch(/fix/);
  });
  it('isNoNewTakeoverCommitsConflict', () => {
    expect(isNoNewTakeoverCommitsConflict(new Error('conflict: Takeover branch has no new commits to continue'))).toBe(true);
  });
  it('shortSha / formatGateAssigneeRoleLabel', () => {
    expect(shortSha('abcdef0123456789')).toBe('abcdef0123');
    expect(formatGateAssigneeRoleLabel('PRODUCT_OWNER')).toBe('Product Owner');
    expect(formatGateAssigneeRoleLabel('TEAM_MEMBER')).toBe('Team Member');
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/run/gate/gateUtils.test.jsx`
Expected: FAIL — `gate/gateUtils.js` не существует.

- [ ] **Step 3: Создать `gateUtils.js`**

Скопировать в `frontend/src/components/run/gate/gateUtils.js` **дословно** тела функций/констант из `HumanGatePanel.jsx` (строки ~49-310: `TAKEOVER_NO_NEW_COMMITS_CONFLICT`, `TAKEOVER_PANEL_CONFIG`, `encodeBase64`, `pathSegments`, `normalizePath`, `truncateMiddle`, `compactPathForHeader`, `shortSha`, `formatGateAssigneeRoleLabel`, `isNoNewTakeoverCommitsConflict`, `buildTree`, `STATUS_LABELS`, `DISCARD_DESTRUCTIVE_WARNING`, `matchesEditablePath`, `matchesAnyEditablePath`, `artifactEditablePath`, `detectLanguage`, `formatRange`, `buildReworkInstruction`, `composeReworkInstruction`, `resolveDiscardUnavailableReason`, `resolveReworkDiscardBlockedReason`, `EMPTY_REQUEST_DRAFT`, `resolvePortalContainer`). Каждую задекларировать через `export`. Ничего не переписывать — только вынести.

- [ ] **Step 4: Запустить тест хелперов — зелёный**

Run: `cd frontend && npx vitest run src/components/run/gate/gateUtils.test.jsx`
Expected: PASS.

- [ ] **Step 5: Заменить локальные определения в `HumanGatePanel.jsx` на импорт**

В шапке `HumanGatePanel.jsx` удалить вынесенные локальные определения и добавить:

```jsx
import {
  TAKEOVER_PANEL_CONFIG, STATUS_LABELS, DISCARD_DESTRUCTIVE_WARNING, EMPTY_REQUEST_DRAFT,
  encodeBase64, normalizePath, compactPathForHeader, shortSha, formatGateAssigneeRoleLabel,
  isNoNewTakeoverCommitsConflict, buildTree, matchesEditablePath, matchesAnyEditablePath,
  artifactEditablePath, detectLanguage, formatRange, composeReworkInstruction,
  resolveReworkDiscardBlockedReason, resolvePortalContainer,
} from './gate/gateUtils.js';
```

(Оставить в монолите только то, что реально используется в его JSX; неиспользуемые импорты убрать, чтобы линтер молчал.)

- [ ] **Step 6: Регрессия — характеризация + весь run/**

Run: `cd frontend && npx vitest run src/components/run/`
Expected: PASS (характеризация Task 0 не сломалась — поведение идентично).

- [ ] **Step 7: Сборка фронта**

Run: `cd frontend && npm run test:build`
Expected: build успешен (нет битых импортов).

- [ ] **Step 8: Commit**

```bash
git add frontend/src/components/run/gate/gateUtils.js \
        frontend/src/components/run/gate/gateUtils.test.jsx \
        frontend/src/components/run/HumanGatePanel.jsx
git commit -m "refactor(gate): extract pure helpers into gate/gateUtils.js"
```

---

## Task 2: Хук `useGate` — вынести state-логику

Вынести всю state-логику гейта (загрузка run/gate/changes, submit/approve/rework/takeover/chat, буферы правок, rework-запросы, derived-флаги) в тестируемый хук `useGate`. Монолит начинает потреблять хук вместо собственных `useState/useEffect/useCallback`. Это самое крупное извлечение — делаем его при живой характеризации Task 0.

**Files:**
- Create: `frontend/src/components/run/gate/useGate.js`
- Create: `frontend/src/components/run/gate/useGate.test.jsx`
- Modify: `frontend/src/components/run/HumanGatePanel.jsx` (заменить локальный state вызовом `useGate`)

**Interfaces:**
- Consumes: `apiRequest`, `useAuth`, `isPlatformOperator`, `gateUtils.*`, `isHumanForm/validateHumanForm` (из `HumanFormViewer`). SYNC-POINT: `createGateCodeDataSource(gateId)` (Фаза 4) — хук создаёт `dataSource` и `capabilities` для workbench.
- Produces хук `useGate({ runId, gateId, onResolved })` возвращает объект:
  - **данные**: `run, gate, changes, summary, takeoverReview, loading, loadingDiff`.
  - **производные**: `isInput, isApproval, canUseRework, isTakeoverInProgress, canStartTakeover, canContinueTakeover, isGateWaitingForAnotherRole, gateRoleWarningText, gateAssigneeRoleLabel, editableArtifacts, editablePaths, filteredChanges, viewFiles, viewedCount, totalFiles, showTakeoverEmptyDiffState, effectiveKeepChanges, reworkMode, effectiveSessionPolicy, canSubmitRework, showSessionPolicySelector, isIsolatedAttemptSessionMode, isSharedRunSessionMode, reworkDiscardBlocked, reworkDiscardBlockedReason, forceKeepChanges, userInstructions, takeoverPayload, takeoverPanelConfig`.
  - **workbench**: `dataSource, capabilities, refreshKey, viewedFiles, selectedPath, setSelectedPath, editedByPath, onBufferChange`.
  - **действия**: `refresh, approve, requestRework, submitInput, startTakeover, continueTakeover`.
  - **rework-стейт**: `reworkRequests, addReworkRequest, removeReworkRequest, requestDraft, setRequestDraft, addRequestModalOpen, setAddRequestModalOpen, contextMenuState, setContextMenuState, openAddRequestModalFromSelection`.
  - **формы**: `approveComment, setApproveComment, reworkComment, setReworkComment, reworkInstruction, setReworkInstruction, keepChanges, handleKeepChangesToggle, reworkSessionPolicy, setReworkSessionPolicy`.
  - **takeover-стейт**: `takeoverComment, setTakeoverComment, takeoverExpectedRemoteHeadSha, setTakeoverExpectedRemoteHeadSha, takeoverPanelMode, setTakeoverPanelMode`.
  - **chat**: `chatOpen, setChatOpen, chatHistory, chatInput, setChatInput, chatLoading, openChat, sendChatMessage, chatBottomRef`.
  - **submitting**: `submitting`.
  - **action-panel**: `activeActionPanel, setActiveActionPanel`.

> Примечание по объёму возвращаемого объекта: он большой, но это временный «фасад» — на Task 3-7 подпанели будут получать из него только нужные срезы, а монолит редеет. Держать один хук проще для behavior-preserving переноса, чем дробить состояние сразу.

- [ ] **Step 1: Написать падающий тест хука (endpoint-контракты)**

Create `frontend/src/components/run/gate/useGate.test.jsx`. Тестируем логику через `renderHook`, мокая `apiRequest`, `useAuth`, dataSource-фабрику и `HumanFormViewer`:

```jsx
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { apiRequest } from '../../../api/request.js';
import { useGate } from './useGate.js';

vi.mock('../../../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../../../auth/AuthContext.jsx', () => ({ useAuth: () => ({ user: { roles: ['PLATFORM_OPERATOR'] }, loading: false }) }));
vi.mock('../../HumanFormViewer.jsx', () => ({ isHumanForm: () => null, validateHumanForm: () => null }));
// SYNC-POINT: путь/имя dataSource-фабрики из Фазы 4.
vi.mock('../../code/gateCodeDataSource.js', () => ({
  createGateCodeDataSource: () => ({
    loadChanges: vi.fn().mockResolvedValue({ changes: [], files_changed: 0 }),
    loadTree: vi.fn(), loadDiff: vi.fn(), loadFile: vi.fn(), loadRaw: vi.fn(), submitBuffer: vi.fn(),
  }),
}));

const APPROVAL_GATE = {
  gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval',
  status: 'awaiting_decision', assignee_role: '', resource_version: 3,
  payload: { user_instructions: 'r', human_input_artifacts: [] },
};

function mockApi(gate = APPROVAL_GATE, runOverrides = {}) {
  apiRequest.mockImplementation(async (path) => {
    if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: gate, ...runOverrides };
    if (path === '/gates/gate-1/changes') return { git_changes: [], git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0 } };
    if (path === '/gates/gate-1/approve') return {};
    if (path === '/gates/gate-1/request-rework') return {};
    if (path === '/gates/gate-1/submit-input') return {};
    if (path === '/gates/gate-1/takeover/start') return {};
    if (path === '/gates/gate-1/takeover/continue') return {};
    if (path === '/gates/gate-1/chat') return [];
    if (path === '/gates/gate-1/ask') return { answer: 'A' };
    throw new Error(`unexpected ${path}`);
  });
}

describe('useGate', () => {
  beforeEach(() => { apiRequest.mockReset(); });

  it('refresh грузит run и gate, вычисляет isApproval', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate?.gate_id).toBe('gate-1'));
    expect(result.current.isApproval).toBe(true);
    expect(result.current.isInput).toBe(false);
  });

  it('approve шлёт POST с expected_gate_version и зовёт onResolved', async () => {
    mockApi();
    const onResolved = vi.fn();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());
    await act(async () => { await result.current.approve(); });
    const call = apiRequest.mock.calls.find((c) => c[0] === '/gates/gate-1/approve');
    expect(JSON.parse(call[1].body)).toMatchObject({ expected_gate_version: 3, reviewed_artifact_version_ids: [] });
    expect(onResolved).toHaveBeenCalled();
  });

  it('requestRework мержит инструкцию, keep_changes и session_policy', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());
    act(() => { result.current.setReworkInstruction('do it'); });
    await act(async () => { await result.current.requestRework(); });
    const call = apiRequest.mock.calls.find((c) => c[0] === '/gates/gate-1/request-rework');
    expect(JSON.parse(call[1].body)).toMatchObject({
      expected_gate_version: 3, instruction: 'do it', keep_changes: true, session_policy: 'resume_previous_session',
    });
  });

  it('submitInput кодирует изменённый артефакт в base64', async () => {
    const inputGate = {
      ...APPROVAL_GATE, gate_kind: 'human_input', status: 'awaiting_input',
      payload: { user_instructions: 'r', human_input_artifacts: [
        { artifact_key: 'k1', path: 'a.txt', scope: 'run', content: 'old' },
      ] },
    };
    mockApi(inputGate);
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.isInput).toBe(true));
    act(() => { result.current.onBufferChange({ 'a.txt': 'new' }); });
    await act(async () => { await result.current.submitInput(); });
    const call = apiRequest.mock.calls.find((c) => c[0] === '/gates/gate-1/submit-input');
    const body = JSON.parse(call[1].body);
    expect(body.artifacts[0]).toMatchObject({ artifact_key: 'k1', path: 'a.txt', scope: 'run' });
    expect(atob(body.artifacts[0].content_base64)).toBe('new');
  });

  it('sendChatMessage добавляет ответ агента', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());
    act(() => { result.current.setChatInput('why?'); });
    await act(async () => { await result.current.sendChatMessage(); });
    expect(result.current.chatHistory.some((m) => m.role === 'agent' && m.content === 'A')).toBe(true);
  });
});
```

> SYNC-POINT: `onBufferChange` — способ, которым workbench сообщает хуку буфер правок (Фаза 4). Если Фаза 4 использует другой механизм (ref/`submitBuffer`), поправь тест и `submitInput`.

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/run/gate/useGate.test.jsx`
Expected: FAIL — `gate/useGate.js` не существует.

- [ ] **Step 3: Реализовать `useGate.js`**

Перенести из `HumanGatePanel.jsx` **дословно** всю логику: все `useState`, `useMemo`, `useCallback`, `useEffect` (refresh, keyboard-nav можно оставить в компоненте — она про DOM; но выбор/viewed-tracking/selectedPath — в хук), функции `refresh/approve/requestRework/submitInput/startTakeover/continueTakeover/openChat/sendChatMessage/openAddRequestModalFromSelection/addReworkRequest/removeReworkRequest/handleKeepChangesToggle`. Импорты — `apiRequest`, `useAuth`, `isPlatformOperator`, `gateUtils.*`, `isHumanForm/validateHumanForm`. Плюс SYNC-POINT: создать `dataSource = useMemo(() => createGateCodeDataSource(gateId), [gateId])` и `capabilities` (см. Global Constraints, п.2). `submitInput` собирает `changedArtifacts` из буфера правок (`editedByPath`/`onBufferChange`), не из старого локального Monaco.

Скелет (структура; тела — перенос из монолита):

```js
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { message } from 'antd';
import { apiRequest } from '../../../api/request.js';
import { useAuth } from '../../../auth/AuthContext.jsx';
import { isPlatformOperator } from '../../../auth/roleModel.js';
import { isHumanForm, validateHumanForm } from '../../HumanFormViewer.jsx';
import { createGateCodeDataSource } from '../../code/gateCodeDataSource.js'; // SYNC-POINT
import {
  TAKEOVER_PANEL_CONFIG, EMPTY_REQUEST_DRAFT, encodeBase64, normalizePath,
  formatGateAssigneeRoleLabel, isNoNewTakeoverCommitsConflict, matchesEditablePath,
  matchesAnyEditablePath, artifactEditablePath, composeReworkInstruction,
  resolveReworkDiscardBlockedReason,
} from './gateUtils.js';

export function useGate({ runId, gateId, onResolved }) {
  // ... весь перенесённый state + derived + actions (дословно из HumanGatePanel) ...
  const [refreshKey, setRefreshKey] = useState(0);
  const [editedByPath, setEditedByPath] = useState({});
  const onBufferChange = useCallback((buf) => setEditedByPath(buf), []);

  const dataSource = useMemo(() => createGateCodeDataSource(gateId), [gateId]); // SYNC-POINT
  const capabilities = useMemo(() => ({
    editMode: 'buffered', showFullTree: false, forms: true, preview: true,
    viewedTracking: true, /* decorations/contextMenu подаст GateReworkPanel через GatePanel */
    filterPaths: editablePaths,
  }), [editablePaths]);

  const goBack = useCallback(() => onResolved?.(), [onResolved]);
  const refresh = useCallback(async () => { /* перенос из монолита; в конце setRefreshKey((k) => k + 1) */ }, [runId, gateId, /* deps */]);
  useEffect(() => { refresh(); /* eslint-disable-next-line */ }, [runId, gateId]);

  // approve / requestRework / submitInput / startTakeover / continueTakeover — перенос дословно
  // chat: openChat / sendChatMessage / chatBottomRef + автоскролл-эффект
  // rework: reworkRequests / addReworkRequest / removeReworkRequest / requestDraft / contextMenuState / openAddRequestModalFromSelection

  return { /* весь объект из раздела Interfaces */ };
}
```

> Замечание: `refresh` в монолите bumping'а `refreshKey` не делал (workbench появился в Фазе 4). Добавить `setRefreshKey((k) => k + 1)` в конце `refresh`, чтобы workbench перечитал changes/diff после approve-ошибки/takeover-pull — это сохраняет прежнее «Pull Diff» поведение (в Фазе 4 workbench реагирует на `refreshKey`). Если Фаза 4 уже прокидывает refreshKey иначе — согласовать.

- [ ] **Step 4: Запустить тест хука — зелёный**

Run: `cd frontend && npx vitest run src/components/run/gate/useGate.test.jsx`
Expected: PASS (5 тестов).

- [ ] **Step 5: Перевести `HumanGatePanel.jsx` на `useGate`**

В компоненте заменить весь локальный state/эффекты/функции вызовом `const g = useGate({ runId, gateId, onResolved });` и подставить `g.*` в JSX. Оставить в компоненте только чисто-DOM вещи, которые Фаза 4 не забрала в workbench: клавиатурная навигация по файлам (если она ещё в монолите после Фазы 4), `portalContainer`-эффект fullscreen, `ConfigProvider`. Никаких изменений в разметке — только источник данных меняется с локального state на `g`.

- [ ] **Step 6: Регрессия — характеризация Task 0 + весь run/**

Run: `cd frontend && npx vitest run src/components/run/`
Expected: PASS. Характеризация approve/rework/submit/takeover/chat зелёная — поведение не изменилось.

- [ ] **Step 7: Сборка**

Run: `cd frontend && npm run test:build`
Expected: build успешен.

- [ ] **Step 8: Commit**

```bash
git add frontend/src/components/run/gate/useGate.js \
        frontend/src/components/run/gate/useGate.test.jsx \
        frontend/src/components/run/HumanGatePanel.jsx
git commit -m "refactor(gate): extract gate state/actions into useGate hook"
```

---

## Task 3: Извлечь `GateChat`

Первый визуальный компонент — самый изолированный. Drawer «Ask agent»: история сообщений, поле ввода, отправка (Ctrl/Cmd+Enter и кнопка Send), автоскролл. Все данные и действия — из `useGate`.

**Files:**
- Create: `frontend/src/components/run/gate/GateChat.jsx`
- Create: `frontend/src/components/run/gate/GateChat.test.jsx`
- Modify: `frontend/src/components/run/HumanGatePanel.jsx` (заменить inline-Drawer на `<GateChat ... />`)

**Interfaces:**
- Produces: `GateChat({ open, onClose, history, input, onInputChange, loading, onSend, bottomRef, getContainer })` — чистый презентационный Drawer. Никаких прямых `apiRequest` — только пропы из `useGate`.

- [ ] **Step 1: Написать падающий тест `GateChat`**

Create `frontend/src/components/run/gate/GateChat.test.jsx`:

```jsx
import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import GateChat from './GateChat.jsx';

const base = {
  open: true, onClose: vi.fn(), history: [], input: '', onInputChange: vi.fn(),
  loading: false, onSend: vi.fn(), bottomRef: { current: null },
};

describe('GateChat', () => {
  it('рендерит историю сообщений', () => {
    render(<GateChat {...base} history={[
      { id: '1', role: 'user', content: 'Q?' },
      { id: '2', role: 'agent', content: 'A.' },
    ]} />);
    expect(screen.getByText('Q?')).toBeInTheDocument();
    expect(screen.getByText('A.')).toBeInTheDocument();
  });

  it('Send зовёт onSend когда есть непустой ввод', () => {
    const onSend = vi.fn();
    render(<GateChat {...base} input="hi" onSend={onSend} />);
    fireEvent.click(screen.getByRole('button', { name: /^Send$/ }));
    expect(onSend).toHaveBeenCalled();
  });

  it('Send задизейблен на пустом вводе', () => {
    render(<GateChat {...base} input="" />);
    expect(screen.getByRole('button', { name: /^Send$/ })).toBeDisabled();
  });

  it('Ctrl+Enter вызывает onSend', () => {
    const onSend = vi.fn();
    render(<GateChat {...base} input="hi" onSend={onSend} />);
    fireEvent.keyDown(screen.getByPlaceholderText(/Ask about the changes/i), { key: 'Enter', ctrlKey: true });
    expect(onSend).toHaveBeenCalled();
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/run/gate/GateChat.test.jsx`
Expected: FAIL — компонент не существует.

- [ ] **Step 3: Реализовать `GateChat.jsx`**

Перенести JSX Drawer «Ask agent» (строки ~1853-1925 монолита) в `GateChat`, заменив прямые state-обращения на пропы. Сохранить структуру/классы/стили один-в-один:

```jsx
import { Button, Drawer, Input, Typography } from 'antd';
import { SendOutlined } from '@ant-design/icons';

const { Text } = Typography;

export default function GateChat({
  open, onClose, history = [], input = '', onInputChange,
  loading = false, onSend, bottomRef, getContainer,
}) {
  return (
    <Drawer
      title="Ask agent" placement="right" width={480}
      getContainer={getContainer} open={open} onClose={onClose}
      styles={{ body: { display: 'flex', flexDirection: 'column', padding: 0, height: '100%' } }}
    >
      <div style={{ flex: 1, overflowY: 'auto', padding: '16px 16px 0' }}>
        {history.length === 0 && !loading && (
          <Text type="secondary">Ask any question about the changes made by the agent.</Text>
        )}
        {history.map((msg) => (
          <div key={msg.id} style={{ marginBottom: 12, display: 'flex', flexDirection: 'column', alignItems: msg.role === 'user' ? 'flex-end' : 'flex-start' }}>
            <div style={{ maxWidth: '85%', padding: '8px 12px', borderRadius: 8, background: msg.role === 'user' ? 'var(--primary)' : 'var(--surface-2)', color: msg.role === 'user' ? 'var(--btn-primary-text)' : 'var(--text)', whiteSpace: 'pre-wrap', wordBreak: 'break-word', fontSize: 13 }}>
              {msg.content}
            </div>
          </div>
        ))}
        {loading && (<div style={{ marginBottom: 12 }}><Text type="secondary" style={{ fontSize: 12 }}>Agent is thinking…</Text></div>)}
        <div ref={bottomRef} />
      </div>
      <div style={{ padding: 12, borderTop: '1px solid var(--border)' }}>
        <Input.TextArea
          rows={3} value={input} onChange={(e) => onInputChange(e.target.value)}
          placeholder="Ask about the changes…" disabled={loading}
          onKeyDown={(e) => { if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) { e.preventDefault(); onSend(); } }}
          style={{ marginBottom: 8 }}
        />
        <Button type="primary" icon={<SendOutlined />} onClick={onSend} loading={loading} disabled={!input.trim()} block>Send</Button>
      </div>
    </Drawer>
  );
}
```

- [ ] **Step 4: Подключить в `HumanGatePanel.jsx`**

Заменить inline-Drawer «Ask agent» на:

```jsx
<GateChat
  open={g.chatOpen} onClose={() => g.setChatOpen(false)}
  history={g.chatHistory} input={g.chatInput} onInputChange={g.setChatInput}
  loading={g.chatLoading} onSend={g.sendChatMessage} bottomRef={g.chatBottomRef}
  getContainer={portalContainer || document.body}
/>
```

Добавить `import GateChat from './gate/GateChat.jsx';`. Удалить неиспользуемые импорты (`SendOutlined`, если больше нигде).

- [ ] **Step 5: Тесты компонента + регрессия**

Run: `cd frontend && npx vitest run src/components/run/gate/GateChat.test.jsx src/components/run/`
Expected: PASS (в т.ч. характеризация «ask» из Task 0).

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/run/gate/GateChat.jsx \
        frontend/src/components/run/gate/GateChat.test.jsx \
        frontend/src/components/run/HumanGatePanel.jsx
git commit -m "refactor(gate): extract GateChat drawer component"
```

---

## Task 4: Извлечь `GateTakeoverPanel`

Takeover Drawer (start/continue) + empty-diff состояние. Включает конфликт «no new commits» (`Modal.confirm` живёт в `useGate.continueTakeover`, поэтому компонент только вызывает `onSubmit`), поля branch/base-HEAD/expected-remote-SHA/comment.

**Files:**
- Create: `frontend/src/components/run/gate/GateTakeoverPanel.jsx`
- Create: `frontend/src/components/run/gate/GateTakeoverPanel.test.jsx`
- Modify: `frontend/src/components/run/HumanGatePanel.jsx`

**Interfaces:**
- Produces: `GateTakeoverPanel({ mode, config, payload, takeoverReview, comment, onCommentChange, expectedRemoteHeadSha, onExpectedRemoteHeadShaChange, submitting, onClose, onSubmit, getContainer })` — Drawer takeover. `mode` (`'start'|'continue'|null`) управляет открытием; `config = TAKEOVER_PANEL_CONFIG[mode]`.
- Note: empty-diff Empty-состояние (когда `showTakeoverEmptyDiffState`) в Фазе 4 — часть код-поверхности; но текстовый Empty-блок остаётся в гейте. Решение: вынести его как отдельный экспорт `GateTakeoverEmptyDiff` из того же файла (или оставить в `GatePanel`). Здесь фиксируем как `export function GateTakeoverEmptyDiff()`.

- [ ] **Step 1: Написать падающий тест**

Create `frontend/src/components/run/gate/GateTakeoverPanel.test.jsx`:

```jsx
import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import GateTakeoverPanel, { GateTakeoverEmptyDiff } from './GateTakeoverPanel.jsx';
import { TAKEOVER_PANEL_CONFIG } from './gateUtils.js';

const base = {
  mode: 'start', config: TAKEOVER_PANEL_CONFIG.start, payload: {},
  takeoverReview: { baseHeadSha: '', headSha: '' },
  comment: '', onCommentChange: vi.fn(),
  expectedRemoteHeadSha: '', onExpectedRemoteHeadShaChange: vi.fn(),
  submitting: null, onClose: vi.fn(), onSubmit: vi.fn(),
};

describe('GateTakeoverPanel', () => {
  it('start-режим показывает Start takeover и зовёт onSubmit', () => {
    const onSubmit = vi.fn();
    render(<GateTakeoverPanel {...base} onSubmit={onSubmit} />);
    fireEvent.click(screen.getByRole('button', { name: /Start takeover/i }));
    expect(onSubmit).toHaveBeenCalled();
  });

  it('continue-режим показывает поле expected remote HEAD SHA', () => {
    render(<GateTakeoverPanel {...base} mode="continue" config={TAKEOVER_PANEL_CONFIG.continue} />);
    expect(screen.getByText(/Expected remote HEAD SHA/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /End Takeover/i })).toBeInTheDocument();
  });

  it('start-режим НЕ показывает expected remote HEAD SHA', () => {
    render(<GateTakeoverPanel {...base} />);
    expect(screen.queryByText(/Expected remote HEAD SHA/i)).toBeNull();
  });

  it('GateTakeoverEmptyDiff рендерит подсказку про Pull Diff', () => {
    render(<GateTakeoverEmptyDiff />);
    expect(screen.getByText(/Pull Diff/i)).toBeInTheDocument();
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/run/gate/GateTakeoverPanel.test.jsx`
Expected: FAIL — компонент не существует.

- [ ] **Step 3: Реализовать `GateTakeoverPanel.jsx`**

Перенести Drawer takeover (строки ~1771-1851) и empty-diff Empty (строки ~1497-1510) дословно, заменив state на пропы. `onSubmit` вызывает `useGate.startTakeover`/`continueTakeover` (выбор по `mode` делает `GatePanel` или сам компонент через `config.submitAction`). Импорты `Button/Drawer/Input/Space/Tag/Typography/Empty` из antd, `shortSha` из `gateUtils`.

- [ ] **Step 4: Подключить в `HumanGatePanel.jsx`**

Заменить inline takeover-Drawer на `<GateTakeoverPanel .../>` с пропами из `g`. Empty-diff блок в код-поверхности заменить на `<GateTakeoverEmptyDiff />` (там, где `g.showTakeoverEmptyDiffState`). Добавить импорт.

- [ ] **Step 5: Тесты + регрессия**

Run: `cd frontend && npx vitest run src/components/run/gate/GateTakeoverPanel.test.jsx src/components/run/`
Expected: PASS (характеризация takeover из Task 0 зелёная — включая «no new commits» confirm).

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/run/gate/GateTakeoverPanel.jsx \
        frontend/src/components/run/gate/GateTakeoverPanel.test.jsx \
        frontend/src/components/run/HumanGatePanel.jsx
git commit -m "refactor(gate): extract GateTakeoverPanel + empty-diff state"
```

---

## Task 5: Извлечь `GateReworkPanel`

Rework-обвязка: Modal «Request Rework» (scope file/selection), Collapse-список запросов, декорации диапазонов и контекстное меню «add rework request», session policy селектор + keep/discard контролы. Часть JSX rework живёт в approve/rework-Drawer (Task 6 будет `GateActionRail`) — здесь фокус на **rework-специфике**, переиспользуемой действием-панелью.

> Разделение с GateActionRail: `GateReworkPanel` владеет **компонентами rework** (Modal, Collapse `reworkItems`, session policy/keep-discard контролы, decorations/contextMenu-фабрики). `GateActionRail` (Task 6) — контейнер Drawer approve/rework, который встраивает эти rework-контролы. Чтобы избежать раздувания пропов, `GateReworkPanel` экспортирует **под-компоненты**: `RequestReworkModal`, `ReworkRequestList`, `ReworkPolicyControls`, и фабрики `buildReworkDecorations(...)`, `buildReworkContextMenu(...)` для `capabilities`.

**Files:**
- Create: `frontend/src/components/run/gate/GateReworkPanel.jsx`
- Create: `frontend/src/components/run/gate/GateReworkPanel.test.jsx`
- Modify: `frontend/src/components/run/HumanGatePanel.jsx`

**Interfaces:**
- Produces default `GateReworkPanel` (объединяющий) **и** именованные экспорты:
  - `RequestReworkModal({ open, draft, onDraftChange, onOk, onCancel, getContainer })` — Modal (строки ~1590-1624).
  - `ReworkRequestList({ requests, onRemove })` — Collapse `reworkItems` (строки ~1056-1080).
  - `ReworkPolicyControls({ keepChanges, onKeepChangesToggle, submitting, reworkMode, reworkDiscardBlocked, reworkDiscardBlockedReason, showSessionPolicySelector, reworkSessionPolicy, onSessionPolicyChange, effectiveSessionPolicy, keepChangesFixedNote })` — блок «Changes handling policy» + «Session policy» из rework-Drawer (строки ~1686-1727).
  - `buildReworkDecorations({ reworkRequests, selectedPath })` — массив `Decoration` для `capabilities.decorations` (перенос `applyReworkDecorations`-логики построения; SYNC-POINT: формат Decoration из Фазы 4).
  - `buildReworkContextMenu({ canUseRework, onRequestRework })` — `capabilities.contextMenu` (SYNC-POINT: сигнатура из Фазы 4; в монолите это inline-меню «Request Rework»).

- [ ] **Step 1: Написать падающий тест**

Create `frontend/src/components/run/gate/GateReworkPanel.test.jsx`:

```jsx
import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { RequestReworkModal, ReworkRequestList, ReworkPolicyControls, buildReworkDecorations } from './GateReworkPanel.jsx';

describe('GateReworkPanel parts', () => {
  it('RequestReworkModal: scope=selection показывает фрагмент, OK задизейблен без инструкции', () => {
    const onOk = vi.fn();
    render(<RequestReworkModal open draft={{ scope: 'selection', selectedText: 'frag', instruction: '' }}
      onDraftChange={vi.fn()} onOk={onOk} onCancel={vi.fn()} getContainer={document.body} />);
    expect(screen.getByText('frag')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Add request/i })).toBeDisabled();
  });

  it('ReworkRequestList рендерит запросы и зовёт onRemove', () => {
    const onRemove = vi.fn();
    render(<ReworkRequestList requests={[{ id: 'r1', path: 'a.md', scope: 'file', instruction: 'fix' }]} onRemove={onRemove} />);
    expect(screen.getByText(/a.md/)).toBeInTheDocument();
  });

  it('ReworkPolicyControls: селектор session policy виден при showSessionPolicySelector', () => {
    render(<ReworkPolicyControls keepChanges onKeepChangesToggle={vi.fn()} submitting={null}
      reworkMode="keep" reworkDiscardBlocked={false} reworkDiscardBlockedReason=""
      showSessionPolicySelector reworkSessionPolicy="new_session" onSessionPolicyChange={vi.fn()}
      effectiveSessionPolicy="new_session" />);
    expect(screen.getByText(/Start New Session/i)).toBeInTheDocument();
  });

  it('buildReworkDecorations строит декорацию для файла запроса', () => {
    const decos = buildReworkDecorations({
      reworkRequests: [{ path: 'a.md', instruction: 'x', range: { startLineNumber: 5 } }],
      selectedPath: 'a.md',
    });
    expect(decos).toHaveLength(1);
    expect(decos[0].range.startLineNumber).toBe(5);
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/run/gate/GateReworkPanel.test.jsx`
Expected: FAIL — компонент не существует.

- [ ] **Step 3: Реализовать `GateReworkPanel.jsx`**

Перенести дословно: Modal (~1590-1624) → `RequestReworkModal`; `reworkItems` map (~1056-1080) обёрнутый в `<Collapse>` → `ReworkRequestList`; блоки policy (~1686-1727) → `ReworkPolicyControls`; логику построения декораций из `applyReworkDecorations` (~743-762) → чистую `buildReworkDecorations` (без обращения к Monaco-editor — только массив декораций; применение остаётся в workbench Фазы 4 через `capabilities.decorations`); контекстное меню — `buildReworkContextMenu`. Импорты `Button/Collapse/Input/Select/Space/Switch/Tag/Typography/Modal` из antd, `DeleteOutlined`, `formatRange`/`DISCARD_DESTRUCTIVE_WARNING` из `gateUtils`.

- [ ] **Step 4: Подключить в `HumanGatePanel.jsx`**

Заменить inline Modal, `reworkItems`-Collapse и policy-блоки на импортированные под-компоненты; `buildReworkDecorations`/`buildReworkContextMenu` подать в `capabilities` при рендере `<CodeChangesWorkbench>` (SYNC-POINT: как Фаза 4 принимает decorations/contextMenu). Удалить из монолита старую `applyReworkDecorations`/`useEffect`-применение, если Фаза 4 их уже перенесла в workbench; если ещё нет — оставить временный мост и пометить TODO.

- [ ] **Step 5: Тесты + регрессия**

Run: `cd frontend && npx vitest run src/components/run/gate/GateReworkPanel.test.jsx src/components/run/`
Expected: PASS (характеризация rework: keep/discard, session policy — зелёная).

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/run/gate/GateReworkPanel.jsx \
        frontend/src/components/run/gate/GateReworkPanel.test.jsx \
        frontend/src/components/run/HumanGatePanel.jsx
git commit -m "refactor(gate): extract GateReworkPanel (modal, list, policy, decorations)"
```

---

## Task 6: Извлечь `GateActionRail`

Верхняя панель действий (summary-строка с кнопками Ask/Pull/Approve/Submit/Rework/Takeover) + approve/rework Drawer, встраивающий rework-контролы из Task 5. Это последняя обвязка перед тонким оркестратором.

**Files:**
- Create: `frontend/src/components/run/gate/GateActionRail.jsx`
- Create: `frontend/src/components/run/gate/GateActionRail.test.jsx`
- Modify: `frontend/src/components/run/HumanGatePanel.jsx`

**Interfaces:**
- Produces: `GateActionRail(props)` — summary + кнопки + approve/rework Drawer. Пропы — срез из `useGate`: `{ summary, viewedCount, totalFiles, isGateWaitingForAnotherRole, isApproval, isInput, canUseRework, isTakeoverInProgress, canStartTakeover, canContinueTakeover, submitting, loading, onAskAgent, onPullDiff, onApproveOpen, onReworkOpen, onSubmitInput, onTakeoverStart, onTakeoverEnd, activeActionPanel, onActionPanelClose, approveComment, onApproveCommentChange, onApprove, /* rework props → ReworkPolicyControls/ReworkRequestList */ reworkComment, onReworkCommentChange, reworkInstruction, onReworkInstructionChange, reworkRequests, onRemoveReworkRequest, canSubmitRework, onRequestRework, keepChanges, onKeepChangesToggle, reworkMode, ..., getContainer }`.
- Note: Progress-бар «viewed» (строки ~1106-1114) — часть summary-строки, остаётся в rail.

- [ ] **Step 1: Написать падающий тест**

Create `frontend/src/components/run/gate/GateActionRail.test.jsx`:

```jsx
import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import GateActionRail from './GateActionRail.jsx';

const base = {
  summary: { files_changed: 2, added_lines: 3, removed_lines: 1, status_label: 'Ready' },
  viewedCount: 1, totalFiles: 2,
  isGateWaitingForAnotherRole: false, isApproval: true, isInput: false, canUseRework: true,
  isTakeoverInProgress: false, canStartTakeover: true, canContinueTakeover: false,
  submitting: null, loading: false,
  onAskAgent: vi.fn(), onPullDiff: vi.fn(), onApproveOpen: vi.fn(), onReworkOpen: vi.fn(),
  onSubmitInput: vi.fn(), onTakeoverStart: vi.fn(), onTakeoverEnd: vi.fn(),
  activeActionPanel: null, onActionPanelClose: vi.fn(),
  approveComment: '', onApproveCommentChange: vi.fn(), onApprove: vi.fn(),
  reworkComment: '', onReworkCommentChange: vi.fn(), reworkInstruction: '', onReworkInstructionChange: vi.fn(),
  reworkRequests: [], onRemoveReworkRequest: vi.fn(), canSubmitRework: false, onRequestRework: vi.fn(),
  keepChanges: true, onKeepChangesToggle: vi.fn(), reworkMode: 'keep',
  reworkDiscardBlocked: false, reworkDiscardBlockedReason: '',
  showSessionPolicySelector: false, reworkSessionPolicy: 'new_session', onSessionPolicyChange: vi.fn(),
  effectiveSessionPolicy: 'resume_previous_session', isSharedRunSessionMode: true,
  getContainer: document.body,
};

describe('GateActionRail', () => {
  it('approval: показывает Approve, Rework, Human Takeover; Approve открывает панель', () => {
    render(<GateActionRail {...base} />);
    expect(screen.getByRole('button', { name: 'Approve' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Rework' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Human Takeover' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Approve' }));
    expect(base.onApproveOpen).toHaveBeenCalled();
  });

  it('input-режим показывает Submit input вместо Approve', () => {
    render(<GateActionRail {...base} isApproval={false} isInput canStartTakeover={false} />);
    expect(screen.getByRole('button', { name: 'Submit input' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  });

  it('waiting-for-another-role скрывает кнопки действий', () => {
    render(<GateActionRail {...base} isGateWaitingForAnotherRole />);
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  });

  it('approve-Drawer открыт → кнопка Approve внутри зовёт onApprove', () => {
    const onApprove = vi.fn();
    render(<GateActionRail {...base} activeActionPanel="approve" onApprove={onApprove} />);
    // в Drawer есть отдельная кнопка Approve (footer)
    const approveButtons = screen.getAllByRole('button', { name: 'Approve' });
    fireEvent.click(approveButtons[approveButtons.length - 1]);
    expect(onApprove).toHaveBeenCalled();
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/run/gate/GateActionRail.test.jsx`
Expected: FAIL — компонент не существует.

- [ ] **Step 3: Реализовать `GateActionRail.jsx`**

Перенести summary-Card с кнопками (~1099-1161) и approve/rework Drawer (~1626-1769). Внутри rework-ветки Drawer использовать `ReworkRequestList` и `ReworkPolicyControls` из `GateReworkPanel.jsx` (Task 5). Approve-кнопка и rework-кнопка в footer вызывают `onApprove`/`onRequestRework` (которые в `useGate` уже закрывают панель через возврат `ok`). Импорты antd `Button/Card/Space/Progress/Tag/Input/Drawer/Typography`, иконки `CommentOutlined/ReloadOutlined`.

- [ ] **Step 4: Подключить в `HumanGatePanel.jsx`**

Заменить inline summary-Card и approve/rework Drawer на `<GateActionRail {...} />`. Прокинуть колбэки: `onApproveOpen={() => g.setActiveActionPanel('approve')}`, `onApprove={async () => { const ok = await g.approve(); if (ok) g.setActiveActionPanel(null); }}` и т.д. — **сохранив** прежнюю логику «закрыть панель при успехе». Добавить импорт.

- [ ] **Step 5: Тесты + регрессия**

Run: `cd frontend && npx vitest run src/components/run/gate/GateActionRail.test.jsx src/components/run/`
Expected: PASS (характеризация approve/rework/submit/role-warning — зелёная).

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/run/gate/GateActionRail.jsx \
        frontend/src/components/run/gate/GateActionRail.test.jsx \
        frontend/src/components/run/HumanGatePanel.jsx
git commit -m "refactor(gate): extract GateActionRail (summary + approve/rework drawer)"
```

---

## Task 7: Тонкий `GatePanel` + реэкспорт `HumanGatePanel`

Финальная сборка: создать `GatePanel.jsx` — тонкий оркестратор, собирающий `useGate` + `CodeChangesWorkbench` (Фаза 4) + `GateActionRail` + `GateReworkPanel`-модалку + `GateTakeoverPanel` + `GateChat`. Затем превратить `HumanGatePanel.jsx` в реэкспорт для обратной совместимости 4 импортов.

**Files:**
- Create: `frontend/src/components/run/gate/GatePanel.jsx`
- Create: `frontend/src/components/run/gate/GatePanel.test.jsx` (перенос характеризации Task 0 на новый вход)
- Modify: `frontend/src/components/run/HumanGatePanel.jsx` → реэкспорт
- Modify: `frontend/src/components/run/HumanGatePanel.test.jsx` (оставить как smoke на реэкспорт **или** удалить, если полностью перенесён в `GatePanel.test.jsx`)

**Interfaces:**
- Produces default `GatePanel({ runId, gateId, onResolved, compact = false })` — та же публичная сигнатура, что была у `HumanGatePanel`.
- Produces: `HumanGatePanel.jsx` содержит `export { default } from './gate/GatePanel.jsx';` (реэкспорт; не ломает `import HumanGatePanel from './HumanGatePanel.jsx'`).

- [ ] **Step 1: Перенести характеризацию Task 0 в `GatePanel.test.jsx`**

Create `frontend/src/components/run/gate/GatePanel.test.jsx`: скопировать сценарии из `HumanGatePanel.test.jsx` (role-warning + approve/rework/submit/takeover/chat), поправив путь импорта на `./GatePanel.jsx` и моки на уровень `gate/` (`../../../api/request.js`, `../../../auth/AuthContext.jsx`, `../../../theme/ThemeContext.jsx`, `../../HumanFormViewer.jsx`, `@monaco-editor/react`, и SYNC-POINT: мок workbench/dataSource, чтобы не тянуть Monaco дерево — можно замокать `../../code/CodeChangesWorkbench.jsx` как `<div data-testid="workbench" />`).

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/run/gate/GatePanel.test.jsx`
Expected: FAIL — `GatePanel.jsx` не существует.

- [ ] **Step 3: Реализовать `GatePanel.jsx`**

Тонкий оркестратор: `const g = useGate({ runId, gateId, onResolved });` + каркас страницы (breadcrumb-portal, page-header, `ConfigProvider`, `portalContainer`-эффект/fullscreen — то, что не ушло в подпанели) и рендер:

```jsx
export default function GatePanel({ runId, gateId, onResolved, compact = false }) {
  const g = useGate({ runId, gateId, onResolved });
  const [portalContainer, setPortalContainer] = useState(() => resolvePortalContainer());
  // fullscreen-эффект (перенос из монолита), клавиатурная навигация по файлам (если не в workbench)
  const getContainer = () => portalContainer || document.body;

  return (
    <ConfigProvider getPopupContainer={getContainer}>
      <div className={compact ? 'human-approval-gate-compact' : 'human-approval-gate-page'}>
        {/* breadcrumb + header (не compact) */}
        <GateActionRail {...actionRailProps(g, getContainer)} />
        <div className="human-gate-main-row">
          {g.showTakeoverEmptyDiffState ? (
            <GateTakeoverEmptyDiff />
          ) : (
            <CodeChangesWorkbench
              dataSource={g.dataSource}
              refreshKey={g.refreshKey}
              capabilities={{
                ...g.capabilities,
                decorations: buildReworkDecorations({ reworkRequests: g.reworkRequests, selectedPath: g.selectedPath }),
                contextMenu: buildReworkContextMenu({ canUseRework: g.canUseRework, onRequestRework: g.openAddRequestModalFromSelection }),
              }}
              viewedFiles={g.viewedFiles}
              onSelectPath={g.setSelectedPath}
              onBufferChange={g.onBufferChange}
            />
          )}
        </div>

        <RequestReworkModal
          open={g.addRequestModalOpen} draft={g.requestDraft} onDraftChange={g.setRequestDraft}
          onOk={g.addReworkRequest} onCancel={() => { g.setAddRequestModalOpen(false); g.setRequestDraft(EMPTY_REQUEST_DRAFT); }}
          getContainer={getContainer()}
        />
        <GateTakeoverPanel {...takeoverProps(g, getContainer)} />
        <GateChat {...chatProps(g, getContainer)} />
      </div>
    </ConfigProvider>
  );
}
```

> SYNC-POINT: пропы `CodeChangesWorkbench` (`capabilities`, `viewedFiles`, `onSelectPath`, `onBufferChange`) — сверить с фактической сигнатурой Фазы 4. `actionRailProps/takeoverProps/chatProps` — просто разложение `g`.

- [ ] **Step 4: Превратить `HumanGatePanel.jsx` в реэкспорт**

Заменить всё содержимое `frontend/src/components/run/HumanGatePanel.jsx` на:

```jsx
// Обратная совместимость: точка входа гейта переехала в gate/GatePanel.jsx (Phase 5 decomposition).
export { default } from './gate/GatePanel.jsx';
```

- [ ] **Step 5: Обновить/удалить старый тест**

`HumanGatePanel.test.jsx`: либо оставить один smoke-тест «реэкспортирует GatePanel» (`expect(HumanGatePanel).toBe(GatePanel)`), либо удалить (характеризация теперь в `GatePanel.test.jsx`). `RunDetailView.test.jsx` мокает `./HumanGatePanel.jsx` — реэкспорт мок не ломает (мок перекрывает модуль целиком); проверить, что этот тест зелёный.

- [ ] **Step 6: Полный прогон run/ + code/**

Run: `cd frontend && npx vitest run src/components/run/ src/components/code/`
Expected: PASS — `GatePanel.test.jsx`, `RunDetailView.test.jsx`, все gate-подкомпоненты, workbench-тесты Фаз 1-4.

- [ ] **Step 7: Сборка (нет битых импортов на 4 сайтах)**

Run: `cd frontend && npm run test:build`
Expected: build успешен (`RunDetailView.jsx`, `pages/HumanGate.jsx`, `pages/FlowDebugger.jsx` продолжают импортировать `HumanGatePanel` — реэкспорт работает).

- [ ] **Step 8: Commit**

```bash
git add frontend/src/components/run/gate/GatePanel.jsx \
        frontend/src/components/run/gate/GatePanel.test.jsx \
        frontend/src/components/run/HumanGatePanel.jsx \
        frontend/src/components/run/HumanGatePanel.test.jsx
git commit -m "refactor(gate): thin GatePanel orchestrator; HumanGatePanel becomes re-export"
```

---

## Финальная проверка Фазы 5

- [ ] **Frontend (полный):** `cd frontend && npm test` — все зелёные (особенно `gate/*.test.jsx`, `RunDetailView.test.jsx`, workbench-тесты Фаз 1-4).
- [ ] **Сборка:** `cd frontend && npm run test:build` — успех, ни один из 4 импортов `HumanGatePanel` не сломан.
- [ ] **Backend не тронут:** `git diff --name-only origin/experimental...HEAD -- backend/` — пусто (Фаза 5 фронт-only).
- [ ] **Anti-regression чек-лист (спека) вручную (H2):** запустить backend + frontend, открыть ран в `WAITING_GATE`:
  - `human_approval`: approve с комментарием; request-rework (keep vs discard; блокировка discard при наличии rework-запросов); чек-лист «просмотрено» и Progress; contextual «Request Rework» + декорации.
  - `human_input`: фильтрация до `human_input_artifacts`; правка файла-артефакта и опросника (Форма/JSON); submit-input с корректным base64.
  - Takeover: start (`awaiting_decision` + `waiting_gate`); Pull Diff / continue; конфликт «no new commits» → confirm → continue; empty-diff подсказка.
  - Chat: история и отправка (Send + Ctrl/Cmd+Enter).
  - Behavior идентичен домёржевому — никаких видимых изменений UX.

---

## Self-Review (проверено при написании плана)

- **Готовность к Фазе 4 (SYNC-POINTs):** на момент написания плана в ветке `development` Фаза 4 ещё **не смёржена** — `HumanGatePanel.jsx` остаётся полным монолитом (~1930 строк) со своим inline-Monaco/деревом/`markdownViewTab`, а `components/code/` не содержит `useCodeWorkbench`/`FileEditorPane`/gate-dataSource. Поэтому весь код-контур гейта (workbench, `dataSource`-фабрика, `capabilities`, механизм передачи буфера и декораций) описан **репрезентативно** и помечен SYNC-POINT: Task 0 Step 1 явно проверяет наличие Фазы 4 и требует сверить фактические имена перед реализацией. Это соответствует инструкции «где точные сигнатуры зависят от Фазы 4 — репрезентативный код + точка сверки».
- **Behavior-preserving порядок:** Task 0 фиксирует характеризацию (approve/rework/submit/takeover/chat) **до** извлечений; каждая последующая задача заканчивается прогоном `src/components/run/` и держит эти тесты зелёными. Порядок извлечения — от изолированного к связному: `gateUtils` → `useGate` → `GateChat` → `GateTakeoverPanel` → `GateReworkPanel` → `GateActionRail` → `GatePanel`, как требует ТЗ.
- **Endpoint-контракты сохранены:** все 10 вызовов (`/runs/{id}`, `/gates/{id}/changes|diff|chat|ask|approve|request-rework|submit-input|takeover/start|takeover/continue`) с их телами перенесены в `useGate` дословно и закреплены тестами хука (base64, `expected_gate_version`, `keep_changes`, `session_policy`, `allow_unchanged_takeover`).
- **Обратная совместимость:** проверены 4 импорта `HumanGatePanel` (`RunDetailView.jsx`, `pages/HumanGate.jsx`, `pages/FlowDebugger.jsx`, `RunDetailView.test.jsx`); реэкспорт `export { default } from './gate/GatePanel.jsx'` сохраняет их рабочими без правок. Публичные пропы `{ runId, gateId, onResolved, compact }` не меняются.
- **Плейсхолдеры:** тела чистых функций (Task 1), хука (Task 2 — структура + перенос), и всех презентационных компонентов даны репрезентативно с полным JSX там, где он копируется из монолита; SYNC-POINT-места помечены явно. Нет «TODO: implement» без указания источника переноса.
- **Согласованность типов/имён:** `editedByPath`/`onBufferChange`, `reworkRequests`, `effectiveSessionPolicy`, `TAKEOVER_PANEL_CONFIG[mode]`, `Decoration.range.startLineNumber` согласованы между `gateUtils`, `useGate`, `GateReworkPanel`, `GatePanel`. Единственные незакреплённые точки — контракт Фазы 4 (`capabilities`/dataSource/буфер), явно вынесенные в SYNC-POINT.
- **Возможный риск:** объём возвращаемого объекта `useGate` велик (временный фасад). Это осознанный компромисс behavior-preserving переноса; после стабилизации можно дробить, но это вне scope Фазы 5.
