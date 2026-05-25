# План: режим публикации `direct_push`

## 1. Контекст и проблема

Сейчас runtime поддерживает публикацию в режимах:

1. `branch` — push в рабочую ветку (`work_branch`).
2. `pr` — push в рабочую ветку + создание pull request.
3. `local` — только локальный commit в workspace.

Для сценария последовательных запусков поверх общей целевой ветки (`target_branch`) не хватает режима, где изменения сразу попадают в `target_branch` без PR. Нужен новый режим `direct_push`.

## 2. Цель

Добавить `publish_mode=direct_push`, в котором runtime:

1. Делает финальный commit как и в существующих режимах.
2. Публикует commit напрямую в `origin/<target_branch>`.
3. При внешнем изменении `target_branch` корректно завершает run в `PUBLISH_FAILED` (fail-fast).

## 3. Нецели (v1)

1. Не добавляем авто-rebase/авто-merge.
2. Не добавляем распределенные блокировки между инстансами.
3. Не связываем системный флаг `allow_parallel_runs` с `direct_push` отдельной бизнес-логикой.
4. Не меняем механику `human_approval` (approval commit остается локальным шагом внутри workspace run-а).

## 4. Функциональный контракт `direct_push`

1. При успешном завершении run изменения гарантированно находятся в `target_branch`.
2. `pr_status` всегда `SKIPPED`.
3. `push_status` отражает итог push в `target_branch`.
4. Если `target_branch` уехала до публикации или в момент публикации, run падает в `PUBLISH_FAILED`.

## 5. State machine публикации

### 5.1 Верхнеуровневые переходы run

1. `RUNNING` -> terminal node -> `WAITING_PUBLISH` (`publish_status=PENDING`).
2. `WAITING_PUBLISH` -> `publish_started` -> `publish_status=RUNNING`.
3. Успех publish -> `COMPLETED`.
4. Ошибка publish -> `PUBLISH_FAILED`.
5. `retry publish` -> `WAITING_PUBLISH` -> повтор pipeline.

### 5.2 Pipeline шаги для `direct_push`

1. `commit`: сформировать финальный commit (`createFinalCommit`).
2. `fetch_target`: `git fetch origin <target_branch>`.
3. `ff_check`: `git merge-base --is-ancestor origin/<target_branch> HEAD`.
4. `push_target`: `git push origin HEAD:<target_branch>`.
5. `complete`: отметить publish завершенным.

### 5.3 Поведение при гонке

Даже если `ff_check` прошел, между проверкой и `push_target` ветка может измениться. В этом случае push вернет ошибку (обычно non-fast-forward), и run уходит в `PUBLISH_FAILED`.

## 6. Ошибки и коды

Минимальный набор кодов для v1:

1. `TARGET_BRANCH_MOVED` — не прошла FF-проверка (ветка уже ушла вперед).
2. `TARGET_PUSH_REJECTED` — удаленный push отклонен (non-fast-forward/branch protection).
3. `TARGET_PUSH_AUTH_FAILED` — ошибка авторизации на push.
4. `TARGET_SYNC_FAILED` — ошибка fetch/синхронизации перед push.

Все ошибки должны попадать в:

1. `runs.error_code`.
2. `runs.error_message`.
3. аудит `publish_failed` с деталями шага и усеченным stderr.

## 7. Изменения backend

### 7.1 Domain / enum / validation

1. Добавить `DIRECT_PUSH` в [backend/src/main/java/ru/hgd/sdlc/domain/execution/RunPublishMode.java](../../backend/src/main/java/ru/hgd/sdlc/domain/execution/RunPublishMode.java).
2. Разрешить `publish_mode=direct_push` в [backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java).

### 7.2 Publish pipeline

Изменить [backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java):

1. Добавить отдельную ветку исполнения для `RunPublishMode.DIRECT_PUSH`.
2. Реализовать шаги `fetch_target`, `ff_check`, `push_target`.
3. Маппинг ошибок git/stdout/stderr на целевые коды из раздела 6.
4. Добавить audit-события:
   1. `publish_target_sync_started/finished`.
   2. `publish_target_ff_check_passed/failed`.
   3. `publish_target_push_started/finished`.

### 7.3 Транзакционные статусы publish

Изменить [backend/src/main/java/ru/hgd/sdlc/application/execution/PublishPipelineTxService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/PublishPipelineTxService.java):

1. Для `direct_push` в `markRunWaitingPublish`:
   1. `publish_status=PENDING`
   2. `push_status=PENDING`
   3. `pr_status=SKIPPED`
2. Для `markPublishCompleted`:
   1. `push_status=SUCCEEDED`
   2. `pr_status=SKIPPED`
3. Для `markPublishFailed(step=push)`:
   1. `push_status=FAILED`
   2. `pr_status` не изменяется (`SKIPPED`)

### 7.4 Совместимость и миграции БД

1. Новых колонок не требуется.
2. Liquibase миграция не обязательна, если `publish_mode` хранится строкой и приложение корректно читает новый enum.
3. Проверить, что исторические run с режимами `LOCAL|BRANCH|PR` читаются без регрессий.

## 8. Изменения API и frontend

### 8.1 API доступных режимов

Изменить [backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java](../../backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java):

1. Добавить режим `direct_push` в `listAvailablePublishModes(...)`.
2. Название для UI: `Direct Push (target branch)` (или локализованный аналог).

### 8.2 Экран запуска run

Изменить [frontend/src/pages/RunLaunch.jsx](../../frontend/src/pages/RunLaunch.jsx):

1. Отобразить `direct_push` в селекте режимов.
2. Показать warning при выборе режима:
   1. если `target_branch` изменится извне до публикации, run завершится `PUBLISH_FAILED`.

### 8.3 Экран статуса run

Изменить:

1. [frontend/src/pages/RunConsole.jsx](../../frontend/src/pages/RunConsole.jsx)
2. [frontend/src/components/run/NodeDetailPanel.jsx](../../frontend/src/components/run/NodeDetailPanel.jsx)

Добавить корректные тексты для `publish_mode=direct_push`, включая отображение причины fail при `TARGET_BRANCH_MOVED`/`TARGET_PUSH_REJECTED`.

## 9. Тестовый план

### 9.1 Unit tests

1. `CreateRunValidatorTest`:
   1. принимает `direct_push`.
   2. не ломает `branch|pr|local`.
2. `RunPublishServiceTest`:
   1. happy path `direct_push`.
   2. падение на `ff_check` -> `TARGET_BRANCH_MOVED`.
   3. падение на push rejected -> `TARGET_PUSH_REJECTED`.
   4. auth error -> `TARGET_PUSH_AUTH_FAILED`.
3. `PublishPipelineTxServiceTest`:
   1. корректные `push_status/pr_status` для `direct_push`.

### 9.2 Integration tests

1. Сценарий “ветка ушла до публикации”:
   1. запустить run c gate (`human_approval`) и `direct_push`.
   2. во внешнем процессе запушить commit в `target_branch`.
   3. завершить run -> ожидать `PUBLISH_FAILED`, `error_code=TARGET_BRANCH_MOVED`.
2. Сценарий успешного direct push:
   1. run завершается `COMPLETED`.
   2. HEAD `target_branch` содержит commit run-а.
3. Сценарий гонки check/push:
   1. имитировать обновление ветки после `ff_check`.
   2. ожидать `TARGET_PUSH_REJECTED`.

### 9.3 Smoke/regression

1. Проверить publish в режимах `branch` и `pr`.
2. Проверить UI run launch и run console.

## 10. Наблюдаемость и эксплуатация

1. Логировать отдельными шагами:
   1. target sync
   2. ff check
   3. push target
2. Для `publish_failed` в payload включать:
   1. `target_branch`
   2. `step`
   3. `stderr` (truncated)
3. Добавить операторскую подсказку:
   1. при `TARGET_BRANCH_MOVED` — повторить запуск после актуализации ветки.

## 11. Rollout план

1. Реализовать backend + unit/integration тесты.
2. Добавить режим в API publish modes.
3. Включить UI warning и отображение статусов.
4. Прогнать e2e на тестовом проекте с реальным remote.
5. Включить в production.

## 12. Критерии приемки

1. Пользователь может выбрать `publish_mode=direct_push` при запуске run.
2. Успешный run публикует изменения напрямую в `target_branch`.
3. Если `target_branch` изменилась извне до push, run уходит в `PUBLISH_FAILED` с ожидаемым кодом.
4. Retry publish работает и корректно переходит `PUBLISH_FAILED -> WAITING_PUBLISH -> ...`.
5. Режимы `branch` и `pr` не регрессируют.

## 13. Риски и ограничения

1. Без блокировок возможны гонки, поэтому fail-fast на push — ожидаемое поведение.
2. Branch protection может полностью запретить `direct_push` для части репозиториев.
3. Операторы должны понимать, что `direct_push` менее “безопасен” процессно, чем `pr`.

