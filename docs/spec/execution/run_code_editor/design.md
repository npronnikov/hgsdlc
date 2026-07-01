---
version: "0.2"
status: implemented
last_updated: 2026-07-01
---

# Дизайн: Редактор кода прогона (Run Code Editor)

> **Статус реализации (MVP read-only):** бэкенд (`RunGitReviewCore`, `RunCodeViewService`, 4 эндпоинта,
> захват `base_head_sha`) и фронтенд-редактор (таб «Code», общие компоненты `components/code/*`) реализованы
> и покрыты тестами. **Адаптация `HumanGatePanel` на общий `CodeChangesWorkbench` отложена** — см. примечание
> в разделе «Связь с Human Gate».

## Обзор

Редактор переиспользует существующую git-машинерию ревью (`GitReviewService`,
`RunGitCommandRunner`, `RunWorkspacePaths`, `ProcessExecutionPort`) и Monaco на фронтенде
(`@monaco-editor/react`, `DiffEditor`, `utils/monacoTheme.js`), но переносит её с уровня
**гейта** на уровень **прогона**:

- diff считается относительно **Run base SHA** (состояние ветки на старте прогона), а не `HEAD`;
- доступ не привязан к открытому гейту и проверяется правом видеть прогон;
- добавляется ленивый обход дерева рабочего пространства;
- всё — read-only.

На фронтенде это новый таб **«Code»** в `RunDetailView`, по UX-эталону **Bitbucket online editor**.

---

## Backend

### Новые/затронутые классы

| Класс | Тип | Ответственность |
|-------|-----|----------------|
| `RunCodeViewService` | новый `@Service`, `application/execution/service/` | Дерево, изменения, diff, содержимое файла — на уровне прогона; резолюция Diff base |
| `RunGitReviewCore` | новый (рефакторинг) | Выделенные из `GitReviewService` чистые git-операции: `listChanges(run, base)`, `buildDiff(run, base, path)`, `readRevisionContent`, парсеры numstat/name-status |
| `GitReviewService` | существующий | Делегирует общие git-операции в `RunGitReviewCore`; сохраняет gate-специфику (роли, focus, takeover) |
| `RunWorkspaceTreeService` | новый | Ленивый листинг одного каталога project-root с фильтрацией служебных путей |
| `RunWorkspaceBootstrap` | существующий | Дополняется: после подготовки рабочей ветки фиксирует `runs.base_head_sha = git rev-parse HEAD` |
| `RuntimeController` | существующий | 4 новых GET-эндпоинта (ниже) |
| `RuntimeRestMapper` | существующий | Мапперы новых result → response record'ов |
| `ExecutionQueryUseCase` (port/in) | существующий | Новые методы запроса дерева/изменений/diff/содержимого |

Чистые git-операции уже реализованы в `GitReviewService.listGitChanges`, `listGitRangeChanges`,
`buildGateDiff`, `readRevisionFileContent`, `readCurrentFileContent`, парсерах numstat/name-status —
рефакторинг выносит их в `RunGitReviewCore` без изменения поведения, чтобы оба потребителя
(гейт и редактор) использовали один код.

### Run base SHA — захват и хранение

**Схема БД — `runs` (миграция `065-run-base-head-sha.sql`, следующий свободный номер):**

```sql
--liquibase formatted sql
--changeset hgd:065-run-base-head-sha
ALTER TABLE runs ADD COLUMN base_head_sha VARCHAR(64);
```

Регистрируется в `db/changelog/db.changelog-master.yaml` (текущий максимум — `064`).

Поле `RunEntity.baseHeadSha` (nullable). Заполняется в `RunWorkspaceBootstrap` сразу после
`WorkBranchService.prepareWorkBranch(...)` (рабочая ветка создана, ноды ещё не выполнялись):

```
baseHeadSha = git rev-parse HEAD   // в project-root прогона
runStateTxService.recordBaseHeadSha(runId, baseHeadSha)
```

### Резолюция Diff base (REQ-009)

```
resolveDiffBase(run):
  if run.baseHeadSha != null:
      return DiffBase(mode=RUN_BASE, ref=run.baseHeadSha)
  else:
      return DiffBase(mode=HEAD, ref="HEAD")    // fallback для legacy/in-flight прогонов
```

- `RUN_BASE` → diff как range `base_head_sha..` рабочего дерева. Используется тот же приём,
  что и в `listGitRangeChanges` / takeover-diff: `git diff <range>` для отслеживаемых +
  `git ls-files --others` для untracked поверх базы.
- `HEAD` → существующий путь `git diff HEAD` (как `listGitChanges` / `buildGateDiff`).

> ⚠️ В range-режиме (`base..worktree`) untracked-файлы не попадают в `git diff <range>` — их,
> как и в HEAD-режиме, добавляем отдельно через `git ls-files --others --exclude-standard`
> и `git diff --no-index /dev/null <path>` для статистики.

### Ленивый листинг дерева (REQ-001)

`RunWorkspaceTreeService.listDirectory(run, relativeDir)`:

```
1. base = RunWorkspacePaths.resolveProjectRoot(run)
2. target = sanitize(base, relativeDir)            // та же логика, что sanitizeGitPath
3. если !exists(base): return EMPTY (workspace not ready)
4. entries = WorkspacePort.list(target)            // один уровень
5. исключить: ".git", ".hgsdlc", ".<codingAgent>/" (resolveExcludedAgentPrefix)
6. для каждого entry:
     dir  -> FileNode(kind=DIR, expandable=true)
     file -> FileNode(kind=FILE, size_bytes, binary, change_status?)
7. change_status проставляется из карты изменений (см. ниже), кэш на запрос
```

Изменённость файлов берётся из `RunGitReviewCore.listChanges(run, base)` один раз и кладётся
в `Map<path, status>`; узлы дерева аннотируются без отдельного git-вызова на файл.

### Новые эндпоинты (RuntimeController)

| Метод | Путь | Назначение |
|-------|------|-----------|
| `GET` | `/runs/{runId}/tree?path=<dir>` | Ленивый листинг одного каталога |
| `GET` | `/runs/{runId}/changes` | Список изменённых файлов относительно Diff base + сводка |
| `GET` | `/runs/{runId}/diff?path=<file>` | Unified patch + original/modified content относительно Diff base |
| `GET` | `/runs/{runId}/file?path=<file>` | Текущее содержимое файла (read-only) + метаданные |

Авторизация (REQ-007): каждый из 4 эндпоинтов принимает `@AuthenticationPrincipal User` и
делегирует в `RuntimeQueryService`, где `enforceRunCodeViewAccess(user)` требует
аутентифицированного пользователя с операционной ролью, дающей право видеть прогон
(`ADMIN | FLOW_CONFIGURATOR | PRODUCT_OWNER | TECH_APPROVER`); иначе — `ForbiddenException` → **403**.
Модель доступа ролевая (проектного членства в системе нет), поэтому «право видеть прогон»
трактуется как наличие любой из этих ролей. Это **не** `enforceGateRole` (роли конкретного гейта) —
редактор не привязан к открытому гейту.

### Response record'ы (внутри RuntimeController, по соглашению проекта)

```java
record RunTreeResponse(boolean workspaceReady, String path, List<RunTreeNodeResponse> nodes) {}
record RunTreeNodeResponse(String name, String path, String kind,      // "dir" | "file"
        boolean expandable, Long sizeBytes, Boolean binary, String changeStatus) {}

record RunChangesResponse(UUID runId, String diffBase,                 // "run_base" | "head"
        List<GitChangeResponse> changes, int filesChanged, int added, int removed, boolean truncated) {}

record RunFileDiffResponse(UUID runId, String path, String diffBase,
        String patch, String originalContent, String modifiedContent, boolean binary, boolean tooLarge) {}

record RunFileContentResponse(UUID runId, String path, String content,
        long sizeBytes, boolean binary, boolean tooLarge, String language) {}
```

`GitChangeResponse` уже существует (используется ревью гейта) — переиспользуется.

### Лимиты (REQ-006), значения по умолчанию

| Параметр | Значение по умолчанию | Источник |
|----------|----------------------|----------|
| Макс. размер содержимого/diff | 1 МБ | `SettingsService` (новый ключ) или константа |
| Макс. файлов в `changes` | 2000 | константа, при превышении `truncated=true` |
| Бинарность | определение по numstat `-`/`-` и/или по NUL в первых N байтах | `RunGitReviewCore` |

> **Guard на обеих сторонах diff.** Лимит размера и бинарность в `buildFileDiff` проверяются не
> только для файла в рабочем дереве (modified-сторона), но и для blob'а базовой ревизии
> (original-сторона) через `RunGitReviewCore.describeRevisionBlob` (`git cat-file -s` + NUL-проба
> без выгрузки содержимого). Иначе удалённые файлы и файлы, бывшие большими/бинарными в базе,
> утекали бы raw `original_content` в обход контракта `too_large`/`is_binary`.

---

## Frontend

### Размещение

Новый таб в `RunDetailView` (`components/run/RunDetailView.jsx`), рядом с
`Run / Graph / Timeline / Information`:

```js
{ key: "code", label: "Code" }
```

Контент таба — новый компонент `components/run/RunCodeEditor.jsx`.

### Компоненты

Ключевой принцип: **один презентационный движок просмотра** `CodeChangesWorkbench` обслуживает
и редактор, и гейт. Второго Monaco-вьюера не появляется.

| Компонент | Тип | Ответственность |
|-----------|-----|----------------|
| `CodeChangesWorkbench.jsx` | **общий, новый** | Дерево \| список изменений \| `DiffViewer`/`FileViewer`. Параметризован: `dataSource` (адаптер gate- или run-эндпоинтов), `capabilities` (read-only vs наличие action-bar), `showFullTree` (полное ленивое дерево или только изменённые файлы) |
| `CodeFileTree.jsx` | общий | Ant Design `Tree` с `loadData` (ленивая подгрузка каталогов) |
| `ChangedFilesList.jsx` | общий | Список изменённых файлов со стат-бейджами `+/−`, иконки статуса (added/modified/deleted/renamed/untracked) |
| `DiffViewer.jsx` | общий | Monaco `DiffEditor` (side-by-side) / unified, переключатель, read-only |
| `FileViewer.jsx` | общий | Monaco `Editor` read-only для просмотра файла целиком |
| `RunCodeEditor.jsx` | новый | Обёртка таба «Code»: `CodeChangesWorkbench` с run-`dataSource`, `showFullTree=true`, run-base, polling |
| `HumanGatePanel.jsx` | **рефакторинг — ОТЛОЖЕН** | План: рендерить `CodeChangesWorkbench` с gate-`dataSource` + свою action-bar. Отложено до итерации с визуальной проверкой gate-флоу (rework-декорации, контекст-меню, takeover) |

`dataSource` — тонкий адаптер, инкапсулирующий разницу: gate-эндпоинты (`/gates/{id}/changes|diff`,
focus-файл, takeover-range, HEAD-база) vs run-эндпоинты (`/runs/{id}/tree|changes|diff|file`, run-base).
Презентационные компоненты о различиях не знают.

Тема Monaco — через существующий `utils/monacoTheme.js` (`configureMonacoThemes`,
`getMonacoThemeName`).

---

## Связь с Human Gate (без дублирования)

Редактор и ревью на гейте — **две поверхности над общими данными**, а не две реализации одного.

| Аспект | Human Gate | Run Code Editor |
|--------|-----------|-----------------|
| Назначение | Действие: approve / rework / takeover / ask | Наблюдение, только чтение |
| Доступность | Когда run остановлен на гейте | На любом статусе run, открыт по умолчанию |
| База diff | `HEAD` + focus-файл / takeover-range | Run base SHA (весь прогон) |
| Объём | Только изменённые под решение файлы | Полное ленивое дерево + накопленный diff |
| Авторизация | `enforceGateRole` (роли гейта) | Право видеть прогон |

**Точки переиспользования:**

- **Backend** — общий `RunGitReviewCore` (git-механика). `GitReviewService` (гейт) и
  `RunCodeViewService` (редактор) отличаются только резолюцией базы и авторизацией.
- **Frontend** — общий `CodeChangesWorkbench` используется редактором. Адаптация `HumanGatePanel` на него
  **отложена**: его `DiffEditor` сплетён с rework-декорациями, контекст-меню «Request Rework», takeover-
  состояниями и markdown-табами (source/diff/preview) — это gate-специфика, и слепой рефакторинг без
  визуальной проверки рискует сломать approve/rework. Компоненты спроектированы под последующую адаптацию.

**Сознательно НЕ делаем:** кросс-навигацию «Open in editor» с гейта — редактор и так основная
открытая поверхность, прыгать некуда; ссылка решала бы несуществующую задачу.

### Маппинг на UX Bitbucket

| Элемент Bitbucket | Реализация |
|-------------------|-----------|
| Дерево источника слева | `RunFileTree` (ленивое) |
| Список изменённых файлов со стат-бейджами | `RunChangedFilesList` |
| Unified / side-by-side переключатель | Сегмент в `RunDiffViewer` |
| Подсветка синтаксиса | Monaco по языку из расширения |
| Breadcrumbs пути | Хедер `RunDiffViewer` / `RunFileViewer` |
| Просмотр файла с номерами строк | Monaco read-only |

### Загрузка данных и polling (REQ-005)

- API-запросы через `apiRequest()` (`api/request.js`).
- Список изменений и diff активного файла перезапрашиваются по существующему `useRunPolling`,
  пока run не в терминальном статусе; на терминальном — опрос останавливается.
- Дерево не поллится целиком; раскрытые каталоги перезагружаются по требованию/при ручном refresh.
- Diff и содержимое запрашиваются только для выбранного файла (REQ-006).

### Производительность фронтенда

- Ленивое раскрытие каталогов (`Tree.loadData`), без предзагрузки всего дерева.
- Debounce на смене активного файла; отмена устаревших запросов (AbortController).
- Маркеры `binary` / `too_large` → плейсхолдер вместо Monaco.
- Виртуализация длинного списка изменений при необходимости.

---

## Тестирование

| Уровень | Что проверяем |
|--------|---------------|
| `@SpringBootTest` + `MockMvc` | 4 эндпоинта: дерево (ленивое, фильтрация служебных путей), changes в RUN_BASE и fallback HEAD, diff отслеживаемого/untracked/бинарного, content + too_large, безопасность путей (403/400), доступ без гейта |
| Unit | `RunGitReviewCore` парсеры (вынесенные из `GitReviewService` — поведение неизменно), `resolveDiffBase`, sanitize путей |
| `RunWorkspaceBootstrap` | Захват `base_head_sha` после подготовки ветки |
| Frontend (vitest) | Форматирование стат-бейджей/статусов, политика остановки polling на терминальном статусе |
| `ArchitectureTest` | Новый сервис в `application`, контроллер в `adapters.rest` — слоёвые правила соблюдены |

---

## Проектные решения

### Решение: База diff — Run base SHA, а не HEAD
**Выбор:** По умолчанию изменения считаются относительно состояния ветки на старте прогона.
**Обоснование:** На гейтах `Gate Decision` создаёт обычные approve-коммиты (`hgdlc(approve): ...`),
продвигающие `HEAD`. При базе `HEAD` после каждого approve diff «обнуляется», и редактор перестаёт
показывать цельную картину «что сделал прогон». База Run base SHA сохраняет накопленный diff за весь run.
**Альтернативы:** Только `HEAD` — отклонено (теряется история между гейтами). Per-node checkpoint —
отклонено для MVP (даёт diff на ноду, а не на весь прогон; усложняет UX).

### Решение: Захват base SHA при bootstrap, без реконструкции
**Выбор:** Записать `base_head_sha` один раз в `RunWorkspaceBootstrap` после подготовки рабочей ветки.
**Обоснование:** В этот момент `HEAD` точно указывает на состояние «до первой ноды». Позже это
восстановить сложно (approve-коммиты, доработки). Один `git rev-parse` дешевле и надёжнее.
**Альтернативы:** Брать самый ранний `node_executions.pre_attempt_sha` — отклонено: это parentless
checkpoint-коммит в скрытом ref, семантически менее очевиден и может быть аннулирован при откате доработки.

### Решение: Fallback на HEAD для legacy/in-flight прогонов
**Выбор:** При отсутствии `base_head_sha` редактор работает в режиме `HEAD` и сообщает об этом клиенту.
**Обоснование:** Прогоны, созданные до миграции, и уже идущие прогоны не имеют записанной базы;
прозрачный fallback избегает ошибок и пустых экранов. Поле `diff_base` в ответе делает поведение явным.
**Альтернативы:** Бэкафилл базы для старых прогонов — отклонено: исходное состояние ветки уже
недоступно без надёжного якоря.

### Решение: Рефакторинг git-операций в RunGitReviewCore вместо дублирования
**Выбор:** Вынести общие git-операции из `GitReviewService` в переиспользуемый компонент.
**Обоснование:** Логика парсинга `name-status`/`numstat`, untracked, чтения содержимого ревизии и
безопасности путей уже отлажена в ревью гейта. Дублирование в редакторе разойдётся со временем.
**Альтернативы:** Скопировать код в новый сервис — отклонено (риск расхождения поведения diff).

### Решение: MVP только на чтение
**Выбор:** Ни один эндпоинт не пишет в рабочее пространство.
**Обоснование:** Запись пересекается с checkpoint/гейтами/валидацией мутаций и требует аудита и
блокировок относительно идущего агента. Сначала — ценность наблюдения, затем редактирование отдельной итерацией.
**Альтернативы:** Сразу read-write — отклонено (риск конфликтов с работающим агентом, объём).
