# Дизайн: унификация работы с кодом и Gate + редактирование и preview

**Дата:** 2026-07-03
**Ветка:** ответвляемся и мёржимся от `experimental` (рабочая ветка `feature/code-workbench-gate-unification`)
**Статус:** утверждён к планированию

## Проблема

В приложении сейчас два параллельных, дублирующих друг друга контура работы с кодом:

1. **Вкладка Code** — `RunCodeEditor` → `CodeChangesWorkbench` (`frontend/src/components/code/`),
   ходит в `/api/runs/{runId}/changes|tree|diff|file`. Компонент аккуратно параметризован через
   `dataSource`-адаптер и в комментариях помечен как «reusable by gate review», но **строго read-only**
   (Monaco `readOnly: true` в `DiffViewer`).
2. **Gate-панель** — `HumanGatePanel.jsx` (~72KB монолит) с собственным инлайновым Monaco-диффом,
   собственным деревом файлов, собственной загрузкой из `/api/gates/{gateId}/changes|diff`, и вдобавок
   уже умеющая: редактировать файлы (`human_input_artifacts`, буфер `editedByPath`), показывать
   опросник (`kind: 'human-form'` через `HumanFormViewer`), markdown-preview с mermaid
   (`markdownViewTab`), approve / rework / takeover / chat.

Дублируются: Monaco-дифф, дерево файлов, тумблер diff-режима, markdown-preview, логика выбора файла.
`CodeChangesWorkbench` изначально задумывался общим, но gate его не принял.

## Цели

1. **Редактирование кода** доступно и в гейте, и на отдельной вкладке Code.
2. **Единые компоненты** для обоих контуров (устранить дублирование Monaco/дерева/preview).
3. **Опросник** (human-form) встроен в единую код-поверхность как элемент списка с переключением
   Форма ↔ JSON.
4. **Preview/диаграммы** в редакторе: Markdown (+mermaid), `.mmd`/`.mermaid`, PNG, JPEG, SVG, DBML.

## Не-цели (отложено)

- **PlantUML** — требует внешний Java-сервер (self-hosted + proxy). Отложено отдельной фазой.
- **PDF preview** — отложено (позже: `iframe/blob` или `pdfjs-dist`).
- Никакого нового git-workflow вне гейта: правки вкладки Code пишутся в рабочую копию (workspace),
  а не коммитятся в ветку рана.

## Ключевые решения (из брейншторма)

| Вопрос | Решение |
|---|---|
| Куда сохраняются правки | Вкладка Code → прямо в workspace рана новым backend-эндпоинтом (Save). Gate → через `submit-input` (буфер, как сейчас). |
| Опросник | Элемент списка файлов с иконкой формы; правый пейн — `FormArtifactEditor` с тумблером **Форма ↔ JSON** (сырой JSON редактируется в Monaco). Оба режима пишут в общий dirty-буфер. |
| Глубина рефакторинга гейта | **Полная пересборка** `HumanGatePanel` на мелкие компоненты + общий workbench. |
| Когда доступно редактирование на вкладке Code | Всегда, кроме терминального рана; backend валидирует (409 — workspace занят/hash-конфликт, 404 — нет workspace/файла, 403 — терминальный ран). Терминальный ран во фронте → `readonly`. |
| Preview-форматы | Markdown+mermaid, `.mmd`/`.mermaid`, PNG, JPEG, SVG (через `<img>`+blob), DBML (через `@dbml/core` → mermaid `erDiagram`). |
| Новые зависимости | npm: **`@dbml/core`** (единственная сейчас). |

## Архитектура

### Единая код-поверхность с capabilities

`CodeChangesWorkbench` становится единственной код-поверхностью и настраивается набором
**capabilities** вместо двух копий. Её потребляют оба контура через `dataSource`-адаптер + флаги:

| Потребитель | dataSource | editMode | forms | preview | gate-расширения |
|---|---|---|---|---|---|
| Вкладка Code (`RunCodeEditor`) | run-эндпоинты | `direct-save` (или `readonly` для терминального рана) | нет | да | нет |
| Gate (пересобранный) | gate-эндпоинты | `buffered` (правки → `submit-input`) | да | да | viewedTracking, rework-декорации, контекстное меню |

### Три режима редактирования (`editMode`)

- `readonly` — просмотр (терминальный ран, дифф).
- `direct-save` — правка пишется на диск workspace явной кнопкой **Save** (вкладка Code),
  с оптимистичной блокировкой по хешу.
- `buffered` — правки копятся в буфере `editedByPath` и уходят пачкой через gate `submit-input`
  (текущее поведение гейта).

### Frontend — структура после декомпозиции

```
components/code/
  CodeChangesWorkbench.jsx      // оркестратор: дерево+дифф+редактор+форма+preview; принимает capabilities
  ChangedFilesList.jsx          // + иконка/бейдж для form-артефактов и dirty-маркер
  CodeFileTree.jsx              // + узлы-формы
  DiffViewer.jsx                // readOnly управляется пропом (editable в direct-save/buffered)
  FileEditorPane.jsx    (новый) // правый пейн: тумблер Diff | Source | Preview + Save/Revert
  FormArtifactEditor.jsx (новый)// HumanFormViewer + переключение на сырой JSON в Monaco
  FilePreview.jsx       (новый) // рендер preview по типу: md/mermaid/dbml/image(svg,png,jpeg)
  useCodeWorkbench.js   (новый) // state-логика: загрузка, выбор, dirty-буфер, save, режимы

components/run/gate/            // ПОЛНАЯ пересборка HumanGatePanel
  GatePanel.jsx                 // тонкий оркестратор: workbench + action-rail
  GateActionRail.jsx            // approve / request-rework
  GateReworkPanel.jsx           // rework-запросы, декорации в редакторе, контекстное меню
  GateTakeoverPanel.jsx         // start/continue takeover
  GateChat.jsx                  // чат ask
  useGate.js                    // state гейта
```

Гейтовые фичи (rework-декорации, «просмотрено», контекстное меню «add rework request») подаются
в `CodeChangesWorkbench` как **опциональные расширения** через пропы
(`capabilities = { editMode, showFullTree, forms, preview, viewedTracking, decorations, contextMenu }`),
а не зашиты внутрь.

### Правый пейн (`FileEditorPane`) — режимы просмотра

Тумблер зависит от типа файла и наличия изменений:

- `Diff` — только для изменённых файлов (side-by-side / inline / patch, как сейчас).
- `Source` — Monaco; редактируемый при `editMode !== 'readonly'`.
- `Preview` — только для preview-форматов (см. ниже); read-only рендер.

### Опросник (human-form)

- Form-артефакт помечается `isForm` и появляется в списке/дереве с иконкой формы.
- Правый пейн для него → `FormArtifactEditor` c тумблером **Форма ↔ JSON**:
  - «Форма» — существующий `HumanFormViewer` (структурный ввод);
  - «JSON» — Monaco с сырым содержимым артефакта, JSON-валидация на blur.
  - Оба режима пишут в тот же dirty-буфер; расхождение (невалидный JSON) блокирует submit.
- В гейте изменённая форма уходит через `submit-input` (как сейчас). На вкладке Code форм нет.

### Preview / диаграммы (`FilePreview`)

Переиспользуем существующий `MarkdownPreview.jsx` (уже есть `react-markdown` + `remark-gfm` + `mermaid`).

| Формат | Подход | Зависимость | Backend |
|---|---|---|---|
| `.md` / `.markdown` (+ mermaid-фенсы) | существующий `MarkdownPreview` | — | — |
| `.mmd` / `.mermaid` (standalone) | обёртка над текущим `MermaidBlock` | — | — |
| PNG / JPEG | `<img>` + blob-URL | — | raw-bytes эндпоинт |
| SVG | `<img>` + blob-URL (скрипты в `<img>` не исполняются) | — | raw-bytes эндпоинт |
| DBML | `@dbml/core` парсит DBML → генерим mermaid `erDiagram` → рендерим существующим mermaid | **`@dbml/core`** | — |

Гейтовый `markdownViewTab` (source/diff/preview) складывается в единый механизм `FileEditorPane`,
устраняя ещё один кусок дублирования.

## Backend

### 1. Сохранение текстового файла (вкладка Code)

Новый эндпоинт в `RuntimeController` + метод в `RunCodeViewService` (или новый `RunCodeEditService`),
использует существующий `WorkspacePort.writeString` и `gitReviewCore.sanitizePath`,
`RunWorkspacePaths.resolveProjectRoot`.

```
PUT /api/runs/{runId}/file?path=...
body: { content: string, baseHash: string }   // baseHash — хеш содержимого, которое редактировали
```

Ответы:
- `200` — записал; возвращает новый `hash` + свежий diff-статус файла;
- `409` — `baseHash` не совпал с текущим на диске (файл изменился под нами) — оптимистичная блокировка;
- `409` — ран в активном AI-состоянии (workspace занят);
- `403` — ран терминальный (workspace недоступен для правок);
- `404` — workspace/файл отсутствует.

Путь санитайзится существующим `gitReviewCore.sanitizePath` (защита от path traversal).
Диф-база и managed-paths переиспользуются.

### 2. Отдача сырых байтов (бинарные preview: PNG/JPEG/SVG)

```
GET /api/runs/{runId}/file/raw?path=...      // + аналог для gate при необходимости
→ бинарный поток с корректным Content-Type; та же санитизация пути и guard workspace.
```

`GET /file` (текст) остаётся для Source/Diff; `raw` — только для бинарного preview.

## Потоки данных

- **Вкладка Code / просмотр:** `useCodeWorkbench` грузит changes/tree → выбор файла → diff/file/raw.
- **Вкладка Code / правка:** Monaco `onChange` → dirty-буфер → **Save** → `PUT /file` →
  при 200 обновляем hash и diff-статус; при 409/403/404 → тост + перезагрузка файла.
- **Gate / правка:** правки в `editedByPath` → `submit-input` собирает изменённые артефакты
  (включая форму) → отправка (как сейчас).

## Обработка ошибок

- Оптимистичная блокировка: несовпадение `baseHash` → 409, фронт показывает «файл изменился»,
  перезагружает содержимое, сохраняет незакоммиченный буфер для ручного мёржа глазами.
- Терминальный ран: фронт заранее ставит `editMode='readonly'`; backend дополнительно возвращает 403.
- Невалидный JSON опросника в режиме «JSON» блокирует save/submit с понятным сообщением.
- Preview-ошибки (битый mermaid/dbml/картинка) локальны, не рушат панель (как текущий `MermaidBlock`).

## Тестирование

Полная пересборка гейта — высокий риск регресса, поэтому:

- **Backend:** тесты write-эндпоинта (успех, 409 hash-конфликт, 409 workspace занят, 403 терминальный,
  404, path traversal) через существующий `@SpringBootTest` + MockMvc + H2.
- **Frontend:** unit на `useCodeWorkbench` (dirty-буфер, save, три режима), на `FormArtifactEditor`
  (Форма↔JSON, невалидный JSON), на `FilePreview` (выбор рендера по расширению, dbml→mermaid),
  поведенческие/снапшот-тесты пересобранных гейт-компонентов.
- **Anti-regression гейта:** зафиксировать текущее поведение approve/rework/takeover/chat тестами
  ДО пересборки; держать зелёными после каждого шага.

## Фазы (каждая мёржится самостоятельно в `experimental`)

1. **Editable workbench + backend save + вкладка Code.** Три режима, `PUT /file`, оптимистичная
   блокировка, гварды терминального рана.
2. **Preview/диаграммы в workbench.** `FilePreview`: md+mermaid, `.mmd`, PNG/JPEG/SVG (raw-bytes
   эндпоинт), DBML (`@dbml/core`→mermaid). Тумблер `Diff | Source | Preview`.
3. **Опросник Форма↔JSON** в workbench (`FormArtifactEditor`).
4. **Перевод гейта на общий workbench** (behavior-preserving): гейт выбрасывает свой Monaco/дерево/
   markdownViewTab и использует `CodeChangesWorkbench` с `editMode='buffered'` + gate-расширениями.
5. **Декомпозиция гейт-обвязки** на `GateActionRail` / `GateReworkPanel` / `GateTakeoverPanel` /
   `GateChat` + тонкий `GatePanel`.

## Риски

- **Пересборка гейта** — большой объём и много edge-cases (rework-декорации, takeover-состояния,
  контекстное меню). Митигируется anti-regression тестами и behavior-preserving порядком (фаза 4 до 5).
- **Оптимистичная блокировка** при активном AI-ноде — гонки записи в workspace; backend guard по
  состоянию рана обязателен.
- **DBML→mermaid** — не все конструкции DBML имеют эквивалент в mermaid `erDiagram`; для неподдержанного
  показываем понятную ошибку, а не падаем.
