# План работ: Редактор кода прогона (Run Code Editor)

**Статус:** draft · **Дата:** 2026-06-30 · **Связано:** [spec](../spec/execution/run_code_editor/spec.md) · [design](../spec/execution/run_code_editor/design.md)

## Цель

Производительный веб-редактор уровня прогона для просмотра изменений кода во время и после
выполнения flow. UX-эталон — **Bitbucket online editor**. **MVP — только чтение**; редактирование — пост-MVP.

## Ключевые решения (зафиксированы)

- **База diff:** Run base SHA (состояние ветки на старте прогона); fallback — `HEAD`.
- **Live-обновление:** polling (переиспользуем `useRunPolling`); SSE/WebSocket — пост-MVP.
- **Размещение:** новый таб **«Code»** в `RunDetailView` (RunConsole).

---

## Фаза 0 — Подготовка базы diff (фундамент) ✅ ВЫПОЛНЕНО

| # | Задача | Файлы | Статус |
|---|--------|-------|--------|
| 0.1 | Миграция `065-run-base-head-sha.sql` (`ALTER TABLE runs ADD COLUMN base_head_sha VARCHAR(64)`) + регистрация в `db.changelog-master.yaml` | `db/changelog/065-run-base-head-sha.sql` | ✅ |
| 0.2 | Поле `RunEntity.baseHeadSha` (nullable) | `domain/execution/RunEntity.java` | ✅ |
| 0.3 | Захват `base_head_sha = git rev-parse HEAD` после подготовки рабочей ветки (идемпотентный `recordBaseHeadSha`) | `RunWorkspaceBootstrap.java`, `RunStateTxService.java` | ✅ |
| 0.4 | Тесты: захват в bootstrap + идемпотентность/blank-guard `recordBaseHeadSha` | `RunWorkspaceBootstrapTest`, `RunStateTxServiceBaseHeadShaTest` | ✅ |

**Критерий готовности:** новый прогон стартует с непустым `base_head_sha`; старые — `null`. ✅

**Примечание:** запись базы добавляет один `save(run)` при checkout → `resource_version` прогона
увеличивается на 1; baseline-снапшоты `runs-get-waiting/completed`, `runs-list-waiting` обновлены.
Весь backend-набор тестов зелёный.

---

## Фаза 1 — Рефакторинг git-ядра (без изменения поведения)

| # | Задача | Файлы |
|---|--------|-------|
| 1.1 | Выделить `RunGitReviewCore`: `listChanges(run, base)`, `listRangeChanges`, `buildDiff(run, base, path)`, `readRevisionContent`, `readCurrentContent`, парсеры numstat/name-status/untracked, sanitize пути | новый `application/execution/service/RunGitReviewCore.java` |
| 1.2 | Перевести `GitReviewService` на делегирование в core (gate-специфика — роли/focus/takeover — остаётся) | `GitReviewService.java` |
| 1.3 | Регресс-тесты ревью гейта зелёные (поведение неизменно) | существующие тесты |

**Критерий готовности:** все существующие тесты гейтов проходят без изменений ассертов.

---

## Фаза 2 — Backend редактора (read-only)

| # | Задача | Файлы |
|---|--------|-------|
| 2.1 | `resolveDiffBase(run)` (RUN_BASE / fallback HEAD) | `RunCodeViewService.java` |
| 2.2 | `RunWorkspaceTreeService.listDirectory(run, dir)` — ленивый листинг, фильтрация `.git`/`.hgsdlc`/префикса агента, аннотация change_status | `RunWorkspaceTreeService.java` |
| 2.3 | `RunCodeViewService`: changes (range/HEAD + untracked), diff файла, content файла; лимиты размера/бинарности/усечения | `RunCodeViewService.java` |
| 2.4 | Порт `ExecutionQueryUseCase`: новые методы query | `application/execution/port/in/...` |
| 2.5 | Эндпоинты `GET /runs/{id}/tree`, `/changes`, `/diff`, `/file` + response record'ы + маппинг | `RuntimeController.java`, `RuntimeRestMapper.java` |
| 2.6 | Безопасность путей и доступ уровня прогона (без `enforceGateRole`) | контроллер/сервис |
| 2.7 | MockMvc-тесты: дерево, changes (RUN_BASE + fallback), diff (tracked/untracked/binary/too_large), content, path-safety, доступ без гейта | backend test |

**Критерий готовности:** 4 эндпоинта отдают корректные данные на тестовом прогоне; ArchitectureTest зелёный.

---

## Фаза 3 — Frontend: общий вьюер + редактор (read-only, UX Bitbucket) ✅ ВЫПОЛНЕНО (кроме адаптации гейта)

Принцип: **один презентационный движок** `CodeChangesWorkbench` на редактор (и, в будущем, гейт).

| # | Задача | Файлы | Статус |
|---|--------|-------|--------|
| 3.1 | Общие презентационные компоненты: `CodeChangesWorkbench`, `CodeFileTree` (ленивый `loadData`), `ChangedFilesList` (стат-бейджи `+/−`, статусы), `DiffViewer` (Monaco `DiffEditor` + file view, side-by-side/inline/patch, маркеры binary/too_large) | `components/code/...` | ✅ |
| 3.2 | Адаптер `dataSource` для run-эндпоинтов (`/runs/{id}/tree\|changes\|diff\|file`, run-base) | `components/code/runCodeDataSource.js` | ✅ |
| 3.3 | Таб «Code» в `RunDetailView` → `RunCodeEditor` = `CodeChangesWorkbench` (run-`dataSource`, `showFullTree`, polling) | `RunDetailView.jsx`, `RunCodeEditor.jsx` | ✅ |
| 3.4 | **Рефакторинг `HumanGatePanel`** на `CodeChangesWorkbench` | `HumanGatePanel.jsx` | ⏸ **ОТЛОЖЕНО** |
| 3.5 | Регресс гейта | — | n/a (см. 3.4) |
| 3.6 | Polling по интервалу; стоп на терминальном статусе; AbortController/отмена устаревших запросов | `RunCodeEditor.jsx`, `CodeChangesWorkbench.jsx` | ✅ |
| 3.7 | Плейсхолдеры для binary/too_large; тема через `monacoTheme.js` | `DiffViewer.jsx` | ✅ |
| 3.8 | Frontend-тесты (node): форматирование статусов/бейджей, diff-base label, сортировка дерева, basename | `utils/codeReview.test.mjs` (5 тестов) | ✅ |

**Почему 3.4 отложено:** `HumanGatePanel.DiffEditor` глубоко связан с rework-декорациями (`glyphMargin`,
`onMount`-refs, декорации строк), контекст-меню «Request Rework», takeover-состояниями и markdown-табами
(source/diff/preview). Эти поведения — gate-специфика, а не дублирование. Слепой рефакторинг без визуальной
проверки gate-флоу рискует сломать критичный approve/rework. Главный риск дублирования (git-механика) уже
устранён на бэкенде (`RunGitReviewCore`). `DiffViewer`/`CodeChangesWorkbench` спроектированы под последующую
адаптацию гейта отдельной итерацией с визуальной проверкой.

**Критерий готовности (достигнут для редактора):** таб «Code» показывает live-дерево/изменения/diff;
lint без новых ошибок, все фронт-тесты и `vite build` зелёные.

---

## Фаза 4 — Полировка и приёмка

| # | Задача |
|---|--------|
| 4.1 | Прогон на крупном репозитории (отзывчивость дерева/diff, лимиты) |
| 4.2 | Edge-cases: пустые изменения, renamed, deleted, бинарные, огромные файлы, workspace not ready |
| 4.3 | Обновить `docs/spec/execution/run_code_editor/{spec,design}.md` статус → `implemented` |
| 4.4 | Демонстрация на эталонном сценарии (сравнение с Bitbucket online editor) |

---

## Пост-MVP (отдельные итерации)

1. **Редактирование** — запись в рабочее пространство, валидация, аудит, блокировки относительно идущего агента.
2. **Коммит / откат** из редактора (интеграция с checkpoint/гейтами).
3. **Push-обновления** (SSE/WebSocket) вместо polling + file-watcher на воркспейсе.
4. **Поиск по содержимому** репозитория.
5. **Аннотации/комментарии** к строкам.

---

## Риски

| Риск | Митигация |
|------|-----------|
| Range-diff `base..worktree` не включает untracked | Отдельный путь `ls-files --others` + `diff --no-index` (как в HEAD-режиме) |
| Производительность git-вызовов на каждый polling-тик | Один вызов changes на тик; diff/content только для выбранного файла; кэш карты статусов на запрос |
| Расхождение поведения diff гейта и редактора | Общий `RunGitReviewCore` (Фаза 1) |
| Большие/бинарные файлы вешают Monaco | Серверные маркеры `binary`/`too_large` + плейсхолдеры |
| Legacy-прогоны без base SHA | Прозрачный fallback на HEAD с явным `diff_base` в ответе |
