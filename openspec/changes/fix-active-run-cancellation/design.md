# Design

## Context

Мотивация и границы изменения описаны в `proposal.md`. Design необходим: меняются границы координации нескольких сервисов и важен порядок конкурентных действий.

Проверенные точки реализации:

- `RunLifecycleService.startRun()` и `resumeRun()` вызывают синхронный `RunStepService.processRunStep()` внутри `RunWorkflowLockService.withLock()`. Лок остаётся занят на время `executeNodeTurn()` или ожидания command-процесса.
- `cancelRun()` с `711f788` приобретает тот же workflow-lock **до** транзакции `RunStateTxService.cancelRun()` и вызова `AcpProcessLifecyclePort.stop()`. В `v2.2.0` этого приобретения не было; оно присутствует в 2.3.0/2.3.1 и текущем master.
- После решений гейтов `RuntimeCommandService.dispatchProcessRunStep()` запускает tick напрямую; продолжение approval публикуется через `afterUnlock()`. ACP capacity promotion также использует step dispatch. Удалить только внешний lock старта недостаточно для защиты от повторного dispatch.
- `RunStateTxService` и `NodeExecutionTxService` уже защищают ряд поздних записей от `CANCELLED`. Но `GateTxService.openGate()` безусловно устанавливает `WAITING_GATE`: одного предварительного чтения статуса в tick недостаточно для новых границ конкурентности.
- `DefaultProcessExecutionAdapter` опрашивает отмену каждые 5 секунд; файл идентичен в `v2.2.0` и HEAD. Остановка ACP использует существующий lifecycle-порт и завершение дерева процессов.
- `RunWorkspaceCleanupService` под workflow-lock перечитывает статус и допускает очистку cancelled-run. После выноса tick за этот lock нужно отдельно учитывать ещё работающий worker.
- Тест `GateReviewFinalizationTest.cancellationSharesWorkflowLockAndGateGuardWithPendingFinalization` намеренно требует ожидания отмены во время Git-финализации. Основная spec `human-approval-role-review` запрещает финализацию cancelled-run; этот контракт не меняется.

## Goals / Non-Goals

**Goals:**

- Сделать workflow-lock доступным отмене во время ожидания активной AI/command-ноды.
- Отделить право одного worker исполнять run от блокировки согласованных workflow-решений.
- Закрыть вызванные этим разделением гонки: двойной dispatch, потеря продолжения, позднее открытие гейта и очистка каталога до выхода worker.
- Проверять прогресс отмены через барьеры, а не через ожидание штатного timeout ноды.

**Non-Goals:**

- Не удалять workflow-lock из отмены и финализации гейтов и не ослаблять существующие gate guards/receipts.
- Не добавлять новый cancellation state, endpoint, background executor, внешнюю зависимость или DB lease.
- Не обещать мгновенное прерывание bootstrap, checkpoint/Git-операций, финализации approval, внешних CI-заданий или уже начатой публикации.
- Не переделывать ACP retry policy, публикацию, multi-instance coordination или UI как самостоятельные функции.

## Decisions

### 1. Разделить execution ownership и workflow-lock

Добавить application-support координатор `RunExecutionCoordinator` с владением на уровне run. Один owner охватывает подготовку старта и tick; cancellation не приобретает это владение. Общая точка координации используется для start, resume и прямого step, включая dispatch после гейтов, retry/recovery и ACP capacity promotion.

Координатор не блокирует второй worker в ожидании владельца: повторный dispatch объединяется с уже принятым продолжением. Хранить pending wakeup и атомарно передавать/освобождать ownership; между проверкой pending и освобождением не должно быть окна потери уведомления. Owner после дополнительного wakeup перечитывает состояние run, а не повторяет старую попытку. Для вложенных синхронных вызовов start/resume/step использовать один ownership scope: не отклонять собственный внутренний вызов и не запускать второй worker. Реестр освобождать после нормального выхода и исключения.

Owner не ждёт другого owner под workflow-lock. Короткое состояние координатора защищается отдельно; его monitor не удерживается при workflow/DB/процессном I/O. Координатор должен предоставлять проверяемый под workflow-lock признак активного использования workspace для cleanup; резервирование начала работы согласуется с той же границей.

**Альтернативы:** убрать только lock отмены — нарушает gate finalization ordering; убрать только lock старта — теряет прежнюю защиту от двойного исполнения; держать второй блокирующий lock во всех HTTP-командах — переносит зависание в другую блокировку; просто отбрасывать занятые dispatch — может потерять продолжение после открытия гейта или постановки в capacity queue.

### 2. Освобождать workflow-lock до выполнения нод

В `RunLifecycleService` оставить согласованную проверку `CREATED/RUNNING`, cleared workspace и bootstrap под workflow-lock, но запуск tick выполнять только после выхода из **всех** внешних workflow-lock scopes. Учесть вложенность resume → start; существующий `afterUnlock()` пригоден для отложенного действия, но не заменяет execution ownership.

В `RunStepService` и сервисах нод workflow-lock не должен охватывать целиком `AiNodeExecutionService.execute()` или `CommandNodeExecutionService.execute()`. Разделить необходимые участки: согласованная проверка/резервирование попытки и короткая финальная мутация выполняются с актуальным состоянием, длительный вызов агента/команды — без workflow-lock. Это не требует замены синхронного tick-цикла асинхронной машиной состояний.

Начало следующей попытки, открытие human gate и переход к terminal/publish согласовать с отменой под workflow-lock с повторной проверкой `CANCELLED` перед мутацией. Существующие transactional guards сохранить; недостающий guard для открытия гейта добавить в `GateTxService`. Результат ноды, пришедший после отмены, не должен планировать auto-retry или переход дальше. Для подготовки внешнего вызова, уже находящейся в полёте во время отмены, повторно проверять cancelled-состояние до передачи управления процессу и после получения/регистрации процесса, чтобы отмена не оставила поздно созданный агент без остановки.

**Альтернатива:** вынести один `runTickSafely()` без проверки остальных входов и поздних мутаций — убирает исходное ожидание, но допускает повторное исполнение и восстановление cancelled-run через `openGate()`.

### 3. Сохранить текущую транзакционную отмену и gate ordering

`cancelRun()` продолжает использовать workflow-lock, затем отдельную транзакцию `RunStateTxService.cancelRun()`, затем остановку ACP. Транзакция фиксирует run/node cancellation и audit до попытки остановить процесс. Никакого ожидания execution ownership или выхода command-worker в этом пути нет.

Git-финализация продолжает удерживать workflow-lock до завершения принятого решения. Если она первой получила lock, отмена выполняется после неё; если первой зафиксирована отмена, финализация не продолжается. Deferred step после финализации проходит общий execution coordinator и повторную проверку статуса. Не менять idempotency receipts, reviewer decisions и состав открытых gate statuses.

Command cancellation использует существующий 5-секундный опрос. ACP останавливается существующим lifecycle-портом; при ошибке остановки статус не откатывается. Не добавлять новый UI loading/notification contract.

### 4. Не очищать workspace, пока owner завершает работу

В `RunWorkspaceCleanupService.cleanRunLocked()` вместе с текущим статусом проверять execution ownership. При активном owner очистку пропускать, а не ждать его выхода под workflow-lock. Последующий штатный проход повторит очистку после освобождения ownership. Тот же порядок применяется к AGE и LOW_SPACE; сохранение failure snapshots и `_run`-данных не меняется.

Проверка active-owner и резервирование нового owner должны быть согласованы с workflow-lock, чтобы между проверкой cleanup и началом исполнения не появлялся неучтённый worker. Завершающийся worker имеет право ненадолго приобретать workflow-lock для согласованного выхода; поэтому cleanup не должен ждать его, удерживая этот lock.

**Альтернатива:** ориентироваться только на `run.status` — после `CANCELLED` процесс ещё может жить до следующего опроса и работать с файлами.

### 5. Доказать исправление на границах конкурентности

- Сначала добавить failing regression в `RunLifecycleServiceTest`: рабочий поток входит в mocked `processRunStep()` и ждёт latch, cancellation должна дойти до state service и ACP stop до освобождения latch. Обязательно освобождать барьеры в `finally`, чтобы тест не зависал на старой реализации.
- Unit tests координатора: same-run single owner, unrelated-run progress, nested start/resume/step, pending continuation на выходе, capacity wakeup, освобождение после исключений.
- H2 runtime/REST integration: управляемый fake ACP turn с наблюдаемым start/stop; отмена через настоящий endpoint до освобождения turn и без прямой подмены `RunStateTxService.cancelRun()`.
- Command integration: реальный локальный shell-процесс с дочерним процессом и маркером готовности, а не fake успешный ответ адаптера. После REST cancel ответ приходит до штатного окончания команды; PID-ы завершаются существующим polling. Использовать временный локальный Git и очистку процессов в `finally`.
- Параметризовать первоначальный запуск и продолжение после гейта; отдельно проверить resume, поздний success/failure, cancel-before-next-gate и repeated cancel/audit.
- Сохранить existing gate-finalization/reviewer race tests и добавить cleanup-during-cancelled-worker. Проверять именно ordering и отсутствие второго исполнения; короткие bounded waits использовать как предохранитель теста, не как новый production SLA.

## Risks / Trade-offs

- [Пропуск продолжения при выходе owner] → pending wakeup с атомарным освобождением/передачей, тесты gate и capacity handoff.
- [Новая ABBA-блокировка cleanup/worker] → не ждать ownership под workflow-lock, не удерживать monitor координатора при workflow/DB I/O.
- [Cancelled-run получает поздний gate или новую попытку] → согласовать begin/finalize/gate-open с отменой и добавить late-result/barrier tests.
- [Каталог удалён до завершения процесса] → учитывать ownership, а не только terminal status; повторять cleanup штатным следующим проходом.
- [Bootstrap или Git-финализация всё ещё задерживают cancel] → это явно отдельные критические секции, не обещать общий мгновенный cancel для всех фаз; тесты измеряют активную AI/command-ноду.
- [Подмена реального дефекта mock-тестом] → сочетать воспроизводимый unit regression с REST/H2 и real-command integration; зафиксировать red/green evidence.
- [Несколько JVM] → сохранить текущее single-instance ограничение workflow-lock; distributed execution lease не входит в исправление.

## Migration Plan

1. Внести backend-исправление после проверки planning artifacts и выполнить regression/full test suite.
2. Развернуть обычным способом без DB-миграций и изменений frontend-клиента. Не переносить старые approval snapshots из 2.2.0: их compatibility contract не меняется.
3. Проверить на тестовом стенде отмену работающей AI-ноды и command-ноды из Run Console/Flow Debugger, историю cancellation и отсутствие новых нод после неё.
4. При откате вернуть предыдущую backend-сборку штатным deployment rollback. Persistent states не меняются; откат вернёт известное ожидание отмены. Рабочие run при перезапуске обрабатываются существующим recovery, а не новым механизмом миграции.
