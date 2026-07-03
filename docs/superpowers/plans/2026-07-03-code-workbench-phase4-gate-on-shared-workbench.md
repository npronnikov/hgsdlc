# Phase 4 — Перевод гейта на общий workbench (behavior-preserving) — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `HumanGatePanel` перестаёт нести собственный инлайновый Monaco/DiffEditor, собственное дерево (`buildTree`), собственную загрузку `changes`/`diff` и `markdownViewTab`. Вместо этого он рендерит общий `CodeChangesWorkbench` в режиме `editMode='buffered'` с гейт-специфичными capabilities (viewedTracking, decorations, contextMenu, filterPaths, forms). **Действия гейта** (approve / rework / takeover / chat / submit-input) **остаются в `HumanGatePanel` как есть** — их декомпозиция это Фаза 5. Поведение не меняется, меняется только код-поверхность.

**Architecture:** Новый data-source адаптер `createGateCodeDataSource(gateId)` даёт `CodeChangesWorkbench` источник данных гейта (`GET /gates/{id}/changes|diff`) и `submitBuffer(edits) → POST /gates/{id}/submit-input`. `CodeChangesWorkbench` расширяется гейт-capabilities (по умолчанию выключены). `HumanGatePanel` вычисляет `filterPaths`/`decorations`/`contextMenu`/буфер `editedByPath` и передаёт их в workbench, а сам держит action-rail (summary-кнопки), drawer'ы (approve/rework/takeover), чат и логику submit.

**Tech Stack:** React + Vite + Ant Design + Monaco (frontend). Тесты: Vitest + Testing Library; моки `@monaco-editor/react` и `../../theme/ThemeContext.jsx` (и `../HumanFormViewer.jsx` для гейт-тестов).

**Спека:** `docs/superpowers/specs/2026-07-03-code-workbench-gate-unification-design.md` (это Фаза 4 из 5), разделы «Единая код-поверхность с capabilities», «Контракты интерфейсов», фаза 4.

**Зависит от Фаз 1-3** (интерфейсы, а не файлы этого плана):
- **Фаза 1**: хук `useCodeWorkbench({ dataSource, refreshKey, editMode })`, `CodeChangesWorkbench` с пропом `editMode` (`'readonly'|'direct-save'|'buffered'`), `FileEditorPane`, `dataSource`-контракт (`loadChanges/loadTree/loadDiff/loadFile` + опциональные `saveFile/submitBuffer`), `DiffViewer` с `readOnly`/`onChange`.
- **Фаза 2**: `FilePreview`, вынесенный `MermaidBlock`, тумблер `Diff | Source | Preview` в `FileEditorPane`, `preview`-capability.
- **Фаза 3**: `FormArtifactEditor` (Форма↔JSON), `forms`-capability, `isForm`-маркер артефактов, dirty-буфер артефактов в `useCodeWorkbench`.

> **ВАЖНО про интеграцию:** Планы Фаз 1-3 на момент написания ещё не зафиксированы файлами. Везде, где код ниже зависит от точной сигнатуры Фаз 1-3, стоит явная пометка **«сверить с фактической сигнатурой ... из Фазы N»**. Если фактическая сигнатура отличается — адаптируем вызов, не меняя контракт этой фазы (гейт-capabilities и `createGateCodeDataSource`).

## Global Constraints

- Ветка работы ответвлена от `experimental` (`feature/code-workbench-gate-unification`). Мёржим в `experimental`.
- **Никаких новых npm-зависимостей в Фазе 4** (`@dbml/core` пришёл в Фазе 2).
- **Никаких Liquibase-миграций и backend-изменений** в Фазе 4 — это чисто фронтовый рефактор код-поверхности. Backend-контракты `/gates/{id}/changes|diff|submit-input` уже существуют и не трогаются.
- Фронт: JSX без TypeScript; API-запросы через `apiRequest()` из `frontend/src/api/request.js` (Bearer добавляется автоматически, разворачивает `.data`, кидает `Error("code: message")` на ошибке).
- **Behavior-preserving**: единственный критерий приёмки фазы — все существующие + новые characterization-тесты гейта зелёные. Никакой видимой смены поведения approve/rework/takeover/chat/submit-input/viewed/фильтрации.
- base64 для submit — `TextEncoder`+`btoa` (существующая `encodeBase64` в `HumanGatePanel.jsx`, строки 73-80). Выносится в общий модуль, поведение идентично.
- Frontend-тесты: `@monaco-editor/react` мокается (`default` → редактируемая `textarea`, `DiffEditor` → `div`); `../../theme/ThemeContext.jsx` → `{ isDark: false }`; `../HumanFormViewer.jsx` → заглушки `isHumanForm`/`validateHumanForm`/`default` (как в существующем `HumanGatePanel.test.jsx`).
- `gate_kind`: `'human_input'` (опросник + editable-артефакты, `isInput`) и `'human_approval'` (review, `isApproval`). Логика `isInput`/`isApproval` сохраняется дословно.

---

## Файловая структура (Фаза 4)

**Frontend — создать:**
- `frontend/src/components/code/gateCodeDataSource.js` — `createGateCodeDataSource(gateId)` (loadChanges/loadDiff/loadFile/submitBuffer, без saveFile).
- `frontend/src/components/code/base64.js` — общий `encodeBase64(str)` (вынести из `HumanGatePanel.jsx`).
- `frontend/src/components/code/gateCodeDataSource.test.jsx` — тесты адаптера (маппинг ответа, submit-input body с base64).
- `frontend/src/components/code/base64.test.js` — тест `encodeBase64` (в т.ч. non-ASCII/UTF-8).
- `frontend/src/components/run/HumanGatePanel.characterization.test.jsx` — anti-regression характеризация (Task 1).
- `frontend/src/components/code/CodeChangesWorkbench.gateCaps.test.jsx` — тесты гейт-capabilities workbench (Task 3).

**Frontend — изменить:**
- `frontend/src/components/code/CodeChangesWorkbench.jsx` — расширить capabilities (`editMode='buffered'`, `forms`, `viewedTracking`, `decorations`, `contextMenu`, `filterPaths`) — все по умолчанию выключены.
- `frontend/src/components/run/HumanGatePanel.jsx` — выбросить инлайновый Monaco/DiffEditor, `buildTree`/Tree, загрузку `changes`/`diff`, `markdownViewTab`; рендерить `CodeChangesWorkbench` с гейт-capabilities; действия (approve/rework/takeover/chat/submit) остаются.
- `frontend/src/components/run/HumanGatePanel.test.jsx` — оставить зелёным (role-aware warnings) без изменений семантики.

---

## Task 1: Зафиксировать текущее поведение гейта characterization-тестами

**Первым делом.** До любого рефактора фиксируем текущее поведение `HumanGatePanel` тестами, покрывающими рискованные ветки: submit-input с корректным base64, фильтрация до editable-путей (`human_input`), валидация формы перед submit, viewed-tracking. Эти тесты должны оставаться зелёными на протяжении всех последующих задач.

**Files:**
- Create: `frontend/src/components/run/HumanGatePanel.characterization.test.jsx`

**Interfaces:**
- Consumes: текущий `HumanGatePanel` (без изменений). Моки `apiRequest`, `useAuth`, `useThemeMode`, `@monaco-editor/react`, `../HumanFormViewer.jsx` — как в существующем `HumanGatePanel.test.jsx`.
- Produces: набор characterization-тестов — контракт поведения, который сохраняем.

- [ ] **Step 1: Написать characterization-тесты (должны проходить на ТЕКУЩЕМ коде)**

Create `frontend/src/components/run/HumanGatePanel.characterization.test.jsx`:

```jsx
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import HumanGatePanel from './HumanGatePanel.jsx';
import { apiRequest } from '../../api/request.js';

const authState = { user: { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] }, loading: false };

vi.mock('../../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../../auth/AuthContext.jsx', () => ({ useAuth: () => authState }));
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));

// Monaco: default → редактируемая textarea (эмулирует onChange артефакта); DiffEditor → div.
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange }) => (
    <textarea data-testid="monaco-editor" value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="monaco-diff-editor" />,
}));

// Форма: isHumanForm → null (значит: не форма, редактируем как обычный текст);
// validateHumanForm → null (валидна).
vi.mock('../HumanFormViewer.jsx', () => ({
  default: () => <div>Human form viewer</div>,
  isHumanForm: () => null,
  validateHumanForm: () => null,
}));

// Хелпер: мок API гейта human_input с одним editable-артефактом и changes,
// где один путь editable, а второй — нет (для проверки filterPaths).
function mockInputGate({ artifactContent = 'hello world\n' } = {}) {
  const run = {
    run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
    current_gate: {
      gate_id: 'gate-1', run_id: 'run-1', node_id: 'collect', gate_kind: 'human_input',
      status: 'awaiting_input', assignee_role: 'TEAM_MEMBER', resource_version: 3,
      payload: {
        user_instructions: 'Fill in the spec.',
        human_input_artifacts: [
          { artifact_key: 'spec', path: 'docs/spec.md', scope: 'run', content: artifactContent, workspace_path: 'docs/spec.md' },
        ],
      },
    },
  };
  const changes = {
    gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input',
    status_label: 'Awaiting input',
    git_changes: [
      { path: 'docs/spec.md', status: 'modified', added: 1, removed: 0, is_binary: false },
      { path: 'src/other.js', status: 'modified', added: 2, removed: 1, is_binary: false },
    ],
    git_summary: { files_changed: 2, added_lines: 3, removed_lines: 1, status_label: 'Awaiting input' },
    focus_file_path: 'docs/spec.md', review_base_head_sha: 'base', review_head_sha: 'head',
  };
  apiRequest.mockImplementation(async (path, opts) => {
    if (path === '/runs/run-1') return run;
    if (path === '/gates/gate-1/changes') return changes;
    if (path.startsWith('/gates/gate-1/diff')) {
      return { original_content: 'hello\n', modified_content: artifactContent, patch: '@@ diff @@' };
    }
    if (path === '/gates/gate-1/submit-input' && opts?.method === 'POST') {
      mockInputGate._lastSubmit = JSON.parse(opts.body);
      return {};
    }
    throw new Error(`Unexpected API path: ${path}`);
  });
}

describe('HumanGatePanel — characterization (behavior to preserve)', () => {
  beforeEach(() => { authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] }; apiRequest.mockReset(); });
  afterEach(() => { vi.clearAllMocks(); document.body.innerHTML = ''; mockInputGate._lastSubmit = undefined; });

  it('human_input: показывает только editable-путь в списке файлов (filterPaths)', async () => {
    mockInputGate();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    // editable-файл присутствует
    expect(await screen.findByText('spec.md')).toBeInTheDocument();
    // не-editable файл отфильтрован
    expect(screen.queryByText('other.js')).not.toBeInTheDocument();
  });

  it('human_input: submit-input шлёт только изменённый артефакт с корректным base64', async () => {
    mockInputGate();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('spec.md');
    // редактируем содержимое артефакта в замоканном Monaco
    const editor = await screen.findByTestId('monaco-editor');
    fireEvent.change(editor, { target: { value: 'hello world EDITED\n' } });
    fireEvent.click(screen.getByRole('button', { name: /submit input/i }));
    await waitFor(() => expect(mockInputGate._lastSubmit).toBeTruthy());
    const body = mockInputGate._lastSubmit;
    expect(body.expected_gate_version).toBe(3);
    expect(body.artifacts).toHaveLength(1);
    const art = body.artifacts[0];
    expect(art.artifact_key).toBe('spec');
    expect(art.path).toBe('docs/spec.md');
    expect(art.scope).toBe('run');
    // base64 корректно декодируется обратно в отредактированный текст
    expect(atob(art.content_base64)).toBe('hello world EDITED\n');
  });

  it('human_input: submit без изменений не шлёт запрос (предупреждение)', async () => {
    mockInputGate();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('spec.md');
    fireEvent.click(screen.getByRole('button', { name: /submit input/i }));
    // submit-input не вызывался
    await waitFor(() => {
      const called = apiRequest.mock.calls.some(([p]) => p === '/gates/gate-1/submit-input');
      expect(called).toBe(false);
    });
  });
});
```

- [ ] **Step 2: Запустить — убедиться, что проходят на текущем коде**

Run: `cd frontend && npx vitest run src/components/run/HumanGatePanel.characterization.test.jsx`
Expected: PASS (все 3). Это фиксирует поведение ДО рефактора.

> **Точка интеграции:** если фактический текущий рендер не даёт кнопку `Submit input` под этим ролевым набором или иначе называет файлы в дереве — подстроить селекторы под реальный DOM (тесты характеризуют *текущее* поведение, поэтому подгоняются под факт, а не наоборот). Не менять `HumanGatePanel.jsx` в этой задаче.

- [ ] **Step 3: Commit**

```bash
git add frontend/src/components/run/HumanGatePanel.characterization.test.jsx
git commit -m "test(frontend): characterize HumanGatePanel behavior before workbench migration"
```

---

## Task 2: Общий `encodeBase64` + `createGateCodeDataSource`

Выносим `encodeBase64` в общий модуль и создаём gate-адаптер `createGateCodeDataSource(gateId)`: `loadChanges`/`loadDiff`/`loadFile` (маппинг гейт-ответа в общий `dataSource`-контракт) и `submitBuffer(edits)` → `POST /gates/{id}/submit-input`. **Нет `saveFile`** (гейт не пишет на диск напрямую).

**Files:**
- Create: `frontend/src/components/code/base64.js`
- Create: `frontend/src/components/code/base64.test.js`
- Create: `frontend/src/components/code/gateCodeDataSource.js`
- Create: `frontend/src/components/code/gateCodeDataSource.test.jsx`

**Interfaces:**
- Produces: `encodeBase64(value: string) -> string` (идентична текущей в `HumanGatePanel.jsx`).
- Produces: `createGateCodeDataSource(gateId, { reviewHeadSha? } = {}) -> dataSource`:
  - `fullTree: false`
  - `loadChanges(): Promise<{ changes, files_changed, added, removed, diff_base, truncated, focusFilePath, reviewBaseHeadSha, reviewHeadSha, statusLabel }>` — маппинг `git_changes`→`changes`, `git_summary`→плоские поля.
  - `loadDiff(path): Promise<{ patch, original_content, modified_content, is_binary, too_large, language }>` — прямой прокси `GET /gates/{id}/diff`.
  - `loadFile(path): Promise<{ content, language, is_binary, too_large }>` — содержимое из diff-modified/артефакта (гейт не имеет отдельного `/file`; см. Step 5).
  - `submitBuffer(edits): Promise<void>` — `edits: [{ artifactKey, path, scope, content }]` → `POST /gates/{id}/submit-input` с телом `{ expected_gate_version, artifacts: [{ artifact_key, path, scope, content_base64 }], comment }`.

> **Точка интеграции (Фаза 1):** сверить точный `dataSource`-контракт (`loadChanges` shape, наличие `submitBuffer` vs `submitBuffer(edits)` сигнатура) с фактическим `runCodeDataSource.js` и `useCodeWorkbench` из Фазы 1. Поля `focusFilePath`/`reviewBaseHeadSha`/`reviewHeadSha`/`statusLabel` — гейт-специфичное расширение контракта, потребляется гейтом напрямую (не ядром workbench).

- [ ] **Step 1: Написать падающий тест `encodeBase64`**

Create `frontend/src/components/code/base64.test.js`:

```js
import { describe, it, expect } from 'vitest';
import { encodeBase64 } from './base64.js';

describe('encodeBase64', () => {
  it('кодирует ASCII', () => {
    expect(encodeBase64('hello')).toBe(btoa('hello'));
  });
  it('кодирует UTF-8 (кириллица) без потерь', () => {
    const src = 'Привет, мир\n';
    // декодируем обратно через TextDecoder на байтах atob
    const bytes = Uint8Array.from(atob(encodeBase64(src)), (c) => c.charCodeAt(0));
    expect(new TextDecoder().decode(bytes)).toBe(src);
  });
});
```

- [ ] **Step 2: Запустить — падает (модуля нет)**

Run: `cd frontend && npx vitest run src/components/code/base64.test.js`
Expected: FAIL — `base64.js` не существует.

- [ ] **Step 3: Создать `base64.js`**

Create `frontend/src/components/code/base64.js`:

```js
/** base64-кодирование строки через UTF-8 байты (TextEncoder + btoa). */
export function encodeBase64(value) {
  const bytes = new TextEncoder().encode(value);
  let binary = '';
  bytes.forEach((byte) => {
    binary += String.fromCharCode(byte);
  });
  return btoa(binary);
}
```

- [ ] **Step 4: Запустить — проходит**

Run: `cd frontend && npx vitest run src/components/code/base64.test.js`
Expected: PASS

- [ ] **Step 5: Написать падающий тест `createGateCodeDataSource`**

Create `frontend/src/components/code/gateCodeDataSource.test.jsx`:

```jsx
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { apiRequest } from '../../api/request.js';
import { createGateCodeDataSource } from './gateCodeDataSource.js';

vi.mock('../../api/request.js', () => ({ apiRequest: vi.fn() }));

describe('createGateCodeDataSource', () => {
  beforeEach(() => apiRequest.mockReset());

  it('loadChanges маппит git_changes/git_summary в общий контракт', async () => {
    apiRequest.mockResolvedValueOnce({
      git_changes: [{ path: 'a.md', status: 'modified', added: 1, removed: 0, is_binary: false }],
      git_summary: { files_changed: 1, added_lines: 1, removed_lines: 0, status_label: 'Ready' },
      focus_file_path: 'a.md', review_base_head_sha: 'base', review_head_sha: 'head',
    });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadChanges();
    expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/changes');
    expect(res.changes).toHaveLength(1);
    expect(res.files_changed).toBe(1);
    expect(res.added).toBe(1);
    expect(res.removed).toBe(0);
    expect(res.focusFilePath).toBe('a.md');
    expect(res.reviewBaseHeadSha).toBe('base');
    expect(res.reviewHeadSha).toBe('head');
    expect(res.statusLabel).toBe('Ready');
  });

  it('loadDiff проксирует /gates/{id}/diff с path', async () => {
    apiRequest.mockResolvedValueOnce({ patch: 'p', original_content: 'o', modified_content: 'm' });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadDiff('docs/x.md');
    expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/diff?path=docs%2Fx.md');
    expect(res.modified_content).toBe('m');
  });

  it('submitBuffer шлёт submit-input с base64 и expected_gate_version', async () => {
    apiRequest.mockResolvedValueOnce({});
    const ds = createGateCodeDataSource('gate-1');
    await ds.submitBuffer({
      expectedGateVersion: 5,
      comment: 'from workbench',
      edits: [{ artifactKey: 'spec', path: 'docs/spec.md', scope: 'run', content: 'EDITED\n' }],
    });
    const [path, opts] = apiRequest.mock.calls.at(-1);
    expect(path).toBe('/gates/gate-1/submit-input');
    expect(opts.method).toBe('POST');
    const body = JSON.parse(opts.body);
    expect(body.expected_gate_version).toBe(5);
    expect(body.comment).toBe('from workbench');
    expect(body.artifacts[0]).toMatchObject({ artifact_key: 'spec', path: 'docs/spec.md', scope: 'run' });
    expect(atob(body.artifacts[0].content_base64)).toBe('EDITED\n');
  });
});
```

- [ ] **Step 6: Запустить — падает (модуля нет)**

Run: `cd frontend && npx vitest run src/components/code/gateCodeDataSource.test.jsx`
Expected: FAIL — `gateCodeDataSource.js` не существует.

- [ ] **Step 7: Реализовать `gateCodeDataSource.js`**

Create `frontend/src/components/code/gateCodeDataSource.js`:

```js
import { apiRequest } from '../../api/request.js';
import { encodeBase64 } from './base64.js';

const enc = encodeURIComponent;

function detectLanguage(path) {
  const p = String(path || '').toLowerCase();
  if (p.endsWith('.md') || p.endsWith('.markdown')) return 'markdown';
  if (p.endsWith('.yml') || p.endsWith('.yaml')) return 'yaml';
  if (p.endsWith('.json')) return 'json';
  if (p.endsWith('.js') || p.endsWith('.jsx')) return 'javascript';
  if (p.endsWith('.ts') || p.endsWith('.tsx')) return 'typescript';
  if (p.endsWith('.java')) return 'java';
  if (p.endsWith('.py')) return 'python';
  return 'plaintext';
}

/**
 * Data-source адаптер, привязывающий общий CodeChangesWorkbench к эндпоинтам гейта.
 * Гейт НЕ пишет на диск напрямую: вместо saveFile есть submitBuffer → submit-input.
 *
 * @param {string} gateId
 * @param {{ reviewHeadSha?: string }} [opts] дополнительный SHA для takeover-диффа.
 */
export function createGateCodeDataSource(gateId, opts = {}) {
  const { reviewHeadSha } = opts;
  return {
    fullTree: false,

    loadChanges() {
      return apiRequest(`/gates/${gateId}/changes`).then((data) => {
        const summary = data.git_summary || {};
        return {
          changes: data.git_changes || [],
          files_changed: summary.files_changed || 0,
          added: summary.added_lines || 0,
          removed: summary.removed_lines || 0,
          diff_base: data.review_base_head_sha || '',
          truncated: !!data.truncated,
          // гейт-специфичные расширения контракта (потребляются HumanGatePanel):
          focusFilePath: data.focus_file_path || '',
          reviewBaseHeadSha: data.review_base_head_sha || '',
          reviewHeadSha: data.review_head_sha || '',
          statusLabel: summary.status_label || data.status_label || '',
        };
      });
    },

    loadDiff(path) {
      const params = new URLSearchParams({ path });
      if (reviewHeadSha) {
        params.set('review_head_sha', reviewHeadSha);
      }
      return apiRequest(`/gates/${gateId}/diff?${params.toString()}`).then((data) => ({
        patch: data.patch || '',
        original_content: data.original_content || '',
        modified_content: data.modified_content || '',
        is_binary: !!data.is_binary,
        too_large: !!data.too_large,
        language: detectLanguage(path),
      }));
    },

    // Гейт не имеет отдельного /file: source-режим показывает modified из диффа.
    loadFile(path) {
      return this.loadDiff(path).then((diff) => ({
        content: diff.modified_content,
        language: diff.language,
        is_binary: diff.is_binary,
        too_large: diff.too_large,
      }));
    },

    // Буфер правок → submit-input. edits: [{ artifactKey, path, scope, content }].
    submitBuffer({ expectedGateVersion, comment, edits }) {
      return apiRequest(`/gates/${gateId}/submit-input`, {
        method: 'POST',
        body: JSON.stringify({
          expected_gate_version: expectedGateVersion,
          artifacts: (edits || []).map((edit) => ({
            artifact_key: edit.artifactKey,
            path: edit.path,
            scope: edit.scope || 'run',
            content_base64: encodeBase64(edit.content),
          })),
          comment: comment ?? '',
        }),
      });
    },
  };
}
```

> **Точка интеграции (Фаза 3):** `loadFile` возвращает `content` из diff-modified. Если Фаза 3 требует загрузку исходного артефакта отдельно (для форм) — форм-контент гейт передаёт через capabilities (`human_input_artifacts.content`), не через `loadFile`; см. Task 4. `loadDiff` использует `enc` неявно через `URLSearchParams` — оставлен импорт `enc` для будущих path-параметров, при lint-ошибке unused удалить.

- [ ] **Step 8: Запустить оба теста — проходят**

Run: `cd frontend && npx vitest run src/components/code/base64.test.js src/components/code/gateCodeDataSource.test.jsx`
Expected: PASS

- [ ] **Step 9: Commit**

```bash
git add frontend/src/components/code/base64.js frontend/src/components/code/base64.test.js \
        frontend/src/components/code/gateCodeDataSource.js frontend/src/components/code/gateCodeDataSource.test.jsx
git commit -m "feat(frontend): gate code data source + shared encodeBase64"
```

---

## Task 3: Гейт-capabilities в `CodeChangesWorkbench`

Расширяем `CodeChangesWorkbench` гейт-специфичными возможностями — **все по умолчанию выключены**, чтобы вкладка Code не изменилась: `filterPaths` (ограничение списка до editable-путей), `viewedTracking` (чек-лист «просмотрено»), `decorations` (rework-декорации в Monaco), `contextMenu` (меню «add rework request»), `forms` (рендер form-артефактов; интеграция с Фазой 3), `editMode='buffered'`.

**Files:**
- Modify: `frontend/src/components/code/CodeChangesWorkbench.jsx`
- Create: `frontend/src/components/code/CodeChangesWorkbench.gateCaps.test.jsx`

**Interfaces:**
- Consumes: `useCodeWorkbench` (Фаза 1), `FileEditorPane` (Фаза 1), `ChangedFilesList`, `CodeFileTree`.
- Produces: `CodeChangesWorkbench` доп. пропы (все опциональны, дефолт — выключено):
  - `filterPaths?: string[] | null` — если задан, список changes фильтруется предикатом `matchesAnyEditablePath(change.path, filterPaths)`.
  - `viewedTracking?: boolean = false` — включает Set просмотренных + колбэк `onViewedChange?(viewedPaths: string[], total: number)`.
  - `decorations?: Decoration[]` и `contextMenu?: (ctx) => void` — проброс в `FileEditorPane` (Monaco glyph-декорации + правый клик).
  - `forms?: boolean = false` — рендерить form-артефакты как `FormArtifactEditor` (Фаза 3).
  - `editMode` уже принимает `'buffered'` (Фаза 1).
  - `onSelectPath?(path)` — уведомление наружу о смене выбранного файла (гейту нужно для decorations/submit-фокуса).

> **Точка интеграции (Фаза 1/2/3):** точное место проброса `decorations`/`contextMenu`/`forms` зависит от структуры `FileEditorPane` из Фаз 1-2 и `FormArtifactEditor` из Фазы 3. Ниже — репрезентативная реализация поверх Phase-1-версии `CodeChangesWorkbench` (см. образец плана Фазы 1, Task 6, Step 6). **Сверить имена пропов `FileEditorPane` с фактической сигнатурой из Фазы 1-2** перед вставкой.

- [ ] **Step 1: Написать падающие тесты гейт-capabilities**

Create `frontend/src/components/code/CodeChangesWorkbench.gateCaps.test.jsx`:

```jsx
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import CodeChangesWorkbench from './CodeChangesWorkbench.jsx';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange, options }) => (
    <textarea data-testid="editor" data-readonly={String(!!options?.readOnly)}
      value={value ?? ''} onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('../../utils/monacoTheme.js', () => ({ configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs' }));

function makeDataSource() {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [
        { path: 'docs/spec.md', status: 'modified', added: 1, removed: 0, binary: false },
        { path: 'src/other.js', status: 'modified', added: 2, removed: 1, binary: false },
      ],
      files_changed: 2, added: 3, removed: 1, diff_base: 'HEAD', truncated: false,
    }),
    loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'a', modified_content: 'b' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'hello', language: 'markdown' }),
  };
}

describe('CodeChangesWorkbench gate capabilities', () => {
  let ds;
  beforeEach(() => { ds = makeDataSource(); });

  it('filterPaths ограничивает список только editable-путями', async () => {
    render(<CodeChangesWorkbench dataSource={ds} editMode="buffered" filterPaths={['docs/spec.md']} />);
    expect(await screen.findByText('spec.md')).toBeInTheDocument();
    expect(screen.queryByText('other.js')).not.toBeInTheDocument();
  });

  it('без filterPaths показывает все файлы (обратная совместимость вкладки Code)', async () => {
    render(<CodeChangesWorkbench dataSource={ds} />);
    expect(await screen.findByText('spec.md')).toBeInTheDocument();
    expect(await screen.findByText('other.js')).toBeInTheDocument();
  });

  it('viewedTracking: onViewedChange зовётся при выборе файла', async () => {
    const onViewedChange = vi.fn();
    render(
      <CodeChangesWorkbench dataSource={ds} editMode="buffered" filterPaths={['docs/spec.md']}
        viewedTracking onViewedChange={onViewedChange} />,
    );
    fireEvent.click(await screen.findByText('spec.md'));
    await waitFor(() => expect(onViewedChange).toHaveBeenCalled());
    const [viewedPaths, total] = onViewedChange.mock.calls.at(-1);
    expect(viewedPaths).toContain('docs/spec.md');
    expect(total).toBe(1);
  });

  it('onSelectPath уведомляет наружу о выбранном файле', async () => {
    const onSelectPath = vi.fn();
    render(<CodeChangesWorkbench dataSource={ds} editMode="buffered" onSelectPath={onSelectPath} />);
    fireEvent.click(await screen.findByText('spec.md'));
    await waitFor(() => expect(onSelectPath).toHaveBeenCalledWith('docs/spec.md'));
  });
});
```

- [ ] **Step 2: Запустить — падает**

Run: `cd frontend && npx vitest run src/components/code/CodeChangesWorkbench.gateCaps.test.jsx`
Expected: FAIL — пропы `filterPaths`/`viewedTracking`/`onViewedChange`/`onSelectPath` не поддержаны.

- [ ] **Step 3: Добавить `matchesAnyEditablePath` в общий util**

В `frontend/src/utils/codeReview.js` добавить (если ещё нет; поведение идентично `matchesEditablePath`/`matchesAnyEditablePath` из `HumanGatePanel.jsx`, строки 194-210):

```js
export function normalizePath(path) {
  return String(path || '').replaceAll('\\', '/');
}

export function matchesEditablePath(gitPath, editablePath) {
  if (!gitPath || !editablePath) return false;
  const g = normalizePath(gitPath).replace(/^\.\/+/, '');
  const e = normalizePath(editablePath).replace(/^\.\/+/, '');
  return g === e || g.endsWith(`/${e}`);
}

export function matchesAnyEditablePath(gitPath, editablePaths) {
  if (!gitPath || !Array.isArray(editablePaths) || editablePaths.length === 0) return false;
  return editablePaths.some((e) => matchesEditablePath(gitPath, e) || matchesEditablePath(e, gitPath));
}
```

> **Точка интеграции:** если Фаза 2/3 уже вынесла эти функции в `codeReview.js` — переиспользовать, не дублировать.

- [ ] **Step 4: Расширить `CodeChangesWorkbench` пропами**

Отталкиваемся от Phase-1-версии (образец плана Фазы 1, Task 6, Step 6). Добавить пропы и логику фильтрации/viewed/select:

```jsx
import { useCallback, useEffect, useMemo, useState } from 'react';
import { Segmented, Space, Tag, Typography } from 'antd';
import ChangedFilesList from './ChangedFilesList.jsx';
import CodeFileTree from './CodeFileTree.jsx';
import FileEditorPane from './FileEditorPane.jsx';
import { useCodeWorkbench } from './useCodeWorkbench.js';
import { diffBaseLabel, matchesAnyEditablePath } from '../../utils/codeReview.js';

const { Text } = Typography;

export default function CodeChangesWorkbench({
  dataSource,
  refreshKey = 0,
  showFullTree = true,
  editMode = 'readonly',
  // gate capabilities (по умолчанию выключены):
  filterPaths = null,
  viewedTracking = false,
  onViewedChange,
  decorations,
  contextMenu,
  forms = false,
  onSelectPath,
}) {
  const [panel, setPanel] = useState('changes');
  const [diffMode, setDiffMode] = useState('side-by-side');
  const [leftWidth, setLeftWidth] = useState(320);
  const [viewedPaths, setViewedPaths] = useState(() => new Set());

  const wb = useCodeWorkbench({ dataSource, refreshKey, editMode });

  // Гейтовая фильтрация: только editable-пути.
  const visibleChanges = useMemo(() => {
    const list = (wb.changes || []).filter((c) => c.path);
    if (!Array.isArray(filterPaths) || filterPaths.length === 0) return list;
    return list.filter((c) => matchesAnyEditablePath(c.path, filterPaths));
  }, [wb.changes, filterPaths]);

  // viewed-tracking: помечаем выбранный файл просмотренным, уведомляем наружу.
  useEffect(() => {
    if (!viewedTracking || !wb.selectedPath) return;
    const inScope = visibleChanges.some((c) => c.path === wb.selectedPath);
    if (!inScope) return;
    setViewedPaths((prev) => {
      if (prev.has(wb.selectedPath)) return prev;
      const next = new Set(prev);
      next.add(wb.selectedPath);
      return next;
    });
  }, [viewedTracking, wb.selectedPath, visibleChanges]);

  useEffect(() => {
    if (!viewedTracking || !onViewedChange) return;
    onViewedChange(Array.from(viewedPaths), visibleChanges.length);
  }, [viewedTracking, onViewedChange, viewedPaths, visibleChanges.length]);

  // уведомление наружу о выбранном файле (гейту нужно для decorations/submit-фокуса).
  useEffect(() => {
    if (onSelectPath && wb.selectedPath) onSelectPath(wb.selectedPath);
  }, [onSelectPath, wb.selectedPath]);

  const startResize = useCallback((event) => {
    event.preventDefault();
    const startX = event.clientX;
    const startWidth = leftWidth;
    const onMove = (m) => setLeftWidth(Math.min(640, Math.max(180, startWidth + (m.clientX - startX))));
    const onUp = () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
      document.body.style.cursor = ''; document.body.style.userSelect = '';
    };
    document.body.style.cursor = 'col-resize'; document.body.style.userSelect = 'none';
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  }, [leftWidth]);

  const handleTreeSelect = useCallback(({ path, changeStatus }) => {
    if (changeStatus) wb.openDiff(path); else wb.openFile(path);
  }, [wb]);

  const panelOptions = useMemo(() => {
    const opts = [{ label: `Changes (${visibleChanges.length})`, value: 'changes' }];
    if (showFullTree) opts.push({ label: 'Files', value: 'tree' });
    return opts;
  }, [visibleChanges.length, showFullTree]);

  const baseLabel = diffBaseLabel(wb.summary.diffBase);

  return (
    <div style={{ display: 'flex', height: '100%', minHeight: 0 }}>
      <div style={{ width: leftWidth, flexShrink: 0, display: 'flex', flexDirection: 'column', minWidth: 0 }}>
        <div style={{ padding: 8, borderBottom: '1px solid var(--border)', display: 'flex', flexDirection: 'column', gap: 6 }}>
          <Segmented size="small" options={panelOptions} value={panel} onChange={setPanel} block />
          <Space size={6} wrap>
            {baseLabel && <Tag color="blue" style={{ marginInlineEnd: 0 }}>{baseLabel}</Tag>}
            <Text type="secondary" style={{ fontSize: 12 }}>+{wb.summary.added} −{wb.summary.removed}</Text>
            {wb.summary.truncated && <Tag color="orange">truncated</Tag>}
          </Space>
        </div>
        <div style={{ flex: 1, minHeight: 0 }}>
          {panel === 'changes' ? (
            <ChangedFilesList changes={visibleChanges} selectedPath={wb.selectedPath} onSelect={wb.openDiff} />
          ) : (
            <CodeFileTree dataSource={dataSource} onSelectFile={handleTreeSelect} />
          )}
        </div>
      </div>

      <div role="separator" aria-orientation="vertical" onMouseDown={startResize} title="Drag to resize"
        style={{ width: 5, flexShrink: 0, cursor: 'col-resize', background: 'var(--border)' }} />

      <FileEditorPane
        selectedPath={wb.selectedPath} viewMode={wb.viewMode} viewData={wb.viewData}
        diffMode={diffMode} onDiffModeChange={setDiffMode}
        editMode={editMode} editedContent={wb.editedContent} isDirty={wb.isDirty}
        onEdit={wb.onEdit} onSave={wb.save} onRevert={wb.revert}
        saving={wb.saving} saveError={wb.saveError}
        forms={forms} decorations={decorations} contextMenu={contextMenu}
      />
    </div>
  );
}
```

> **Точка интеграции (Фаза 1-2):** `FileEditorPane` из Фазы 1 не знает про `forms`/`decorations`/`contextMenu`. В этой фазе мы **пробрасываем** эти пропы; их фактический рендер (glyph-декорации Monaco, правый клик, `FormArtifactEditor`) реализуется в `FileEditorPane`/`FormArtifactEditor` Фаз 2-3. Если сигнатура `FileEditorPane` из Фазы 1 не принимает эти пропы — либо расширить `FileEditorPane` (одна строка проброса опций в `<Editor options={{ glyphMargin: true }}>` + `onContextMenu`), либо, если Фаза 2 уже это сделала, использовать её проп-имена. Тесты Step 1 проверяют только filterPaths/viewed/select — decorations/contextMenu покрываются гейт-тестами Task 5.

- [ ] **Step 5: Запустить гейт-cap тесты + существующие code-тесты**

Run: `cd frontend && npx vitest run src/components/code/`
Expected: PASS — `CodeChangesWorkbench.gateCaps.test.jsx` зелёный; тесты вкладки Code (Фаза 1) не сломаны (без гейт-пропов поведение прежнее).

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/code/CodeChangesWorkbench.jsx \
        frontend/src/components/code/CodeChangesWorkbench.gateCaps.test.jsx \
        frontend/src/utils/codeReview.js
git commit -m "feat(frontend): gate capabilities in CodeChangesWorkbench (filterPaths, viewed, decorations, contextMenu, forms)"
```

---

## Task 4: `HumanGatePanel` рендерит workbench для просмотра (dumb terminal), действия остаются

Заменяем правый пейн гейта (инлайновый Monaco/DiffEditor + `buildTree`/`Tree` + загрузка `changes`/`diff` + `markdownViewTab`) на `CodeChangesWorkbench` с gate-адаптером и capabilities. **Пока — только просмотр**: список файлов, дифф, viewed-прогресс. Кнопки summary (approve/rework/takeover/chat/submit) и drawer'ы **остаются нетронутыми**. Буфер `editedByPath` и submit-input переносим на workbench в этом же таске (иначе submit-input сломается).

**Files:**
- Modify: `frontend/src/components/run/HumanGatePanel.jsx`

**Interfaces:**
- Consumes: `createGateCodeDataSource` (Task 2), `CodeChangesWorkbench` gate-capabilities (Task 3).
- Produces: `HumanGatePanel` — рендер `<CodeChangesWorkbench editMode="buffered" filterPaths={...} viewedTracking forms decorations contextMenu onViewedChange onSelectPath dataSource={gateDataSource} />`. Локальный state гейта, относящийся к загрузке diff/changes/tree/markdownViewTab, удаляется.

- [ ] **Step 1: Убедиться, что characterization + existing тесты зелёные (базовая линия)**

Run: `cd frontend && npx vitest run src/components/run/HumanGatePanel.test.jsx src/components/run/HumanGatePanel.characterization.test.jsx`
Expected: PASS (базовая линия перед рефактором).

- [ ] **Step 2: Ввести gate data source + editable-конфиг в `HumanGatePanel`**

В `HumanGatePanel.jsx`:
1. Импортировать: `import CodeChangesWorkbench from '../../components/code/CodeChangesWorkbench.jsx';` и `import { createGateCodeDataSource } from '../../components/code/gateCodeDataSource.js';`.
2. Удалить импорты, ставшие ненужными для просмотра: `Editor, DiffEditor` из `@monaco-editor/react`, `Tree`, `Tabs` (если больше не нужны), локальные `buildTree`, `detectLanguage`, `STATUS_LABELS`. **НЕ удалять** `encodeBase64` пока (Step 5 переносит submit) — либо сразу импортировать из `./code/base64.js` и удалить локальную копию.
3. Сохранить `editableArtifacts`, `editablePaths`, `matchesAnyEditablePath`-логику (для `filterPaths` и submit).
4. Построить data source (мемоизированный по `gateId` и `reviewHeadSha`):

```jsx
const gateDataSource = useMemo(
  () => createGateCodeDataSource(gateId, { reviewHeadSha: isTakeoverInProgress ? takeoverReview.headSha : undefined }),
  [gateId, isTakeoverInProgress, takeoverReview.headSha],
);
```

> **Точка интеграции (Фаза 1):** `refreshKey` для гейта — гейт делает `refresh()` вручную (после approve/rework), не поллит. Передать в workbench инкрементируемый `refreshKey`, бампаемый после `refresh()`, чтобы workbench перечитывал changes. Если Фаза 1 `useCodeWorkbench` уже перечитывает по смене `dataSource`-identity — достаточно бампать identity. Сверить.

- [ ] **Step 3: Заменить правый пейн (Col lg=18) на `CodeChangesWorkbench`**

Заменить весь блок `<Col xs={24} lg={18} ...>` (карточка с editor-title, `markdownViewTab`, все ветки `Editor`/`DiffEditor`/`MarkdownPreview`/patch) и левый `<Col ... Changed Files ... Tree>` на единый layout с workbench. Сохранить `Node instruction`-карточку (это не код-поверхность):

```jsx
<Row gutter={[16, 16]} className="human-gate-main-row">
  <Col xs={24} lg={6} className="human-gate-sidebar-col">
    <div className="human-gate-sidebar-stack">
      <Card title="Node instruction" className="human-gate-node-instruction-card">
        <pre className="human-gate-main-instruction-content">{userInstructions || '—'}</pre>
      </Card>
    </div>
  </Col>
  <Col xs={24} lg={18} className="human-gate-main-col">
    <Card className="human-gate-main-card" bodyStyle={{ padding: 0, height: '100%' }}>
      {isGateWaitingForAnotherRole ? (
        <div className="human-gate-fill-pane" style={{ display: 'grid', placeItems: 'center', padding: 24 }}>
          <Alert type="error" showIcon message={gateRoleWarningText}
            description={`Only ${gateAssigneeRoleLabel} can continue this gate.`} style={{ maxWidth: 560 }} />
        </div>
      ) : showTakeoverEmptyDiffState ? (
        <div className="human-gate-fill-pane" style={{ display: 'grid', placeItems: 'center', padding: 24 }}>
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={(
            <Space direction="vertical" size={6} style={{ maxWidth: 520 }}>
              <Text strong>Diff is empty for now</Text>
              <Text type="secondary">Make changes in the remote repository, commit and push them, then click Pull Diff here.</Text>
            </Space>
          )} />
        </div>
      ) : (
        <div style={{ height: '100%', minHeight: 0 }}>
          <CodeChangesWorkbench
            dataSource={gateDataSource}
            refreshKey={workbenchRefreshKey}
            showFullTree={false}
            editMode="buffered"
            filterPaths={isInput ? editablePaths : null}
            viewedTracking
            onViewedChange={handleViewedChange}
            onSelectPath={setSelectedPath}
            forms={isInput}
            decorations={reworkDecorations}
            contextMenu={canUseRework ? openAddRequestFromContext : undefined}
          />
        </div>
      )}
    </Card>
  </Col>
</Row>
```

Где:
- `workbenchRefreshKey` — новый `useState(0)`, бампается в конце `refresh()`.
- `handleViewedChange = useCallback((viewedPathsArr, total) => { setViewedFiles(new Set(viewedPathsArr)); }, [])` — сохраняем существующий `viewedCount`/`Progress` в summary (он читает `viewedFiles`/`totalFiles`; `totalFiles` теперь = `total`). Хранить `total` в отдельном state, если нужно точное число в Progress.
- `reworkDecorations` — массив декораций (Task 5); пока `undefined`.
- `openAddRequestFromContext` — обёртка над существующим `openAddRequestModalFromSelection` (Task 5); пока `undefined`.

> **Точка интеграции:** удалить теперь-мёртвый code: эффект `loadDiff`, `selectedGitChange`/`originalContent`/`modifiedContent`/`patchContent`/`loadingDiff`, `applyReworkDecorations`/decoration-refs (перенос в Task 5), `treeData`/`buildTree`, `markdownViewTab`-эффекты, `editorTitleRef`/width-логику, fullscreen preview. Компилятор/линтер укажет неиспользуемое. `viewedCount`/`totalFiles` в summary-Card остаются, но питаются из `handleViewedChange`.

- [ ] **Step 4: Прогнать role-aware + characterization тесты**

Run: `cd frontend && npx vitest run src/components/run/HumanGatePanel.test.jsx src/components/run/HumanGatePanel.characterization.test.jsx`
Expected: role-aware — PASS; characterization — `filterPaths`-тест PASS, submit-тесты могут временно упасть (submit-буфер переносится в Step 5). Если submit-тесты падают на этом шаге — это ожидаемо, чиним в Step 5.

- [ ] **Step 5: Перенести submit-input на буфер workbench**

Гейт больше не владеет `editedByPath` для UI-редактирования (это делает `useCodeWorkbench` внутри workbench, `editMode='buffered'`). Submit собирает буфер из workbench. Есть два варианта; выбираем **lift-up буфера наружу через колбэк** (минимально инвазивно, не требует ref в workbench):

Добавить в `CodeChangesWorkbench` (Task 3, догрузка) проп `onBufferChange?(editsByPath)` — уведомление о dirty-буфере:

```jsx
// в CodeChangesWorkbench, после wb = useCodeWorkbench(...):
useEffect(() => {
  if (onBufferChange) onBufferChange(wb.editedByPath || {});
}, [onBufferChange, wb.editedByPath]);
```

> **Точка интеграции (Фаза 1):** сверить, что `useCodeWorkbench` экспонирует `editedByPath` (map path→content). В образце Фазы 1 буфер называется `editedByPath` (state в хуке) — но наружу возвращается `isDirty`/`editedContent`, не сам map. **Если map наружу не отдаётся — добавить в возвращаемый объект `useCodeWorkbench` поле `editedByPath`** (тривиально) ЛИБО добавить `getBuffer()`. Это единственная правка контракта Фазы 1, требуемая гейтом; отметить в PR.

В `HumanGatePanel`:

```jsx
const [gateBuffer, setGateBuffer] = useState({}); // path -> edited content
const handleBufferChange = useCallback((buf) => setGateBuffer(buf || {}), []);
// ...передать onBufferChange={handleBufferChange} в workbench.
```

Переписать `submitInput` — собирать изменённые артефакты из `gateBuffer` (сохранив семантику: только изменённые, валидировать форму):

```jsx
const submitInput = async () => {
  if (!gate) return;
  const changedArtifacts = editableArtifacts
    .map((artifact) => ({ artifact, content: gateBuffer[artifact.path] }))
    .filter(({ content, artifact }) => content !== undefined && content !== (artifact.content || ''));
  if (changedArtifacts.length === 0) {
    message.warning('No editable artifacts changed');
    return;
  }
  for (const { content } of changedArtifacts) {
    const formError = validateHumanForm(isHumanForm(content));
    if (formError) { message.warning(formError); return; }
  }
  setSubmitting('submit');
  try {
    await gateDataSource.submitBuffer({
      expectedGateVersion: gate.resource_version,
      comment: 'submitted from unified human gate',
      edits: changedArtifacts.map(({ artifact, content }) => ({
        artifactKey: artifact.artifact_key,
        path: artifact.path,
        scope: artifact.scope || 'run',
        content,
      })),
    });
    message.success('Input submitted');
    goBack();
  } catch (err) {
    message.error(err.message || 'Failed to submit input');
    await refresh();
  } finally {
    setSubmitting(null);
  }
};
```

> **Точка интеграции:** ключ буфера — `artifact.path`. Убедиться, что `useCodeWorkbench` буферизует по тому же `selectedPath`, что и `filterPaths`-элемент (гейтовые changes отфильтрованы по `editablePaths`, а `editableArtifacts[].path` — это `artifact.path`). Если `matchesAnyEditablePath` даёт расхождение git-path vs artifact-path — маппить в `handleBufferChange` через `editableArtifacts` (найти артефакт по `matchesAnyEditablePath(bufKey, [artifact.workspace_path||artifact.path])`). Это ровно то расхождение, что решает `matchesEditablePath` в текущем коде — сохранить.

- [ ] **Step 6: Прогнать characterization — все зелёные**

Run: `cd frontend && npx vitest run src/components/run/HumanGatePanel.characterization.test.jsx`
Expected: PASS (filterPaths, submit-input с base64, submit без изменений). Если селекторы монако-редактора изменились (теперь редактор внутри workbench) — обновить характеризацию, чтобы она находила редактор в новом DOM, сохранив проверяемое поведение (тело submit-input, base64, фильтрация).

- [ ] **Step 7: Commit**

```bash
git add frontend/src/components/run/HumanGatePanel.jsx frontend/src/components/code/CodeChangesWorkbench.jsx
git commit -m "refactor(frontend): gate renders shared CodeChangesWorkbench; submit-input via buffer"
```

---

## Task 5: Перенести rework-декорации и контекстное меню на workbench

Восстановить гейт-специфику, привязанную к Monaco: rework-декорации диапазонов (glyph-маркеры) и контекстное меню «Request Rework» (scope file/selection). Они теперь подаются в workbench через `decorations`/`contextMenu` capabilities (Task 3), а вычисляются в `HumanGatePanel` из `reworkRequests`/`selectedPath`.

**Files:**
- Modify: `frontend/src/components/run/HumanGatePanel.jsx`
- Modify: `frontend/src/components/code/FileEditorPane.jsx` (проброс decorations/contextMenu в Monaco — если Фаза 2 ещё не сделала)
- Create: `frontend/src/components/run/HumanGatePanel.rework.test.jsx`

**Interfaces:**
- Consumes: `contextMenu?: (ctx: { selectedText, range, path }) => void` и `decorations?: Decoration[]` из `FileEditorPane`.
- Produces: `reworkDecorations` (мемо из `reworkRequests` + `selectedPath`) и `openAddRequestFromContext(ctx)` в `HumanGatePanel`.

- [ ] **Step 1: Написать падающий тест rework-контекстного меню**

Create `frontend/src/components/run/HumanGatePanel.rework.test.jsx`:

```jsx
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import HumanGatePanel from './HumanGatePanel.jsx';
import { apiRequest } from '../../api/request.js';

const authState = { user: { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] }, loading: false };
vi.mock('../../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../../auth/AuthContext.jsx', () => ({ useAuth: () => authState }));
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange }) => (
    <textarea data-testid="editor" value={value ?? ''} onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));
vi.mock('../HumanFormViewer.jsx', () => ({
  default: () => <div>Human form viewer</div>, isHumanForm: () => null, validateHumanForm: () => null,
}));

function mockApprovalGate() {
  const run = { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
    current_gate: { gate_id: 'gate-1', run_id: 'run-1', node_id: 'review', gate_kind: 'human_approval',
      status: 'awaiting_decision', assignee_role: 'PRODUCT_OWNER', resource_version: 2,
      payload: { user_instructions: 'Review.', human_input_artifacts: [] } } };
  const changes = { gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval', status_label: 'Ready',
    git_changes: [{ path: 'src/a.js', status: 'modified', added: 1, removed: 0, is_binary: false }],
    git_summary: { files_changed: 1, added_lines: 1, removed_lines: 0, status_label: 'Ready' },
    focus_file_path: 'src/a.js', review_base_head_sha: 'b', review_head_sha: 'h' };
  apiRequest.mockImplementation(async (path, opts) => {
    if (path === '/runs/run-1') return run;
    if (path === '/gates/gate-1/changes') return changes;
    if (path.startsWith('/gates/gate-1/diff')) return { original_content: 'x', modified_content: 'y', patch: 'p' };
    if (path === '/gates/gate-1/request-rework' && opts?.method === 'POST') { mockApprovalGate._rework = JSON.parse(opts.body); return {}; }
    throw new Error(`Unexpected: ${path}`);
  });
}

describe('HumanGatePanel — rework requests (behavior to preserve)', () => {
  beforeEach(() => { authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] }; apiRequest.mockReset(); });
  afterEach(() => { vi.clearAllMocks(); document.body.innerHTML = ''; mockApprovalGate._rework = undefined; });

  it('Rework drawer шлёт request-rework с keep_changes и instruction', async () => {
    mockApprovalGate();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('a.js');
    fireEvent.click(screen.getByRole('button', { name: /^rework$/i }));
    const textareas = await screen.findAllByRole('textbox');
    fireEvent.change(textareas[0], { target: { value: 'please fix imports' } });
    fireEvent.click(screen.getByRole('button', { name: /request rework/i }));
    await waitFor(() => expect(mockApprovalGate._rework).toBeTruthy());
    expect(mockApprovalGate._rework.instruction).toContain('please fix imports');
    expect(mockApprovalGate._rework.keep_changes).toBe(true);
  });
});
```

> **Точка интеграции:** селекторы drawer'а (порядок textbox) зависят от текущего DOM. Если хрупко — добавить `aria-label`/`data-testid` к rework-instruction полю в `HumanGatePanel` (не меняя поведение). Тест характеризует, что rework-drawer и `request-rework` **не сломаны** миграцией.

- [ ] **Step 2: Запустить — определить статус**

Run: `cd frontend && npx vitest run src/components/run/HumanGatePanel.rework.test.jsx`
Expected: если drawer сохранён из Task 4 — PASS сразу (rework-действия не трогались). Тогда этот тест — просто закрепление. Если контекстное меню/декорации были удалены в Task 4 и тест на них добавлен — FAIL, чинится в Step 3.

- [ ] **Step 3: Восстановить `reworkDecorations` и `openAddRequestFromContext`**

В `HumanGatePanel` вернуть (в терминах capability-пропов, без прямого Monaco-ref):

```jsx
// Декорации для активного файла: диапазоны rework-запросов текущего пути.
const reworkDecorations = useMemo(() => {
  if (!canUseRework || !selectedPath) return [];
  return reworkRequests
    .filter((r) => matchesEditablePath(r.path || '', selectedPath) || matchesEditablePath(selectedPath, r.path || ''))
    .map((r, i) => ({
      startLineNumber: Number.isInteger(r?.range?.startLineNumber) && r.range.startLineNumber > 0 ? r.range.startLineNumber : 1,
      message: `Rework request #${i + 1}\n\n${r.instruction || ''}`,
    }));
}, [canUseRework, reworkRequests, selectedPath]);

// Контекстное меню «Request Rework»: получает выделение из FileEditorPane.
const openAddRequestFromContext = useCallback((ctx) => {
  if (!selectedPath) { message.warning('Select a file first'); return; }
  const hasSelection = ctx?.selectedText && ctx?.range;
  setRequestDraft(hasSelection
    ? { scope: 'selection', path: selectedPath, selectedText: ctx.selectedText, range: ctx.range, instruction: '' }
    : { ...EMPTY_REQUEST_DRAFT, scope: 'file', path: selectedPath });
  setAddRequestModalOpen(true);
}, [selectedPath]);
```

> **Точка интеграции (Фаза 2):** `FileEditorPane` должен (а) отрисовать `decorations` как Monaco glyph-декорации (`editor.deltaDecorations`, `linesDecorationsClassName='human-gate-rework-marker-line'`, `glyphMargin: true`), (б) на правый клик собрать `{ selectedText, range }` из выделения и вызвать `contextMenu(ctx)`, показав пункт «Request Rework». Это перенос логики из `HumanGatePanel.jsx` строк 725-782 (`applyReworkDecorations`) и 822-857 (`openAddRequestModalFromSelection`) внутрь `FileEditorPane`. **Реализовать в `FileEditorPane`, если Фаза 2 ещё не добавила decorations/contextMenu-проп.** CSS-классы (`human-gate-rework-marker-*`) уже есть в стилях — переиспользовать.

- [ ] **Step 4: Прогнать rework + все гейт-тесты**

Run: `cd frontend && npx vitest run src/components/run/HumanGatePanel`
Expected: PASS (role-aware, characterization, rework).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/run/HumanGatePanel.jsx \
        frontend/src/components/run/HumanGatePanel.rework.test.jsx \
        frontend/src/components/code/FileEditorPane.jsx
git commit -m "feat(frontend): gate rework decorations & context menu via workbench capabilities"
```

---

## Task 6: Финальная зачистка гейт-монолита и проверка целостности

Удалить весь мёртвый код после миграции, убедиться в отсутствии сломанных импортов, прогнать полный фронт-набор и сборку. Проверить, что все 4 контура (`human_input` submit/фильтрация/форма, `human_approval` review/rework/takeover/chat/viewed) работают.

**Files:**
- Modify: `frontend/src/components/run/HumanGatePanel.jsx`

**Interfaces:**
- Никаких новых. Только удаление dead code и верификация.

- [ ] **Step 1: Удалить мёртвый код в `HumanGatePanel.jsx`**

Удалить (проверить, что не используются grep'ом внутри файла):
- `buildTree`, `pathSegments` (если не нужен submit), `detectLanguage`, `STATUS_LABELS`, `formatRange` (если декорации-message его не зовёт — оставить), `compactPathForHeader`/`truncateMiddle`/`normalizePath` (если больше не нужны для header — оставить `normalizePath`/`matchesEditablePath` для submit/decorations).
- state: `originalContent`, `modifiedContent`, `patchContent`, `loadingDiff`, `diffMode`, `markdownViewTab`, `isPreviewFullscreen`, `editorTitleWidth`, decoration-refs (`diffEditorRef`, `modifiedEditorRef`, `reworkDecorationIdsRef`), `contextMenuState` (если меню полностью в FileEditorPane).
- эффекты: `loadDiff`, editor-title width, context-menu close, markdown-tab reset, fullscreen, `applyReworkDecorations` и его cleanup.
- локальную `encodeBase64` (заменена импортом из `./code/base64.js`).
- unused antd-импорты (`Tree`, `Tabs`, `DiffEditor`, `Editor`, `Segmented`, `Progress` — оставить `Progress`, он в summary; `Grid` если больше не нужен `screens`).

Оставить нетронутым: summary-Card с кнопками и `viewedCount`/`Progress`, все drawer'ы (approve/rework/takeover/chat), Modal «Request Rework», `approve`/`requestRework`/`startTakeover`/`continueTakeover`/`sendChatMessage`/`openChat`, `submitInput` (переписан в Task 4), rework-state (`reworkRequests`/`requestDraft`/`addRequestModalOpen`/`keepChanges`/`reworkSessionPolicy`/...).

- [ ] **Step 2: Прогнать все гейт- и code-тесты**

Run: `cd frontend && npx vitest run src/components/run/HumanGatePanel src/components/code/`
Expected: PASS — все.

- [ ] **Step 3: Прогнать полный фронт-набор**

Run: `cd frontend && npm test`
Expected: PASS — включая `RunDetailView.test.jsx`, `App.productOwnerCatalogAccess.test.jsx`, `ProductPipelineMvp.runs.test.jsx` (они рендерят гейт в контексте — проверяют отсутствие регресса интеграции).

- [ ] **Step 4: Сборка фронта (нет сломанных импортов/dead exports)**

Run: `cd frontend && npm run test:build`
Expected: build успешен, без ошибок неиспользуемых/отсутствующих импортов.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/run/HumanGatePanel.jsx
git commit -m "refactor(frontend): remove dead gate code surface after workbench migration"
```

---

## Финальная проверка Фазы 4

- [ ] **Frontend:** `cd frontend && npm test` — все зелёные (особенно `HumanGatePanel.*`, `gateCodeDataSource`, `CodeChangesWorkbench.gateCaps`, `base64`).
- [ ] **Сборка:** `cd frontend && npm run test:build` — успех.
- [ ] **Ручная проверка (H2):** запустить backend (`./gradlew bootRun`) и frontend (`npm run dev`).
  - `human_approval`-гейт: список файлов = только изменённые; дифф рендерится; viewed-прогресс растёт при выборе файлов; approve с комментарием; rework (context-menu «Request Rework», scope file/selection, декорации), keep vs discard; takeover start/continue/pull-diff/empty-diff; chat ask.
  - `human_input`-гейт: список = только `human_input_artifacts` (filterPaths); редактирование файла-артефакта в Monaco; опросник (Форма↔JSON, Фаза 3); submit-input отправляет только изменённые артефакты с корректным base64; submit без изменений → предупреждение.
- [ ] **Diff behavior-preserving:** сравнить с записанным поведением до фазы — approve/rework/takeover/chat/submit-input идентичны.

---

## Self-Review (проверено при написании плана)

- **Покрытие спеки (Фаза 4):**
  - `createGateCodeDataSource` с `loadChanges`(git_changes/git_summary/focus_file_path/review_*_sha)/`loadDiff`/`loadFile`/`submitBuffer`→submit-input, base64 через TextEncoder+btoa, **без saveFile** — Task 2 ✓.
  - Расширение capabilities: `editMode='buffered'`, `forms`, `viewedTracking`, `decorations`, `contextMenu`, `filterPaths`, по умолчанию выключены — Task 3 ✓.
  - `HumanGatePanel` выбрасывает инлайновый Monaco/DiffEditor/`buildTree`/загрузку changes-diff/`markdownViewTab`, рендерит `CodeChangesWorkbench` с buffered+gate-caps; действия (approve/rework/takeover/chat) остаются (Фаза 5 — их декомпозиция) — Task 4-6 ✓.
  - `gate_kind` `human_input`/`human_approval`, `isInput`/`isApproval` сохранены — Task 4 ✓.
  - Anti-regression **первым делом** (Task 1) + держим зелёными весь путь (Task 2-6) — ✓.
  - Ключевые факты из монолита учтены: `changedArtifacts`-фильтр (только изменённые) + `validateHumanForm` перед submit (Task 4 Step 5); `editableArtifacts = gate.payload.human_input_artifacts`, `editablePaths`+`matchesAnyEditablePath` фильтрация (Task 3-4); `viewedFiles`/`viewedCount` (Task 3-4); focus-файл из `focus_file_path` (Task 2 `focusFilePath`) — ✓.
- **Плейсхолдеры:** нет — каждый шаг с полным или репрезентативным кодом и командой запуска. Репрезентативные места явно помечены «Точка интеграции (Фаза N)».
- **Согласованность типов:**
  - `submitBuffer({ expectedGateVersion, comment, edits: [{ artifactKey, path, scope, content }] })` — одинаково в тесте адаптера (Task 2 Step 5), реализации адаптера (Task 2 Step 7), вызове гейта (Task 4 Step 5).
  - Тело submit-input: `{ expected_gate_version, artifacts:[{artifact_key, path, scope, content_base64}], comment }` — соответствует текущему монолиту (строки 965-977) и спеке ✓.
  - `loadChanges` возвращает общий контракт (`changes`/`files_changed`/`added`/`removed`) + гейт-расширения (`focusFilePath`/`reviewBaseHeadSha`/`reviewHeadSha`/`statusLabel`); `filterPaths` — `editablePaths` (из `artifact.workspace_path||path`) ✓.
  - `viewedTracking` → `onViewedChange(viewedPaths[], total)` согласован между Task 3 (workbench) и Task 4 (`handleViewedChange`) ✓.
- **Зависимости от Фаз 1-3 (явные точки интеграции, требующие сверки перед реализацией):**
  1. `useCodeWorkbench` контракт (Фаза 1): shape `loadChanges`, наличие `editedContent`/`isDirty`; **нужно, чтобы хук отдавал наружу `editedByPath` map** (Task 4 Step 5) — единственная правка контракта Фазы 1, отмечена.
  2. `FileEditorPane` (Фаза 1/2): приём `forms`/`decorations`/`contextMenu` — либо расширить, либо использовать имена Фазы 2 (Task 3 Step 4, Task 5 Step 3).
  3. `FormArtifactEditor` (Фаза 3): включается `forms={isInput}` (Task 4); сериализация формы в буфер — владелец `FormArtifactEditor`, submit читает `gateBuffer[artifact.path]`.
  4. `refreshKey`/dataSource-identity семантика перечитывания (Фаза 1) — Task 4 Step 2.
  5. `matchesAnyEditablePath`/`matchesEditablePath` в `codeReview.js` — переиспользовать, если Фаза 2/3 уже вынесла (Task 3 Step 3).
- **Backend:** не трогается — контракты `/gates/{id}/changes|diff|submit-input` уже существуют (подтверждено `RuntimeApiContractTest`: `git_changes`/`git_summary.files_changed`/`status_label`, `diff.{patch,original_content,modified_content}`, submit-input `artifact_key`). Backend-тесты не добавляются.
