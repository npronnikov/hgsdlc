# Показ `.hgsdlc` + подсветка produced_artifacts: дизайн

Дата: 2026-07-05
Статус: одобрен к реализации

## Цель

1. Отображать каталог `.hgsdlc` пользователю в представлениях **code** и **gate** (сейчас он жёстко скрыт).
2. Механизм скрытия — `.gitignore` (что заигнорено — то скрыто), плюс `.git` скрыт всегда. Хардкод `.hgsdlc` в hidden-списках убирается.
3. Подсвечивать бейджем файлы, объявленные во flow как `produced_artifacts`, в обоих представлениях.

## Ключевой принцип: display ≠ commit

Сейчас `.hgsdlc` скрыт И в отображении, И исключён из коммитов. Меняем **только отображение**. Commit-эксклюзия `.hgsdlc` (`:(top,exclude).hgsdlc/**`) **остаётся** во всех местах, где коммитятся изменения — иначе рантайм-мусор (`.hgsdlc/nodes/**`, step-summary, quarantine, манифесты) попадёт в репозиторий пользователя при approve/publish.

**Следствие (подтверждено с пользователем):** `.hgsdlc` виден в списке changes гейта, но НЕ коммитится на approve. Асимметрия осознанная и оставлена так ради безопасности репозитория пользователя.

Места commit-эксклюзии, которые НЕ трогаем: `RunBranchSyncService:83`, `CheckpointService:157`, `GateApproveCommitService:44`, `RunPublishService:218`.

## Backend — отображение

### Дерево кода (`RunCodeViewService`)
- `ALWAYS_HIDDEN`: `{".git", ".hgsdlc"}` → `{".git"}` (убрать `.hgsdlc`).
- Скрытие управляется `.gitignore`: обход дерева прячет git-игнорируемые пути (через `git check-ignore` / `git ls-files`-подход), `.git` всегда скрыт. `.hgsdlc` больше не хардкодится в hidden.

### Changes гейта (`RunGitReviewCore`)
- Убрать `.hgsdlc` из `isRuntimeInternalPath` (строки ~88–97). Список untracked уже строится через `git ls-files --others --exclude-standard` (уважает `.gitignore`), поэтому `.hgsdlc` появится в changes, если не заигнорен.
- Фильтр агентского workspace (`excludedAgentPrefix` / `isAgentWorkspacePath`) сохраняем — он про другое.

## Backend — подсветка produced_artifacts

- Источник: `NodeModel.producedArtifacts` (объявленные понодно во flow). Для run считаем **объединение** объявленных путей по всем нодам flow, резолвим в workspace-относительные пути через `ArtifactPathResolver`.
- Добавляем булев флаг `produced` в DTO записи изменения (`GitChangeEntry`) и в узел дерева кода (`RunCodeViewService` tree node DTO).
- Флаг `produced = true`, если путь записи входит в объединение объявленных produced-путей run.

## Frontend

- Дерево кода и список changes гейта перестают отфильтровывать `.hgsdlc` (следствие backend-изменений — фронт просто рендерит то, что пришло).
- На записях с `produced === true` — визуальный бейдж/тег («artifact») в общих компонентах `ChangedFilesList` / `CodeFileTree` (используются и в code, и в gate через общий `CodeChangesWorkbench`).

## Тестирование

- **Backend-юнит:** (a) `produced`-флаг проставляется по объединению объявленных путей run; (b) `.hgsdlc` больше не скрыт хардкодом, скрытие идёт по `.gitignore`; (c) `.git` всё ещё скрыт; (d) commit-эксклюзия `.hgsdlc` не изменилась (approve/publish не коммитят `.hgsdlc`).
- **Frontend-компонент:** (a) `.hgsdlc`-записи рендерятся; (b) бейдж показывается ровно на `produced`-записях.
- **E2E:** отложено — свяжется с приостановленным планом E2E Priority-1 (Suite F/gate).

## Осознанно вне скоупа (YAGNI)

- Изменение commit-поведения `.hgsdlc` (остаётся исключённым из коммитов).
- Фильтр/группировка «только артефакты» — только бейдж, без фильтрации.
- Скрытие отдельных под-путей `.hgsdlc` иначе как через `.gitignore`.

## Открытые риски

- `.hgsdlc` в changes = заметный рантайм-шум в ревью (принято пользователем).
- Манифесты `ArtifactMaterializer` под `.hgsdlc` станут видимыми (ожидаемо при показе `.hgsdlc`).
- Производительность: расчёт объединения produced-путей + git-ignore проверки на каждый листинг — держать дёшево (один `git ls-files`/`check-ignore` за листинг, union считать один раз на запрос).
- Взаимодействие с quarantine-сервисом, который правит `.git/info/exclude` для runtime-rules — проверить, что показ `.hgsdlc` не конфликтует с restore-логикой карантина.
