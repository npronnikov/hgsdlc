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

### Маппинг статуса рана → доступность правок (вкладка Code)

`RunStatus`: `CREATED, RUNNING, WAITING_GATE, HUMAN_TAKEOVER, WAITING_PUBLISH, PUBLISH_FAILED,
CRASHED, COMPLETED, FAILED, CANCELLED`.

| Статус рана | Фронт `editMode` | Backend на `PUT /file` |
|---|---|---|
| `COMPLETED`, `FAILED`, `CANCELLED`, `CRASHED` (терминальные) | `readonly` | `403` |
| `RUNNING` (активный AI, workspace занят) | `direct-save`, но Save вернёт 409 | `409` (workspace занят) |
| `WAITING_GATE`, `HUMAN_TAKEOVER`, `WAITING_PUBLISH`, `PUBLISH_FAILED`, `CREATED` | `direct-save` | `200`/`409`(hash)/`404` |

Источник истины — backend (фронт-маппинг лишь UX-подсказка). Единая функция `isTerminal(status)`
переиспользует текущий список `TERMINAL_STATUSES` из `RunCodeEditor`.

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
в `CodeChangesWorkbench` как **опциональные расширения** через пропы, а не зашиты внутрь.

### Контракты интерфейсов

**`dataSource`** — адаптер источника данных (существующий, расширяем `saveFile`/`loadRaw`):

```
dataSource = {
  fullTree: boolean,
  loadChanges(): Promise<{ changes, diff_base, files_changed, added, removed, truncated }>,
  loadTree(path?): Promise<{ nodes, workspace_ready, path }>,
  loadDiff(path): Promise<{ patch, original_content, modified_content, is_binary, too_large, language }>,
  loadFile(path): Promise<{ content, language, is_binary, too_large, hash }>,   // + hash (новое)
  loadRaw(path): Promise<Blob>,                          // новое: бинарные байты для preview
  saveFile?(path, { content, baseHash }): Promise<{ hash, change }>,  // новое; отсутствует в readonly
  submitBuffer?(edits): Promise<void>,                   // новое; только gate (buffered) → submit-input
}
```

Два адаптера: `createRunCodeDataSource(runId)` (вкладка Code, есть `saveFile`/`loadRaw`) и
`createGateCodeDataSource(gateId)` (гейт, есть `submitBuffer`, нет `saveFile`).

**`capabilities`** — конфигурация поведения `CodeChangesWorkbench`:

```
capabilities = {
  editMode: 'readonly' | 'direct-save' | 'buffered',
  showFullTree: boolean,          // вкладка Code — true; гейт — false (только изменённые)
  forms: boolean,                 // рендерить human-form как FormArtifactEditor
  preview: boolean,               // включить тумблер Preview
  viewedTracking: boolean,        // гейтовый чек-лист «просмотрено»
  decorations?: Decoration[],     // гейтовые rework-декорации в Monaco
  contextMenu?: (ctx) => Item[],  // гейтовое контекстное меню «add rework request»
  filterPaths?: string[],         // гейт: ограничение до editable human_input_artifacts
}
```

Компонент не знает о гейте: все гейт-специфичные вещи приходят пропами и по умолчанию выключены.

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
- В гейте изменённая форма уходит через `submit-input` как обычный артефакт
  `{ artifact_key, path, scope, content_base64 }`, где `content_base64` — base64 сериализованного
  JSON формы (структура `{ kind: 'human-form', fields: [...] }`). На вкладке Code форм нет.
- `FormArtifactEditor` — единственный владелец сериализации формы: и «Форма», и «JSON» пишут в один
  и тот же строковый буфер артефакта (JSON-текст), чтобы submit не зависел от активного таба.

### Preview / диаграммы (`FilePreview`)

Переиспользуем существующий `MarkdownPreview.jsx` (уже есть `react-markdown` + `remark-gfm` + `mermaid`).

| Формат | Подход | Зависимость | Backend |
|---|---|---|---|
| `.md` / `.markdown` (+ mermaid-фенсы) | существующий `MarkdownPreview` | — | — |
| `.mmd` / `.mermaid` (standalone) | обёртка над текущим `MermaidBlock` | — | — |
| PNG / JPEG | `<img>` + blob-URL | — | raw-bytes эндпоинт |
| SVG | `<img>` + blob-URL (скрипты в `<img>` не исполняются) | — | raw-bytes эндпоинт |
| DBML | `@dbml/core` парсит DBML → генерим mermaid `erDiagram` → рендерим существующим mermaid | **`@dbml/core`** | — |

**Выбор рендера по расширению** (`FilePreview` — единая точка диспетчеризации):

| Расширения | Рендер | Источник данных |
|---|---|---|
| `.md`, `.markdown` | `MarkdownPreview` (markdown+GFM+mermaid-фенсы) | текст (`loadFile`) |
| `.mmd`, `.mermaid` | `MermaidBlock` (вынести из `MarkdownPreview` в общий модуль) | текст |
| `.dbml` | `@dbml/core` парсит → генерим mermaid `erDiagram` → `MermaidBlock` | текст |
| `.png`, `.jpg`, `.jpeg`, `.gif`, `.webp` | `<img src=blobURL>` | байты (`loadRaw`) |
| `.svg` | `<img src=blobURL>` (скрипты в `<img>` не исполняются) | байты (`loadRaw`) |

Тумблер **Preview** показывается только для файлов из таблицы. Для остальных — `Diff`/`Source`.
`MermaidBlock` выносится из `MarkdownPreview.jsx` в переиспользуемый модуль (напр.
`components/code/MermaidBlock.jsx`), чтобы standalone-диаграммы и DBML не тянули весь markdown-рендер.

**DBML→mermaid:** маппим таблицы/поля/refs в `erDiagram`. Неподдержанные конструкции DBML
(enum-блоки, сложные indexes) игнорируются с предупреждением, а не роняют preview.

Гейтовый `markdownViewTab` (source/diff/preview) складывается в единый механизм `FileEditorPane`,
устраняя ещё один кусок дублирования.

## Backend

### 1. Сохранение текстового файла (вкладка Code)

Новый эндпоинт в `RuntimeController` + метод в `RunCodeViewService` (или новый `RunCodeEditService`),
использует существующий `WorkspacePort.writeString` и `gitReviewCore.sanitizePath`,
`RunWorkspacePaths.resolveProjectRoot`.

```
PUT /api/runs/{runId}/file?path=<rel/path>
Request:  { "content": "<полный новый текст файла>", "base_hash": "<hash читанного содержимого>" }
Response 200: { "hash": "<новый hash>", "change": { "path", "status", "added", "removed", "binary" } }
```

**Схема хеша (оптимистичная блокировка):** `base_hash` = SHA-256 hex от UTF-8 байтов содержимого,
которое клиент читал через `loadFile` (`hash` возвращается там же). Перед записью backend считает
хеш текущего файла на диске; несовпадение → `409`. Дёшево и детерминированно, без git-SHA.

Ответы:
- `200` — записал (`workspacePort.writeString`); возвращает новый `hash` и свежий diff-статус файла
  (чтобы фронт обновил список изменений без полного рефетча);
- `409 code=stale` — `base_hash` не совпал с текущим на диске (файл изменился под нами);
- `409 code=workspace_busy` — ран в `RUNNING` (активный AI-нод, workspace занят);
- `403 code=run_terminal` — ран терминальный (workspace недоступен для правок);
- `404` — workspace/файл отсутствует.

Тело ошибки использует существующий формат `ru.hgd.sdlc.common.*` исключений
(`ConflictException`, `ForbiddenException`, `NotFoundException`) с локальным `@ExceptionHandler`.
Путь санитайзится существующим `gitReviewCore.sanitizePath` (защита от path traversal); запись
запрещена вне `resolveProjectRoot` и для managed-paths (runtime-rules и пр.). Диф-база переиспользуется.

**Слои (гексагональная архитектура):** новый метод в use-case порту `ExecutionInputUseCase`
(или отдельный `RunCodeEditUseCase`), реализация в `RunCodeViewService`/`RunCodeEditService`
(`application/execution/service/`), контроллерный `record` — внутри `RuntimeController`.

### 2. Отдача сырых байтов (бинарные preview: PNG/JPEG/SVG)

```
GET /api/runs/{runId}/file/raw?path=<rel/path>
→ 200 application/octet-stream (или угаданный Content-Type по расширению: image/png, image/svg+xml, ...),
  тело — сырые байты файла; та же санитизация пути (sanitizePath) и guard workspace.
→ 404 если файл/workspace отсутствует.
```

`GET /file` (текст + `hash`) остаётся для Source/Diff; `raw` — только для бинарного preview
(PNG/JPEG/GIF/WEBP/SVG). Для SVG отдаём `image/svg+xml`, но фронт рендерит его через `<img>` (blob),
что нейтрализует встроенные скрипты без доп. санитайзера. Лимит размера — как у текущего `too_large`.

## Потоки данных

- **Вкладка Code / просмотр:** `useCodeWorkbench` грузит changes/tree → выбор файла → diff/file/raw.
- **Вкладка Code / правка:** Monaco `onChange` → dirty-буфер → **Save** → `PUT /file` →
  при 200 обновляем hash и diff-статус; при 409/403/404 → тост + перезагрузка файла.
- **Gate / правка:** правки в `editedByPath` → `submit-input` собирает изменённые артефакты
  (включая форму) → отправка (как сейчас).

**Взаимодействие polling ↔ dirty-буфер (важно):** `RunCodeEditor` поллит `refreshKey` каждые 4с
для живого обновления. При редактировании это НЕ должно затирать несохранённые правки:
- список изменений/дерево обновляются свободно;
- содержимое **открытого файла с pending-изменениями** на рефреше НЕ перезагружается (буфер приоритетнее);
- для чистых (не dirty) файлов авто-рефреш содержимого сохраняется, как сейчас;
- при активном редактировании (`RUNNING` невозможен для правок → 409) UI показывает, что файл под правкой.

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
- **Anti-regression гейта:** зафиксировать текущее поведение тестами ДО пересборки; держать зелёными
  после каждого шага. Чек-лист сценариев, которые нельзя сломать:
  - `human_approval`: approve с комментарием; request-rework (keep vs discard); блокировка discard при
    наличии rework-запросов; чек-лист «просмотрено» и его влияние на кнопки.
  - `human_input`: фильтрация до `human_input_artifacts`; редактирование файла-артефакта; опросник
    (Форма и JSON); submit-input с корректным base64.
  - Takeover: start (awaiting_decision + waiting_gate), continue/pull diff, конфликт «no new commits»,
    empty-diff состояние.
  - Rework: контекстное меню «add rework request» (scope file/selection), декорации диапазонов,
    ручная инструкция vs список запросов, `reworkSessionPolicy` (isolated vs shared session mode).
  - Chat/ask: история и отправка.
  - Markdown: source/diff/preview таб, fullscreen-preview.

## Фазы (каждая мёржится самостоятельно в `experimental`)

1. **Editable workbench + backend save + вкладка Code.** Три режима, `PUT /file` + `hash` в `loadFile`,
   оптимистичная блокировка, гварды статусов рана, корректное взаимодействие polling↔dirty-буфер.
2. **Preview/диаграммы в workbench.** Вынести `MermaidBlock` в общий модуль; `FilePreview`: md+mermaid,
   `.mmd`, PNG/JPEG/SVG (raw-bytes эндпоинт), DBML (`@dbml/core`→mermaid). Тумблер `Diff | Source | Preview`.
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
