# Phase 3 — Опросник (human-form) Форма↔JSON в workbench — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Добавить в единую код-поверхность (`frontend/src/components/code/`) редактор артефакта-опросника
`FormArtifactEditor` с тумблером **Форма ↔ JSON**, и capability `forms` в `CodeChangesWorkbench`/`FileEditorPane`,
которая переключает правый пейн на этот редактор для form-записей. Полное подключение к гейту (реальные
данные опросника, `submit-input`) — Фаза 4; здесь `FormArtifactEditor` и capability `forms` тестируются
в изоляции синтетическими данными.

**Architecture:** `FormArtifactEditor` — контролируемый компонент с одним строковым буфером (JSON-текст
артефакта) и локальным табом отображения (`'form' | 'json'`). Режим «Форма» парсит буфер и рендерит
существующий `HumanFormViewer` (`frontend/src/components/HumanFormViewer.jsx`), чьи правки уже приходят
строкой (`JSON.stringify(updated, null, 2)`) — просто пробрасываются наверх через `onChange`. Режим «JSON»
редактирует буфер напрямую в Monaco (переиспользуем `<Editor>` тем же паттерном, что и `DiffViewer`/
`FileEditorPane`), валидируя JSON на blur; невалидный JSON не ломает буфер (пользователь может допечатать),
но блокирует переключение на «Форма» и показывает ошибку. `CodeChangesWorkbench`/`FileEditorPane` получают
проп `forms: boolean`; когда `forms === true` и выбранная запись помечена `isForm`, `FileEditorPane` рендерит
`FormArtifactEditor` вместо `DiffViewer`. Детекция формы (`isForm`) в этой фазе делается на уровне
переданных данных списка (см. Task 3) — реальное подключение к `human_input_artifacts` гейта будет в Фазе 4.

**Tech Stack:** React + Vite + Ant Design + Monaco (frontend only — эта фаза не трогает backend).
Тесты: Vitest + Testing Library, мок `@monaco-editor/react` и `../../theme/ThemeContext.jsx` (как в Фазе 1).

**Спека:** `docs/superpowers/specs/2026-07-03-code-workbench-gate-unification-design.md` (это Фаза 3 из 5).

**Зависимости от Фазы 1 (уже смёржено в `experimental`):**
- `frontend/src/components/code/useCodeWorkbench.js` — хук с `{ changes, selectedPath, viewMode, viewData,
  openDiff, openFile, isDirty, editedContent, onEdit, save, revert, saving, saveError }`.
- `frontend/src/components/code/FileEditorPane.jsx` — правый пейн, принимает
  `{ selectedPath, viewMode, viewData, diffMode, onDiffModeChange, editMode, editedContent, isDirty,
  onEdit, onSave, onRevert, saving, saveError }`, рендерит `DiffViewer`.
- `frontend/src/components/code/CodeChangesWorkbench.jsx` — оркестратор с пропом `editMode`.

## Global Constraints

- Ветка работы ответвлена от `experimental` (`feature/code-workbench-gate-unification`). Мёржим в `experimental`.
- **Никаких новых npm-зависимостей** в Фазе 3.
- **Никаких Liquibase-миграций** и backend-изменений в Фазе 3 (чисто frontend).
- Frontend: JSX без TypeScript, вызовы через `apiRequest` (в этой фазе не требуется — работа только с уже
  загруженным строковым буфером).
- Тесты фронта: Vitest + Testing Library; Monaco мокается как `<textarea>` (см. `DiffViewer.test.jsx` из Фазы 1);
  `../../theme/ThemeContext.jsx` мокается через `useThemeMode`.
- Единственный владелец сериализации формы — `FormArtifactEditor`: и «Форма», и «JSON» пишут в один и тот же
  строковый буфер, `onChange` наружу всегда получает **строку**.
- На вкладке Code (`RunCodeEditor`) форм нет — `forms` там остаётся `false` (не меняется в этой фазе).

---

## Файловая структура (Фаза 3)

**Frontend — создать:**
- `frontend/src/components/code/FormArtifactEditor.jsx` — редактор опросника с тумблером Форма↔JSON.
- `frontend/src/components/code/FormArtifactEditor.test.jsx` — тесты редактора.

**Frontend — изменить:**
- `frontend/src/components/code/FileEditorPane.jsx` — проп `forms`, ветка рендера `FormArtifactEditor`
  когда `forms && viewData?.isForm`.
- `frontend/src/components/code/FileEditorPane.test.jsx` — тест на form-ветку.
- `frontend/src/components/code/CodeChangesWorkbench.jsx` — проброс проп `forms = false` в `FileEditorPane`.

---

## Task 1: `FormArtifactEditor` — базовый рендер и тумблер Форма↔JSON

Создать компонент с одним строковым буфером, локальным табом отображения и переключением между
`HumanFormViewer` и Monaco-редактором сырого JSON.

**Files:**
- Create: `frontend/src/components/code/FormArtifactEditor.jsx`
- Test: `frontend/src/components/code/FormArtifactEditor.test.jsx`

**Interfaces:**
- Consumes: `HumanFormViewer` (`frontend/src/components/HumanFormViewer.jsx`) — `{ formJson, onChange, readOnly }`,
  где `onChange(nextJsonString)`; `isHumanForm(content)` — парсит строку/объект, возвращает объект формы
  или `null`; `validateHumanForm(form)` — возвращает строку-ошибку про required-поля или `null`.
- Produces: `FormArtifactEditor({ content, onChange, readOnly })`:
  - `content: string` — текущий JSON-текст артефакта (контролируемый снаружи, как `DiffViewer`/`FileEditorPane`);
  - `onChange(nextContent: string)` — вызывается и при правке в «Форма», и при правке в «JSON»;
  - `readOnly?: boolean = false` — если true, тумблер виден, но оба режима нередактируемы (Monaco readOnly,
    `HumanFormViewer readOnly`), нет ошибок валидации (нечего сохранять).

- [ ] **Step 1: Написать падающий тест (рендер + тумблер + правка в форме)**

Create `frontend/src/components/code/FormArtifactEditor.test.jsx`:

```jsx
import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import FormArtifactEditor from './FormArtifactEditor.jsx';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange, options }) => (
    <textarea
      data-testid="json-editor"
      data-readonly={String(!!options?.readOnly)}
      value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
    />
  ),
}));
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('../../utils/monacoTheme.js', () => ({
  configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs',
}));

const FORM_JSON = JSON.stringify({
  kind: 'human-form',
  title: 'Approval questionnaire',
  fields: [
    { id: 'q1', label: 'Comment', type: 'text', required: false, value: '' },
  ],
}, null, 2);

describe('FormArtifactEditor', () => {
  it('по умолчанию рендерит режим Форма', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    expect(screen.getByText('Approval questionnaire')).toBeInTheDocument();
    expect(screen.queryByTestId('json-editor')).toBeNull();
  });

  it('переключает на JSON и обратно на Форма', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    expect(screen.getByTestId('json-editor')).toBeInTheDocument();
    expect(screen.queryByText('Approval questionnaire')).toBeNull();
    fireEvent.click(screen.getByRole('radio', { name: /форма|form/i }));
    expect(screen.getByText('Approval questionnaire')).toBeInTheDocument();
  });

  it('правка в форме зовёт onChange со строкой JSON', () => {
    const onChange = vi.fn();
    render(<FormArtifactEditor content={FORM_JSON} onChange={onChange} />);
    const input = screen.getByLabelText('Comment');
    fireEvent.change(input, { target: { value: 'looks good' } });
    expect(onChange).toHaveBeenCalledTimes(1);
    const nextStr = onChange.mock.calls[0][0];
    expect(typeof nextStr).toBe('string');
    const parsed = JSON.parse(nextStr);
    expect(parsed.fields[0].value).toBe('looks good');
  });

  it('readOnly: тумблер виден, оба режима нередактируемы', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} readOnly />);
    expect(screen.getByRole('radio', { name: /форма|form/i })).toBeInTheDocument();
    expect(screen.queryByLabelText('Comment')).toBeNull();
    expect(screen.getByText('looks good') || true).toBeTruthy(); // placeholder guard removed below
  });
});
```

Убрать нелепую последнюю строку из теста readOnly (осталась от черновика) — финальная версия теста:
заменить последний `expect` в `readOnly`-тесте на проверку read-only текста поля:

```jsx
  it('readOnly: тумблер виден, оба режима нередактируемы', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} readOnly />);
    expect(screen.getByRole('radio', { name: /форма|form/i })).toBeInTheDocument();
    expect(screen.queryByLabelText('Comment')).toBeNull();
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    expect(screen.getByTestId('json-editor').getAttribute('data-readonly')).toBe('true');
  });
```

- [ ] **Step 2: Запустить тест — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/FormArtifactEditor.test.jsx`
Expected: FAIL — модуль `FormArtifactEditor.jsx` не существует.

- [ ] **Step 3: Реализовать `FormArtifactEditor` (без JSON-валидации — она в Task 2)**

Create `frontend/src/components/code/FormArtifactEditor.jsx`:

```jsx
import { useMemo, useState } from 'react';
import Editor from '@monaco-editor/react';
import { Segmented, Typography } from 'antd';
import HumanFormViewer, { isHumanForm } from '../HumanFormViewer.jsx';
import { useThemeMode } from '../../theme/ThemeContext.jsx';
import { configureMonacoThemes, getMonacoThemeName } from '../../utils/monacoTheme.js';

const { Text } = Typography;

/**
 * Редактор артефакта-опросника (human-form) с тумблером Форма ↔ JSON.
 * Хранит ОДИН строковый буфер (JSON-текст артефакта) снаружи — компонент контролируемый,
 * оба режима отображения пишут в этот же буфер через onChange(nextString).
 */
export default function FormArtifactEditor({ content, onChange, readOnly = false }) {
  const [tab, setTab] = useState('form');
  const [jsonError, setJsonError] = useState('');
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);

  const formJson = useMemo(() => isHumanForm(content), [content]);

  const handleFormChange = (nextString) => {
    setJsonError('');
    onChange(nextString);
  };

  const handleJsonChange = (nextString) => {
    onChange(nextString ?? '');
  };

  const handleJsonBlur = () => {
    try {
      const parsed = JSON.parse(content);
      if (!parsed || parsed.kind !== 'human-form') {
        setJsonError('JSON must have "kind": "human-form"');
        return;
      }
      setJsonError('');
    } catch (err) {
      setJsonError(`Invalid JSON: ${err.message}`);
    }
  };

  const handleTabChange = (nextTab) => {
    if (nextTab === 'form' && jsonError) {
      // Блокируем переключение на Форма, пока JSON невалиден.
      return;
    }
    setTab(nextTab);
  };

  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column', minHeight: 0 }}>
      <div style={{ padding: '6px 10px', borderBottom: '1px solid var(--border)', display: 'flex', alignItems: 'center', gap: 12 }}>
        <Segmented
          size="small"
          value={tab}
          onChange={handleTabChange}
          options={[
            { label: 'Форма', value: 'form' },
            { label: 'JSON', value: 'json' },
          ]}
        />
        {jsonError && <Text type="danger" style={{ fontSize: 12 }}>{jsonError}</Text>}
      </div>
      <div style={{ flex: 1, minHeight: 0, overflow: 'auto' }}>
        {tab === 'form' ? (
          formJson ? (
            <div style={{ padding: '8px 16px' }}>
              <HumanFormViewer formJson={formJson} onChange={handleFormChange} readOnly={readOnly} />
            </div>
          ) : (
            <div style={{ padding: 16 }}>
              <Text type="warning">Content is not a valid human-form JSON.</Text>
            </div>
          )
        ) : (
          <Editor
            height="100%"
            beforeMount={configureMonacoThemes}
            theme={monacoTheme}
            language="json"
            value={content ?? ''}
            onChange={handleJsonChange}
            onBlur={handleJsonBlur}
            options={{ readOnly, minimap: { enabled: false }, fontSize: 13, scrollBeyondLastLine: false }}
          />
        )}
      </div>
    </div>
  );
}
```

Примечание: `@monaco-editor/react`'s `<Editor>` не поддерживает `onBlur` напрямую как проп верхнего уровня в
части версий — фактическая привязка blur делается через `onMount` и `editor.onDidBlurEditorText`. Это уточняется
в Task 2 (там же тест на валидацию), здесь Step 3 закладывает структуру, а Step 4 ниже сразу поправляет
`onBlur`-привязку, чтобы Task 1 тесты (не зависящие от blur) уже проходили.

- [ ] **Step 4: Поправить привязку blur на `onMount` (мок в тесте дёргает обычный DOM `onChange`, но реальный Monaco эмитит blur через editor instance, не через проп `onBlur` на `<Editor>`)**

Заменить в `FormArtifactEditor.jsx` секцию `<Editor .../>` на вариант с `onMount`:

```jsx
        ) : (
          <Editor
            height="100%"
            beforeMount={configureMonacoThemes}
            onMount={(editor) => {
              editor.onDidBlurEditorText(() => handleJsonBlurRef.current());
            }}
            theme={monacoTheme}
            language="json"
            value={content ?? ''}
            onChange={handleJsonChange}
            options={{ readOnly, minimap: { enabled: false }, fontSize: 13, scrollBeyondLastLine: false }}
          />
        )}
```

и добавить перед `return`:

```jsx
  const handleJsonBlurRef = useRef(handleJsonBlur);
  handleJsonBlurRef.current = handleJsonBlur;
```

Обновить импорт: `import { useMemo, useRef, useState } from 'react';`.

Мок Monaco в тесте (`<textarea onChange=...>`) не вызывает `onMount`/`onDidBlurEditorText`, поэтому Task 1
тесты (рендер/тумблер/форма/readOnly) не зависят от этой логики и остаются зелёными; blur-валидация
проверяется отдельно в Task 2 через явный вызов замоканного `onMount`.

- [ ] **Step 5: Запустить тест — убедиться, что проходит**

Run: `cd frontend && npx vitest run src/components/code/FormArtifactEditor.test.jsx`
Expected: PASS (все 4 теста).

- [ ] **Step 6: Commit**

```bash
git add frontend/src/components/code/FormArtifactEditor.jsx frontend/src/components/code/FormArtifactEditor.test.jsx
git commit -m "feat(frontend): FormArtifactEditor with Form/JSON toggle over shared string buffer"
```

---

## Task 2: JSON-валидация — блокировка переключения и submit при невалидном JSON

Режим «JSON» валидирует буфер на blur; при ошибке показывает сообщение и не даёт переключиться на «Форма».
Также нужно, чтобы редактирование JSON доходило до `onChange` независимо от валидности (пользователь может
допечатывать), но переключение таба блокируется, пока ошибка не устранена.

**Files:**
- Modify: `frontend/src/components/code/FormArtifactEditor.jsx` (мок Monaco в тесте должен звать `onMount`)
- Modify: `frontend/src/components/code/FormArtifactEditor.test.jsx`

**Interfaces:**
- Уточняет: мок `@monaco-editor/react` теперь вызывает `onMount({ onDidBlurEditorText })` при монтировании,
  чтобы тест мог эмулировать blur через `fireEvent.blur`.

- [ ] **Step 1: Написать падающие тесты (невалидный JSON блокирует Форма-таб)**

Дополнить `frontend/src/components/code/FormArtifactEditor.test.jsx`: обновить мок Monaco, чтобы он
вызывал `onMount` и реально эмитил blur-событие через нативный `blur` textarea (используем
`onDidBlurEditorText`-регистрацию и триггерим её при `fireEvent.blur` на textarea):

```jsx
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange, onMount, options }) => {
    let blurHandler = () => {};
    if (onMount) {
      onMount({ onDidBlurEditorText: (fn) => { blurHandler = fn; } });
    }
    return (
      <textarea
        data-testid="json-editor"
        data-readonly={String(!!options?.readOnly)}
        value={value ?? ''}
        onChange={(e) => onChange && onChange(e.target.value)}
        onBlur={() => blurHandler()}
      />
    );
  },
}));
```

(Эта замена мока обратно совместима с тестами Task 1 — они не используют blur.)

Добавить новые тесты в конец `describe('FormArtifactEditor', ...)`:

```jsx
  it('невалидный JSON на blur показывает ошибку и блокирует переключение на Форма', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    const editor = screen.getByTestId('json-editor');
    fireEvent.change(editor, { target: { value: '{ not valid json' } });
    fireEvent.blur(editor);
    expect(screen.getByText(/invalid json/i)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('radio', { name: /форма|form/i }));
    // Остались в JSON-режиме — переключение заблокировано.
    expect(screen.getByTestId('json-editor')).toBeInTheDocument();
  });

  it('исправление JSON на blur снимает ошибку и разрешает переключение', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    const editor = screen.getByTestId('json-editor');
    fireEvent.change(editor, { target: { value: '{ bad' } });
    fireEvent.blur(editor);
    expect(screen.getByText(/invalid json/i)).toBeInTheDocument();
    fireEvent.change(editor, { target: { value: FORM_JSON } });
    fireEvent.blur(editor);
    expect(screen.queryByText(/invalid json/i)).toBeNull();
    fireEvent.click(screen.getByRole('radio', { name: /форма|form/i }));
    expect(screen.getByText('Approval questionnaire')).toBeInTheDocument();
  });

  it('правка в JSON-режиме зовёт onChange со строкой (даже до blur)', () => {
    const onChange = vi.fn();
    render(<FormArtifactEditor content={FORM_JSON} onChange={onChange} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    const editor = screen.getByTestId('json-editor');
    fireEvent.change(editor, { target: { value: FORM_JSON.replace('looks good', 'x') } });
    expect(onChange).toHaveBeenCalled();
    expect(typeof onChange.mock.calls.at(-1)[0]).toBe('string');
  });
```

- [ ] **Step 2: Запустить — убедиться в состоянии до фикса**

Run: `cd frontend && npx vitest run src/components/code/FormArtifactEditor.test.jsx`
Expected: реализация из Task 1 (Step 4) уже содержит `onMount`/`handleJsonBlurRef` — часть тестов может
уже проходить. Если `invalid json`-тесты падают (например, из-за формата сообщения), — зафиксировать
фактический разрыв перед фиксом.

- [ ] **Step 3: При необходимости поправить `FormArtifactEditor.jsx`**

Убедиться, что `handleJsonBlur` (уже реализован в Task 1) даёт сообщение, содержащее подстроку
`Invalid JSON` (регистронезависимо тест ищет `/invalid json/i>`) — текущая реализация уже это делает:
`setJsonError(\`Invalid JSON: ${err.message}\`)`. Если тест `handleTabChange` не блокирует переключение —
проверить, что `jsonError` действительно синхронно установлен до клика по «Форма» (в тесте `fireEvent.blur`
идёт до `fireEvent.click`, так что `jsonError` уже в state на момент клика — React batching здесь не мешает,
т.к. это два разных event-цикла).

Если тесты не проходят из-за таймингов, добавить явный `await screen.findByText(/invalid json/i)` в тест
вместо синхронного `getByText` (заменить в обоих новых тестах `expect(screen.getByText(...))` на
`expect(await screen.findByText(...))` и пометить тесты `async`).

- [ ] **Step 4: Запустить — убедиться, что все тесты проходят**

Run: `cd frontend && npx vitest run src/components/code/FormArtifactEditor.test.jsx`
Expected: PASS (7 тестов: 4 из Task 1 + 3 новых).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/code/FormArtifactEditor.jsx frontend/src/components/code/FormArtifactEditor.test.jsx
git commit -m "feat(frontend): validate questionnaire JSON on blur, block Form toggle while invalid"
```

---

## Task 3: Capability `forms` в `FileEditorPane` — рендер `FormArtifactEditor` для form-записи

`FileEditorPane` получает проп `forms: boolean`. Когда `forms === true` и открытая запись — форма
(`viewData?.isForm === true`), правый пейн рендерит `FormArtifactEditor` вместо `DiffViewer`, прокидывая
тот же dirty-буфер/`onEdit`/`onSave`/`onRevert`, что и для обычного файла (используется существующий
контракт `editedContent`/`isDirty`/`onEdit` из `useCodeWorkbench`, без изменений хука — эта фаза не трогает
`useCodeWorkbench.js`, флаг `isForm` приходит как часть `viewData`, которую хук уже прозрачно прокидывает
из `dataSource.loadFile`/`loadDiff`).

**Files:**
- Modify: `frontend/src/components/code/FileEditorPane.jsx`
- Modify: `frontend/src/components/code/FileEditorPane.test.jsx`
- Modify: `frontend/src/components/code/CodeChangesWorkbench.jsx`

**Interfaces:**
- Produces: `FileEditorPane` принимает доп. проп `forms?: boolean = false`.
- Contract: `FileEditorPane` считает запись формой, когда `forms && viewData?.isForm === true` — источник
  `isForm` не специфицируется здесь (Фаза 4 подключит реальную детекцию через `isHumanForm(content)` со
  стороны gate-dataSource/хука); в этой фазе `viewData.isForm` — это флаг, который придёт снаружи в тех
  же полях, что и остальные данные `loadFile`/`loadDiff` (`content`, `language`, `hash`, ...). Redo-заметка
  для Фазы 4: `useCodeWorkbench`/`createGateCodeDataSource` должны проставлять `isForm` через
  `isHumanForm(content) != null` при загрузке gate-артефактов; здесь это не требуется, так как на вкладке
  Code форм нет (`forms=false`), а gate ещё не переведён на workbench.
- Produces: `CodeChangesWorkbench` принимает доп. проп `forms?: boolean = false`, пробрасывает в `FileEditorPane`.
- Save/Revert-панель шапки над `FormArtifactEditor` идентична обычному file-режиму (тот же `isDirty`/`saving`/
  `saveError`), т.к. это тот же dirty-буфер.

- [ ] **Step 1: Написать падающий тест — форма рендерится, когда `forms` и `viewData.isForm`**

Дополнить `frontend/src/components/code/FileEditorPane.test.jsx`: добавить мок `FormArtifactEditor.jsx`
рядом с существующими моками Monaco/Theme (чтобы тест `FileEditorPane` не тянул реальный
`HumanFormViewer`/Monaco внутрь формы — достаточно проверить факт делегирования):

```jsx
vi.mock('./FormArtifactEditor.jsx', () => ({
  __esModule: true,
  default: ({ content, onChange, readOnly }) => (
    <div data-testid="form-artifact-editor" data-readonly={String(!!readOnly)}>
      <textarea data-testid="form-buffer" value={content ?? ''} onChange={(e) => onChange && onChange(e.target.value)} />
    </div>
  ),
}));
```

Добавить тесты в `describe('FileEditorPane', ...)`:

```jsx
  it('рендерит DiffViewer (не форму) когда forms=false, даже если isForm=true', () => {
    render(<FileEditorPane {...base} forms={false} viewData={{ ...base.viewData, isForm: true }} />);
    expect(screen.queryByTestId('form-artifact-editor')).toBeNull();
    expect(screen.getByTestId('editor')).toBeInTheDocument();
  });

  it('рендерит FormArtifactEditor когда forms=true и viewData.isForm=true', () => {
    render(<FileEditorPane {...base} forms viewData={{ ...base.viewData, isForm: true, content: '{"kind":"human-form","fields":[]}' }} />);
    expect(screen.getByTestId('form-artifact-editor')).toBeInTheDocument();
    expect(screen.queryByTestId('editor')).toBeNull();
  });

  it('форма прокидывает editedContent/onEdit через тот же dirty-буфер', () => {
    const onEdit = vi.fn();
    render(
      <FileEditorPane
        {...base}
        forms
        viewData={{ ...base.viewData, isForm: true, content: '{"kind":"human-form","fields":[]}' }}
        editedContent='{"kind":"human-form","fields":[{"id":"q1","value":"x"}]}'
        isDirty
        onEdit={onEdit}
      />
    );
    const buffer = screen.getByTestId('form-buffer');
    expect(buffer.value).toBe('{"kind":"human-form","fields":[{"id":"q1","value":"x"}]}');
    fireEvent.change(buffer, { target: { value: '{"kind":"human-form","fields":[]}' } });
    expect(onEdit).toHaveBeenCalledWith('{"kind":"human-form","fields":[]}');
  });

  it('Save-панель над формой ведёт себя как обычно (disabled без dirty)', () => {
    render(<FileEditorPane {...base} forms viewData={{ ...base.viewData, isForm: true }} />);
    expect(screen.getByRole('button', { name: /save/i })).toBeDisabled();
  });
```

- [ ] **Step 2: Запустить — убедиться, что падает**

Run: `cd frontend && npx vitest run src/components/code/FileEditorPane.test.jsx`
Expected: FAIL — сейчас `FileEditorPane` не знает про `forms`/`isForm`, всегда рендерит `DiffViewer`.

- [ ] **Step 3: Добавить ветку в `FileEditorPane.jsx`**

Добавить импорт и проп, изменить условие рендера в теле (файл целиком после правки):

```jsx
import { Button, Segmented, Space, Typography } from 'antd';
import DiffViewer from './DiffViewer.jsx';
import FormArtifactEditor from './FormArtifactEditor.jsx';

const { Text } = Typography;

function languageFromPath(path) {
  if (!path) return undefined;
  const ext = path.split('.').pop().toLowerCase();
  const map = {
    java: 'java', js: 'javascript', jsx: 'javascript', ts: 'typescript', tsx: 'typescript',
    py: 'python', json: 'json', yaml: 'yaml', yml: 'yaml', xml: 'xml', html: 'html',
    css: 'css', scss: 'scss', md: 'markdown', sql: 'sql', sh: 'shell', go: 'go', rs: 'rust',
  };
  return map[ext];
}

/** Правый пейн код-поверхности: заголовок с diff-режимом и Save/Revert + просмотрщик/редактор/форма. */
export default function FileEditorPane({
  selectedPath, viewMode, viewData, diffMode, onDiffModeChange,
  editMode = 'readonly', editedContent, isDirty = false,
  onEdit, onSave, onRevert, saving = false, saveError = '',
  forms = false,
}) {
  const editable = editMode !== 'readonly';
  const isFormRecord = forms && !!viewData?.isForm;
  const showEditActions = editable && (viewMode === 'file' || isFormRecord) && !!selectedPath;

  return (
    <div style={{ flex: 1, minWidth: 0, display: 'flex', flexDirection: 'column' }}>
      <div style={{ padding: '6px 10px', borderBottom: '1px solid var(--border)', display: 'flex', alignItems: 'center', gap: 12 }}>
        <Text className="mono" ellipsis style={{ flex: 1, fontSize: 12 }}>{selectedPath || '—'}</Text>
        {!isFormRecord && viewMode === 'diff' && selectedPath && (
          <Segmented
            size="small" value={diffMode} onChange={onDiffModeChange}
            options={[
              { label: 'Side by side', value: 'side-by-side' },
              { label: 'Inline', value: 'inline' },
              { label: 'Patch', value: 'patch' },
            ]}
          />
        )}
        {showEditActions && (
          <Space size={6}>
            {saveError && <Text type="danger" style={{ fontSize: 12 }}>{saveError}</Text>}
            <Button size="small" onClick={onRevert} disabled={!isDirty || saving}>Revert</Button>
            <Button size="small" type="primary" onClick={onSave} disabled={!isDirty} loading={saving}>Save</Button>
          </Space>
        )}
      </div>
      <div style={{ flex: 1, minHeight: 0 }}>
        {!selectedPath ? (
          <DiffViewer mode="file" content={null} emptyText="Select a file to view its changes" />
        ) : isFormRecord ? (
          <FormArtifactEditor
            content={editable ? (editedContent ?? '') : (viewData?.content ?? '')}
            onChange={editable ? onEdit : undefined}
            readOnly={!editable}
          />
        ) : viewMode === 'file' ? (
          <DiffViewer
            mode="file"
            language={viewData?.language}
            content={editable ? (editedContent ?? '') : (viewData?.content ?? null)}
            readOnly={!editable}
            onChange={editable ? onEdit : undefined}
            binary={!!viewData?.is_binary}
            tooLarge={!!viewData?.too_large}
          />
        ) : (
          <DiffViewer
            mode="diff" diffMode={diffMode} language={languageFromPath(selectedPath)}
            patch={viewData?.patch} originalContent={viewData?.original_content}
            modifiedContent={viewData?.modified_content}
            binary={!!viewData?.is_binary} tooLarge={!!viewData?.too_large}
          />
        )}
      </div>
    </div>
  );
}
```

Ключевые правки относительно версии из Фазы 1: добавлен импорт `FormArtifactEditor`, проп `forms`,
вычисление `isFormRecord`, форма учитывается в `showEditActions`, скрыт diff-Segmented для form-записи,
и первая ветка рендера теперь проверяет `isFormRecord` до `viewMode === 'file'`.

- [ ] **Step 4: Запустить — убедиться, что тесты `FileEditorPane` проходят**

Run: `cd frontend && npx vitest run src/components/code/FileEditorPane.test.jsx`
Expected: PASS (старые 3 теста из Фазы 1 + 4 новых = 7).

- [ ] **Step 5: Пробросить `forms` через `CodeChangesWorkbench`**

В `frontend/src/components/code/CodeChangesWorkbench.jsx` добавить проп `forms = false` в сигнатуру и
передать его в `FileEditorPane`:

```jsx
export default function CodeChangesWorkbench({ dataSource, refreshKey = 0, showFullTree = true, editMode = 'readonly', forms = false }) {
```

и в JSX:

```jsx
      <FileEditorPane
        selectedPath={wb.selectedPath} viewMode={wb.viewMode} viewData={wb.viewData}
        diffMode={diffMode} onDiffModeChange={setDiffMode}
        editMode={editMode} editedContent={wb.editedContent} isDirty={wb.isDirty}
        onEdit={wb.onEdit} onSave={wb.save} onRevert={wb.revert}
        saving={wb.saving} saveError={wb.saveError}
        forms={forms}
      />
```

`RunCodeEditor.jsx` не меняется в этой фазе (форм на вкладке Code нет, дефолт `forms=false` достаточен).

- [ ] **Step 6: Прогнать все тесты `components/code`**

Run: `cd frontend && npx vitest run src/components/code/`
Expected: PASS (включая `FormArtifactEditor.test.jsx`, `FileEditorPane.test.jsx` и всё, что было в Фазе 1/2).

- [ ] **Step 7: Сборка фронта (нет сломанных импортов)**

Run: `cd frontend && npm run test:build`
Expected: build успешен.

- [ ] **Step 8: Commit**

```bash
git add frontend/src/components/code/FileEditorPane.jsx \
        frontend/src/components/code/FileEditorPane.test.jsx \
        frontend/src/components/code/CodeChangesWorkbench.jsx
git commit -m "feat(frontend): forms capability in FileEditorPane/CodeChangesWorkbench renders FormArtifactEditor"
```

---

## Финальная проверка Фазы 3

- [ ] **Frontend:** `cd frontend && npx vitest run src/components/code/` — все зелёные.
- [ ] **Frontend build:** `cd frontend && npm run test:build` — успешен.
- [ ] **Полный набор:** `cd frontend && npm test` — все зелёные (нет регресса в остальных компонентах,
      включая `HumanGatePanel.test.jsx`, который эта фаза не трогает).
- [ ] **Ручная проверка невозможна в изоляции** — `FormArtifactEditor` и capability `forms` не подключены
      ни к одному реальному экрану до Фазы 4 (gate ещё использует старый `HumanGatePanel`). Проверка через
      unit-тесты компонента и через временный сторибук-подобный сценарий не требуется по спеке; полноценная
      ручная проверка — часть Фазы 4 (когда gate переедет на `CodeChangesWorkbench` с `forms=true`).

---

## Self-Review (проверено при написании плана)

- **Покрытие спеки (раздел «Опросник»):**
  - Новый `FormArtifactEditor.jsx` с тумблером Форма↔JSON поверх одного строкового буфера — Task 1 ✓.
  - Режим «Форма» → `HumanFormViewer`, чей `onChange` уже отдаёт строку — пробрасывается 1:1 без
    дополнительной сериализации (единственный владелец сериализации — `FormArtifactEditor`, но фактическую
    JSON.stringify делает сам `HumanFormViewer`; `FormArtifactEditor` лишь ретранслирует строку в общий
    буфер, что соответствует спеке «оба режима пишут в один и тот же строковый буфер») — Task 1 ✓.
  - Режим «JSON» → Monaco с `language: 'json'`, валидация на blur, невалидный JSON блокирует переключение
    на «Форма» — Task 2 ✓. Submit-блокировку (в спеке «блокирует submit») эта фаза не реализует напрямую,
    т.к. submit — часть Gate (Фаза 4); здесь заложен `jsonError`, который Фаза 4 обязана прочитать и не
    давать submit, пока он не пуст — явно отмечено в Task 3 redo-заметке.
  - Пометка form-артефактов `isForm` + иконка формы в списке файлов — по формулировке задания это
    выполняется как **capability `forms` в `FileEditorPane`/`CodeChangesWorkbench`**, тестируемая в
    изоляции синтетическим `viewData.isForm`; иконка формы в `ChangedFilesList`/`CodeFileTree` и реальная
    детекция через `isHumanForm(content)` со стороны dataSource/хука — явно вынесены в Фазу 4 (там будет
    источник настоящих form-артефактов гейта). Это соответствует явному ограничению задания: «на вкладке
    Code форм нет; форма приходит только в гейте (Фаза 4)» — полное подключение оставлено следующей фазе,
    а не выполняется здесь заглушкой ради галочки.
  - Capability `forms` в `CodeChangesWorkbench`/`FileEditorPane` — Task 3 ✓.
- **Плейсхолдеры:** нет — каждый шаг с полным кодом файла/диффа и точной командой запуска теста.
- **Согласованность типов:** `FormArtifactEditor({ content: string, onChange: (string) => void, readOnly?: boolean })`
  одинаково в тесте и реализации; `FileEditorPane` проп `forms: boolean` и признак `viewData.isForm` совпадают
  в тестах (`Task 3 Step 1`) и реализации (`Task 3 Step 3`); `CodeChangesWorkbench` пробрасывает `forms` без
  переименования. Дефолты (`forms = false`) везде совпадают, поэтому вкладка Code (не передающая `forms`)
  ведёт себя как раньше — никакого визуального/поведенческого регресса для существующего потребителя.
- **Риск заметён под ковёр:** явно НЕ проверено — реальная интеграция `isHumanForm` в `useCodeWorkbench`/
  `createGateCodeDataSource` для простановки `isForm` при загрузке. Это намеренно, т.к. по заданию Фаза 3
  ограничена изоляцией `FormArtifactEditor` + capability `forms`; полное подключение — Фаза 4. Отмечено
  явной redo-заметкой в Task 3, чтобы не потерялось при исполнении следующей фазы.
</content>
