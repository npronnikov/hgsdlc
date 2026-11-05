# Proposal

## Why

В релизе 2.3.1 кнопка «Остановить» может ждать завершения активной AI/command-ноды вместо отмены запуска: `startRun()` удерживает workflow-lock на протяжении tick-цикла, а `cancelRun()` с коммита `711f788` (`feature(review): multireview`) ждёт тот же lock. В теге `v2.2.0` отмена обходила эту блокировку; необходимо восстановить возможность остановки выполняющегося запуска, не отменяя защиту финализации гейтов.

Причина установлена сравнением исходников и истории Git; пользователь подтвердил версию 2.3.1. Воспроизведение через работающий UI/API ещё не выполнено и должно быть закреплено регрессионными тестами.

## What Changes

- Разделить владение исполнением одного run и workflow-lock, защищающий согласованные решения, работу с workspace и финализацию гейтов.
- Не удерживать workflow-lock во время исполнения AI/command tick-цикла, чтобы отмена могла зафиксировать `CANCELLED` и остановить ACP, не дожидаясь результата ноды.
- Сохранить единственного исполнителя run при повторном start/resume/step dispatch и не терять законное продолжение после гейта или освобождения ACP capacity.
- Сохранить сериализацию отмены с gate finalization, неизменность cancelled-состояния и безопасность очистки workspace, пока исполняющий поток ещё завершает работу.
- Проверить отмену работающих AI/command-нод до первого гейта и после продолжения, гонки повторного dispatch и gate finalization.

Не меняются endpoint, формат ответа, права доступа, состояния run, UI и схема БД. Прерывание bootstrap/Git-финализации, отмена уже начатой внешней публикации и распределённая координация нескольких backend-инстансов вне scope.

## Capabilities

### New Capabilities

- `active-run-cancellation`: отмена выполняющейся AI/command-ноды без ожидания её завершения при единственном исполнителе run, сохранении gate-finalization и безопасном завершении работы с workspace.

### Modified Capabilities

Нет. Контракт `human-approval-role-review`, включая невозможность финализации отменённого run и единственный переход гейта, сохраняется без изменений. Описание lifecycle в `docs/spec/execution/run_lifecycle/` будет уточнено; одноимённой основной OpenSpec capability сейчас нет.

## Impact

- Backend: `RunLifecycleService`, `RunStepService`, `RuntimeCommandService`, execution support, при необходимости `RunWorkspaceCleanupService` и проверки отмены на границах нод.
- Существующие `RunStateTxService`, `NodeExecutionTxService`, ACP lifecycle и command cancellation polling сохраняют свои обязанности; изменяется координация их вызовов.
- Тесты: lifecycle/step unit tests, runtime REST integration с H2, real-process command regression и существующие gate concurrency/finalization tests.
- Документация: `docs/spec/execution/run_lifecycle/spec.md` и `design.md`.
- Новых внешних зависимостей, миграций и frontend-изменений не требуется. Параллельный change `readable-validation-errors` не затрагивается.
