# Дизайн: артефакт-осведомлённый гейт + save-on-switch в Code

**Дата:** 2026-07-04
**Ветка:** feature/code-workbench-gate-unification

## Проблема

Унифицированный гейт (`CodeChangesWorkbench`) диффит и редактирует **реальный git-воркспейс**.
Это работает для артефактов `scope: project` (их путь = путь файла воркспейса), но ломается для
`scope: run`:

- run-scoped артефакты (напр. сгенерированный агентом дизайн) физически лежат под
  `.hgsdlc/nodes/<node>/attempt-N/<path>`, а не в реальном воркспейсе;
- они не попадают в git-changes, а `.hgsdlc`-фильтр (`RunGitReviewCore.listChanges`) их скрывает;
- в итоге пользователь не видит и не может отредактировать такой артефакт в гейте, а его правки не
  доходят до downstream-ноды.

Отдельная проблема Code-вкладки (direct-save): правки в буфере не пишутся на диск до нажатия Save;
при переходе на другой файл легко забыть сохранить, а при уходе со страницы несохранённое теряется.

Payload гейта уже содержит для каждого editable-артефакта: `artifact_key`, `path`, `workspace_path`,
`scope`, `required`, `source_node_id`, `source_artifact_version_id`, `source_path`, `content`.

## Цель

1. Гейт (human_input и human_approval) редактирует объявленные **modifiable-артефакты** одинаково,
   независимо от scope: правки видны (Diff против источника), сохраняются в артефакт, потребляются
   downstream по `by_ref`.
2. В Code-вкладке (direct-save) переключение файла с несохранёнными правками предлагает сохранить и
   не теряет данные.

## Решения (зафиксированы в брейншторме)

- **Diff артефакта — против источника:** original = source-версия (оригинал агента /
  `source_artifact_version_id` / `source_path`), modified = текущий контент артефакта.
- **Охват:** только **editable** (modifiable) артефакты, в **обоих** гейтах. Read-only
  reference-артефакты (спека для ознакомления) — отдельной итерацией, не в этой спеке.
- **Презентация:** единый список, дедуп (project-артефакт совпадает с git-change по пути; run-артефакт
  добавляется отдельной строкой).
- **Источник контента:** ленивые артефакт-эндпоинты (контент грузится по выбору, без раздувания payload).
- **`.hgsdlc`-фильтр:** остаётся — git-changes чистый, артефакты идут из артефакт-канала.

---

## Часть 1. Артефакт-осведомлённый гейт

### 1.1 Backend — новые артефакт-эндпоинты

Резолвинг артефакта по `key` — через существующий `HumanInputArtifactResolver.resolve(run, node,
execution)`, который отдаёт `HumanInputEditableArtifact` (в нём `artifactKey`, `path`, `workspace_path`
через `resolveProducedArtifactPath`, `sourcePath`, `sourceArtifactVersionId`). Все три эндпоинта под
`AuthorizationService.requireGateRespond` (та же авторизация, что у остальных gate-действий).

- `GET /api/gates/{gateId}/artifact/diff?key=<artifactKey>` →
  `{ artifact_key, original_content, modified_content, is_binary, too_large }`.
  - `original_content` = контент source-версии: если есть `source_artifact_version_id` — читать по
    версии; иначе по `source_path`; если source отсутствует — `""` (артефакт полностью «добавлен»).
  - `modified_content` = текущий контент артефакта из `workspace_path`
    (`resolveProducedArtifactPath(run, execution, scope, path)`).
  - `is_binary` / `too_large` — по тем же порогам, что git-дифф (`MAX_CONTENT_BYTES`, бинарь-детект).
- `GET /api/gates/{gateId}/artifact/file?key=…` →
  `{ artifact_key, content, hash, language, is_binary, too_large }`.
  - `content` = текущий контент (`workspace_path`), `hash` = sha256 (для оптимистичной блокировки,
    как в run-file), `language` — по расширению `path`.
- `GET /api/gates/{gateId}/artifact/raw?key=…` → сырые байты текущего контента (image/preview).
  - Читает `workspace_path` напрямую **в обход** `.hgsdlc`-скрытия (это легальный editable-артефакт).

**Submit — без изменений.** Существующий `POST /gates/{id}/submit-input` уже пишет правки в артефакт
через `GateSubmissionValidator` → `resolveProducedArtifactPath`, и downstream читает по `by_ref`.

Новый сервис-метод, напр. `GitReviewService.artifactDiff/artifactFile/artifactRaw(gateId, key, user)`,
или отдельный `GateArtifactViewService` (следовать существующему разбиению gate-сервисов).

### 1.2 Frontend — `gateCodeDataSource` становится артефакт-осведомлённым

Гейт передаёт data source множество editable-артефактов (`{ key, path, workspace_path }[]`, из
`human_input_artifacts`). Data source роутит по признаку «путь — editable-артефакт»:

- `loadDiff(path)`: артефакт → `GET /gates/{id}/artifact/diff?key=…` (маппинг в
  `{ original_content, modified_content, is_binary, too_large }`); иначе — существующий
  `/gates/{id}/diff`.
- `loadFile(path)`: артефакт → `/gates/{id}/artifact/file?key=…` (`{ content, hash, language, … }`);
  иначе git `/gates/{id}/file`.
- `loadRaw(path)`: артефакт → `/gates/{id}/artifact/raw?key=…`; иначе существующий run-raw.
- `loadChanges()`: возвращает **union(git_changes, editable-артефакты)** с флагом `is_artifact` на
  строках-артефактах. Дедуп по пути: если артефакт совпал с git-change — одна строка (артефакт
  приоритетнее, помечена editable); run-артефакт (не в git-changes) — отдельная строка.

Матчинг «путь ↔ артефакт» — по `matchesAnyEditablePath` (суффикс, как везде в гейте).

### 1.3 Frontend — список и маркер

`ChangedFilesList` уже умеет `actionPaths` (зелёный action-бейдж) и `dirtyPaths`. Добавляется признак
`is_artifact` на строке (для дедупа и, опционально, иконки «artifact»). Редактируемость/подсветка/
auto-open уже реализованы (`editablePaths` / `requiredPaths` / `isActionFile`) и работают поверх
union-списка без изменений семантики.

### 1.4 Data flow (агентский дизайн, scope: run)

1. Список гейта = git-changes + `design.md` (run-артефакт, отдельная строка, editable + required).
2. Клик по `design.md` → data source видит артефакт → `/gates/{id}/artifact/diff?key=design` →
   original = оригинал агента, modified = текущий.
3. Diff показывает правки человека vs агент; Source редактируем (`isActionFile` → открывается в Source).
4. Правка → буфер → **Submit input** → пишется в артефакт → downstream-нода читает исправленный по
   `by_ref`.

### 1.5 Edge cases / errors

- Бинарный/крупный артефакт → `is_binary` / `too_large` (плейсхолдеры, как в git-диффе).
- Артефакт без source → `original_content = ""` (полностью «добавлен»).
- Дедуп: строка-артефакт приоритетнее одноимённого git-change.
- `artifact/raw` обходит `.hgsdlc`-скрытие **только** для резолвнутого по key артефакта (не произвольный
  путь) — иначе `NotFoundException`.

---

## Часть 2. Save-on-switch в Code-вкладке (direct-save)

**Поведение.** При переключении файла, если текущий файл dirty и `editMode === 'direct-save'` →
модалка «Несохранённые изменения в `<файл>`. Сохранить перед переходом?»:

- **Сохранить** → `await save()` текущего файла, затем переход к новому.
- **Отменить правки** → `revert()` (сброс буфера), затем переход.
- **Отмена** → остаёмся на текущем файле (переход не выполняется).

**Область.** Только direct-save (Code-вкладка). В гейте (buffered) не нужно: буфер по путям сохраняется
между файлами и уходит на Submit input.

**Реализация.** Перехват выбора файла в `CodeChangesWorkbench` (обёртка над `wb.openDiff/openFile`,
передаваемая в `ChangedFilesList`/`CodeFileTree` как `onSelect`). Гард активен при
`editMode === 'direct-save' && wb.isDirty`. Если Save падает (409 stale и т.п.) — переход не выполняется,
показывается `saveError` (существующий канал).

---

## Тестирование

**Backend**
- `artifact/diff`: резолвинг по key; `original` = source-версия, `modified` = current; артефакт без
  source → original пусто; бинарь/too_large флаги.
- `artifact/file`: content + hash (sha256), language по расширению.
- `artifact/raw`: отдаёт байты `workspace_path` в обход `.hgsdlc`-скрытия; несуществующий key → 404.
- Авторизация: все три под `requireGateRespond`.

**Frontend**
- `gateCodeDataSource`: роутинг loadDiff/loadFile/loadRaw на artifact/* для editable-артефакта, на git —
  для прочих.
- `loadChanges`: union + дедуп по пути + флаг `is_artifact`; run-артефакт отдельной строкой.
- Workbench: клик по артефакту → Diff original=source; Source редактируем; submit — существующий контракт.
- Save-on-switch: dirty + direct-save + переход → модалка; Сохранить/Отменить правки/Отмена ведут
  корректно; buffered-режим (гейт) модалку не показывает.

## Вне охвата (следующие итерации)

- Read-only reference-артефакты (спека SDD «для ознакомления») в списке гейта.
- Баг детекта изменений: untracked-файл остаётся «change» даже после revert правок (отдельно).
