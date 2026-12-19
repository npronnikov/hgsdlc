# План реализации P2 — Run Execution Simplification

## Краткое резюме

Упростить исполнение узлов Run в шести компилируемых этапах. `RunStepService` станет координатором шага, AI и Command получат общий контракт завершения попытки, а результат выполнения будет выражен через типизированный `StepResult`. Основные риски сосредоточены в AI repair, восстановлении checkpoint, границах транзакций и освобождении процессов между тиками.

Исходная ревизия P1 — `b8882376a98abc7aa17ab1735233ae6cb1575a5c`, документация приёмки — `6fa2a7cf3eb875d1b38746c3ec8ce603990a8bec`. [Журнал P1](../2026-12-19-domain-architecture-cleanup/execution-journal.md) фиксирует 4284 passed backend, 33 объяснённых skips, 19/19 PostgreSQL migrations, 109/109 E2E и успешные packaged role checks.

**Условие начала изменения production-кода** — выполнить и записать воспроизводимый нагрузочный baseline P3 на принятой ревизии P1 по [дорожной карте](../README.md). Подтверждённые предварительные исправления по результатам отдельного ревью оформить отдельными коммитами до измерений. Если они затронут production-код P1, принять новую исходную code revision, зафиксировать исправления, SHA и результаты затронутых регрессий, затем снять baseline на этой ревизии. Исторический SHA приёмки P1 сохраняется. Подготовка плана и инвентаризация P2 могут идти до окончания измерений. После P2 тот же профиль используется для сравнения в P3.

### Подтверждённое исходное состояние

| Участок | Текущее поведение | Целевой результат |
| --- | --- | --- |
| `RunStepService` | Проверяет fence и Flow, выбирает попытку, выполняет подготовку Command/Gate/Terminal, обрабатывает ошибки, retry, revisit. 339 строк, 18 полей зависимостей. | Проверка допустимости, выбор узла и попытки, вызов исполнителя, преобразование результата в `Outcome`. |
| `AiNodeExecutionService` | `executeOwned` и `continueOwned` получают `RunStepService`, несколько внутренних методов передают его дальше для проверки RUNNING fence, завершения, retry, revisit и ACP stop. | Прямые зависимости от общих операций завершения и ACP lifecycle. Цикл внутри попытки остаётся в AI. |
| `processOwnedTickStep` | Использует `boolean advanced`, изменяемый `boolean[] paused`, `Runnable pauseTick` и специальное правило Terminal/External Gate. | Явный результат выполненной операции и решение о границе тика. |
| Command | `invokeOwned` исполняет уже подтверждённую попытку, а запуск попытки и публикация выбранного route находятся в `RunStepService`. | Целостный вход в существующий Command executor, общие completion/failure/revisit. |
| `RunNodeTransitionTxService` | Авторитетные транзакции переходов, failed attempt, retry и revisit; также вызывается другими use cases. | Сохранить существующий слой фиксации, его проверки и транзакционные контракты. |

Требования определены разделом P2 дорожной карты, [системной архитектурой](../../../spec/architecture/control-plane-execution-plane.md), [Run Lifecycle spec](../../../spec/execution/run_lifecycle/spec.md), [Run Lifecycle design](../../../spec/execution/run_lifecycle/design.md), [backend-role-authority](../../../../openspec/specs/backend-role-authority/spec.md) и принятым [планом жизненного цикла тика](../2026-12-16-run-tick-lifecycle/plan.md). Отдельно учесть совместимость состояния, сохранённого до P2, включая queued Gate decisions, ожидание AI clarification и per-attempt checkpoints.

## Архитектурные решения

- Сохранить существующие артефакты и ownership P1. Все новые внутренние типы и сервисы P2 находятся в `:modules:orchestration:execution`. Worker регистрирует их через текущую явную Spring composition. API, JSON/HTTP, Flow schema, PostgreSQL schema/grants, Liquibase, placement, queue ordering, topology и настройки ёмкости сохраняют действующие контракты. Миграция данных не требуется.
- `OwnedRunDispatcher` и `OwnedRunDispatchStages` сохраняют жизненный цикл тика, reservation, per-Run writer, process task scope, scanner, backpressure и отдельный Stop. `OwnedRunStepAction.Outcome` остаётся контрактом между шагом и диспетчером. `RunStepService` сохраняет проверку `QUEUED`, resource version, Flow/NodeKind и обработку capacity и pre-commit ACP exceptions.
- Выделить один общий application service `OwnedStepTransitions` для существующих операций `completeOwnedNode`, `completeOwnedRevisit`, `finishOwnedFailure` и точной проверки `RunWork` в RUNNING. Его ответственность ограничена общими переходами, fencing и координацией финализации. Политика и расчёт бюджета retry принадлежат `AiNodeRetry`, физическая работа с checkpoint — существующим `CheckpointService` и `RevisitWorkspaceService`, фиксация — `RunNodeTransitionTxService` и действующим специализированным transaction services. Prompt, session, repair и validation принадлежат AI executor, выполнение shell и выбор Command route — Command executor, открытие и применение решений Gate, а также завершение Terminal — соответствующим специализированным сервисам. Общий сервис не зависит от конкретных executor beans и не выбирает вид узла для исполнения. Его знание NodeKind ограничено действующими проверками допустимости retry/revisit. Общий сервис работает вне длинной DB-транзакции, а вызовы его Spring bean и transaction bean проходят через реальные proxies.
- `AiNodeExecutionService` получает `OwnedStepTransitions`, `AcpProcessLifecyclePort` и действующие `OwnedAcpAttemptStart` / `OwnedAcpClarification` через явные зависимости. Сохраняет prompt preparation, ACP turn, `StartedTurn.work()`, token usage, trace, validation, repair и clarification. Вызов общей финализации остаётся внутри текущего try/catch AI, поскольку ошибка на этом участке может запустить допустимый repair, а audit repair success выполняется после подтверждённого перехода. Clarification сохраняет атомарное открытие Gate с последующей остановкой ACP.
- `StepResult` представляет исход шага на текущем fence и границу тика. Продвижение сообщается только после подтверждения соответствующей owner operation. Для подготовки route и revisit используются действующие `CommandOutput`, `RevisitDecision` и payload summary. Для выполнения переходов сохраняются синхронные owner operations, поэтому обработка ошибки и физические действия остаются в тех же try/catch и writer scope. В результате не передаются сущности JPA, отложенные callbacks, executors, транзакции или ресурсы ACP.
- Общая сигнатура `StepResult execute(OwnedNodeStep step)` применяется к первоначальному AI и Command и может использоваться для других узлов, где это сокращает код. `OwnedNodeStep` — внутренний контекст queued `RunWork`, сохранённого Run/Node и предложенной попытки. Clarification continuation принимает существующие attempt и gate ID явно. Обычный исчерпывающий switch по нормализованному NodeKind достаточен для выбора шести видов узла. Отдельная инфраструктура регистрации исполнителей не требуется. Небольшие Gate/Terminal операции могут быть методами специализированных существующих services или координатора, если извлечение не уменьшает связанность.

Объём P2 ограничен этой координацией. Полное разбиение AI executor, новый execution engine, внутренняя event-driven архитектура, новые Gradle-модули, расширение Command retry, рефакторинг Runtime Settings/Benchmark и оптимизация производительности относятся к отдельным инициативам или P3 при наличии измерений.

### Контракт результата и совместимость тика

Контракт представляет собой record с двумя enum:

```java
record StepResult(Kind kind, TickBoundary boundary) {
    enum Kind {
        ROUTED, REVISITED, RETRY_QUEUED, FAILURE_RECORDED,
        GATE_DECISION_APPLIED, WAITING_FOR_GATE, WAITING_EXTERNAL_GATE,
        TERMINAL_HANDLED, NO_CONFIRMED_ADVANCE
    }

    enum TickBoundary {
        CONTINUE_IF_DISPATCHABLE, END_TICK
    }
}
```

Допустимые комбинации `Kind` и `TickBoundary`:

| Kind | Допустимая граница тика |
| --- | --- |
| `ROUTED`, `REVISITED`, `RETRY_QUEUED`, `GATE_DECISION_APPLIED` | `CONTINUE_IF_DISPATCHABLE` |
| `WAITING_FOR_GATE`, `WAITING_EXTERNAL_GATE`, `TERMINAL_HANDLED`, `NO_CONFIRMED_ADVANCE` | `END_TICK` |
| `FAILURE_RECORDED` | `CONTINUE_IF_DISPATCHABLE` или `END_TICK` по текущему контексту Gate |

Конструктор record отклоняет все прочие комбинации и null. Параметризованный unit test проверяет декартово произведение обоих enum, допустимость каждой пары и mapping каждой допустимой пары к dispatcher `Outcome`. `FAILURE_RECORDED` может означать переход на failure terminal или прямой FAILED Run. За возможность продолжения отвечает существующая повторная проверка `findDispatchable` и `canContinueOwnedTick`.

`NO_CONFIRMED_ADVANCE` означает отсутствие подтверждённого продвижения в рамках текущего вызова. Он возвращается при отказе/потере fence, отсутствии запрошенного clarification reply, отказе применения уже принятой Gate command, отказе подтверждения или отсутствии результата исполнения. Состояние в БД могло измениться, например при отказе ACP stop после успешного открытия clarification Gate. Это должно быть явно документировано на самом типе и проверено сценарием с уже committed Gate. Результат отображается в существующий `Outcome.UNCHANGED`, после чего диспетчер действует по актуальному durable state. Нехватка ёмкости остаётся отдельным `Outcome.CAPACITY_UNAVAILABLE`, а workspace busy обрабатывает dispatcher.

| Сценарий | Результат | `OwnedRunStepAction.Outcome` |
| --- | --- | --- |
| AI/Command, обычный route / подготовленный revisit | `ROUTED` / `REVISITED` | `ADVANCED` |
| Межпопыточный auto-retry / успешная фиксация ошибки AI или Command | `RETRY_QUEUED` / `FAILURE_RECORDED` | `ADVANCED` |
| AI clarification Gate открыт, ACP остановлен | `WAITING_FOR_GATE` | `PAUSED` |
| Human Gate открыт / auto-skip / ранее принятая команда применена | `WAITING_FOR_GATE` / `ROUTED` / `GATE_DECISION_APPLIED` | `PAUSED` / `ADVANCED` / `ADVANCED` |
| Human Gate failure успешно записан | `FAILURE_RECORDED` | `PAUSED`, если к моменту ошибки была установлена текущая граница ожидания, иначе `ADVANCED` |
| External Gate открыт / его подготовка завершилась записанной ошибкой | `WAITING_EXTERNAL_GATE` / `FAILURE_RECORDED` | `PAUSED` |
| Terminal подтвердил итог или очередь публикации | `TERMINAL_HANDLED` | `PAUSED` |
| Stale fence, проигранная гонка, отказ transaction, неподдерживаемый NodeKind, committed Gate с неподтверждённым ACP stop | `NO_CONFIRMED_ADVANCE` | `UNCHANGED` |
| ACP slot отсутствует до старта / capacity exception | отдельный результат допуска | `CAPACITY_UNAVAILABLE` |
| Workspace занят | результат dispatcher | `WORKSPACE_BUSY` |

Сохранить текущую семантику `processOwnedExecutionStep`, где `ADVANCED` и `PAUSED` соответствуют `true`, на время миграции его потребителей. На финальном срезе можно удалить этот boolean adapter после перевода фактических callers (сейчас его используют тесты) на основной контракт. Проверить особый случай, когда у Gate ответ уже записан к завершению прежнего тика: следующий шаг начинается только после закрытия прежнего task scope.

## Шаги реализации

Пути Java ниже заданы относительно `backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/`, если явно не указан другой модуль. Тестовые suites запускать в фактических владеющих Gradle-проектах. Каждый шаг завершается компилируемым Conventional Commit; журнал `execution-journal.md` фиксирует SHA, изменения, тестовые результаты и отдельно объясняет отклонения.

### Шаг 1 — Characterization и матрица существующих переходов (medium)

**Цель** — зафиксировать поведение до извлечения общих операций и уточнить тесты на границах ошибок, попыток и тика.

**Файлы**

- `service/{RunStepService,AiNodeExecutionService,OwnedCommandNodeExecutionService,OwnedRunDispatcher,OwnedRunDispatchStages}.java`, `port/out/OwnedRunStepAction.java`.
- `NodeExecutionTxService.java`, `RunNodeTransitionTxService.java`, `service/{OwnedAcpAttemptStart,OwnedAcpClarification,AiClarificationGateService,OwnedHumanGateOpening,RunTerminalService}.java`.
- Standalone suites `OwnedRunStepServiceTest`, `AiNodeExecutionServiceTest`, `AiRetryContinuationTest`, `CommandNodeExecutionServiceTest`, `OwnedRunCreationPostgresTest`, `AiClarificationRestartIntegrationTest`; execution module `OwnedRunDispatcherTest`, `OwnedHumanGateOpeningTest`.

**Детали реализации**

1. Зафиксировать исторический SHA P1 и фактическую исходную code revision P2, Java 21, исходную чистоту checkout, измерения P3 либо явную отметку об их ожидании. Подготовить воспроизводимую сборку Worker исходной ревизии для двусторонней проверки совместимости в шаге 6. Уточнить реальные callers конструктора, `executeOwned`, `continueOwned`, `prepareOwnedTurn`, `finishOwnedFailure`, `processOwnedExecutionStep` и `processOwnedTickStep`, включая Spring wiring и тестовые mocks. Сопоставить вызовы с транзакционными proxies.
2. Для каждого NodeKind записать последовательность `QUEUED fence → prepare → committed attempt → physical execution → fenced transaction → result`, включая альтернативу принятого Gate decision и продолжения clarification на прежней попытке. Зафиксировать существующие исключения, места преобразования кодов ошибок, порядок audit событий и `Outcome`.
3. Сверить текущую обработку AI repair: prompt failure после commit, lost commit reply, `recordOwnedTurnFinished=false`, stale work при подготовке followup, ошибка подготовки revisit, исчерпание repair, clarification на repair turn, успешный repair audit только при `applied=true`. Проверить failure terminal и `ACP_COMPLETION_STOP_UNCONFIRMED`, `RETRY_PATH_FAILED`.
4. Добавить characterization tests лишь для конкретных пробелов после запуска действующих тестов: отказ transition после repair и отсутствие success audit; Gate failure до/после решения об ожидании; committed clarification Gate с последующим отказом ACP stop; terminal/external gate pause; pending Gate decision `Optional.of(false)` без создания новой попытки; потеря fence между подготовкой и commit. Использовать существующие фикстуры и управляемые barriers, если требуется конкуренция.
5. Зафиксировать расхождение REQ-005 Run Lifecycle spec с текущим кодом — `finishOwnedFailure` выбирает `resolveAiRetryPolicy` только для AI. P2 сохраняет фактическую применимость политики. Изменение retry для Command требует отдельного продуктового решения.

**Зависит от** — принятого P1. Измерения P3 обязательны до любых production-изменений последующих шагов.

**Проверка** — исходные targeted suites проходят, матрица результата и error/commit boundaries подтверждена кодом и тестами; необходимые пробелы покрыты воспроизводимыми сценариями.

### Шаг 2 — Выделить общие операции перехода и финализации (high)

**Цель** — создать однонаправленную зависимость от owner transition service и сохранить действующий порядок side effects.

**Файлы**

- `service/RunStepService.java`, новый `service/OwnedStepTransitions.java`, `service/AiNodeRetry.java`.
- `RunNodeTransitionTxService.java`, `support/RevisitWorkspaceService.java`, `support/RunFlowSnapshot.java` (контракты existing operations).
- `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerNodeExecutionConfiguration.java`.
- `OwnedRunStepServiceTest`, `OwnedRunCreationPostgresTest`, `RunStartFailurePostgresTest`, `PerAttemptReworkTransitionIntegrationTest`.

**Детали реализации**

1. Перенести `completeOwnedNode`, `completeOwnedRevisit`, `finishOwnedFailure` и проверку current RUNNING fence в общий bean. Использовать точное равенство `RunWork` с результатом owner queue (включая worker/incarnation/resourceVersion/nodeId/attemptId). Координатор использует тот же guard для queued work. Сохранить admission checks в первоначальных местах и не добавлять дополнительных чтений БД к каждому шагу.
2. Оставить валидированный обычный route и `RevisitDecision` входами общих операций. Revisit сохраняет ACP stop → актуальный fence → проверка target AI/Command → подготовка workspace → existing `completeOwnedRevisit` transaction. При retry делегировать действующему `AiNodeRetry` выбор политики, проверку retryable errors и расчёт количества последовательных ошибок с исключением capacity requeue. Общий сервис координирует ACP stop, восстановление checkpoint конкретной попытки через `RevisitWorkspaceService`, admission check и `queueOwnedRetry`.
3. `finishOwnedFailure` сохраняет все error codes, original failure details, audit event type, exhausted retry audit и особые случаи остановки или восстановления. Не переносить внешний IO в `RunNodeTransitionTxService`. Сохранить все `REQUIRES_NEW` / `MANDATORY` границы, включая external callback и terminal callers.
4. Зарегистрировать bean в `WorkerNodeExecutionConfiguration`. На этом промежуточном срезе методы могут делегировать в новый сервис через прежние сигнатуры, чтобы отдельно проверить перенос поведения. После миграции AI удалить такие переходные методы. Перевести PostgreSQL тесты прямого вызова финализации на bean-владелец операции.

**Зависит от** — шага 1 и записанного baseline P3.

**Проверка** — `OwnedRunStepServiceTest`, `OwnedRunCreationPostgresTest`, `RunStartFailurePostgresTest`, `PerAttemptCheckpointIntegrationTest`, `PerAttemptReworkTransitionIntegrationTest`, `RevisitWorkspaceServiceTest`. Сверить failure/route/retry audit, checkpoint и resource versions, отказ stale fence и отсутствие транзакции во время Git/ACP. Проверить, что `OwnedStepTransitions` содержит только общие guard/finalization operations и делегирует retry policy, checkpoint и транзакционные записи существующим владельцам. Architecture/role gates проходят.

### Шаг 3 — Типизированный результат и самостоятельный AI executor (high)

**Цель** — удалить обратные вызовы AI → `RunStepService`, типизировать исход AI-шага без переноса его repair lifecycle.

**Файлы**

- Новый `result/StepResult.java`, внутренний `OwnedNodeStep` и при необходимости небольшой `NodeStepExecutor` в execution artifact.
- `service/{AiNodeExecutionService,OwnedStepTransitions,RunStepService,OwnedAcpAttemptStart,OwnedAcpClarification}.java`.
- `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerOwnedDispatchConfiguration.java`, `WorkerNodeExecutionConfiguration.java`.
- Новый `StepResultTest`, `AiNodeExecutionServiceTest`, `AiRetryContinuationTest`, `AiClarificationRestartIntegrationTest`, `DebugContinuationSessionTest`, `OwnedRunStepServiceTest`, `OwnedRunCreationPostgresTest`.

**Детали реализации**

1. Ввести `StepResult` согласно матрице. Изменить общие операции на возврат подтверждённого `ROUTED` / `REVISITED` / `RETRY_QUEUED` / `FAILURE_RECORDED` либо `NO_CONFIRMED_ADVANCE`. Создать один явный mapping к dispatcher `Outcome` на стороне координатора. Добавить исчерпывающий параметризованный `StepResultTest` для всех сочетаний enum и тесты mapping, включая две границы `FAILURE_RECORDED`. Существующие transaction methods продолжают возвращать свои текущие значения.
2. Изменить `executeOwned` и `continueOwned`; удалить параметры `RunStepService steps`, `Runnable pauseTick` из всех AI методов. Вынести зависимости на действующие starter beans в AI executor. Сохранить `prepareOwnedTurn` для имеющихся прямых потребителей. После миграции wiring и тестов вызов основного coordinator entry point принимает только `RunWork`.
3. Промежуточные стадии `executeOwnedTurn`, `planOwnedRepair`, `failOwnedRepair` используют общий service для exact fence и финализации. Работать с подтверждённым `StartedTurn.work()` после commit, с теми же run/attempt/turn IDs на followup. Сохранить thread/task scope, checkpoints, timeout, token usage offsets, `recordOwnedTurnFinished` и порядок model-unavailable reporting.
4. В `completeOwnedTurn` сначала валидировать summary/outputs/route/loop limit существующим кодом, затем вызвать общий transition в той же области обработки `NodeFailureException`. При repair success audit только после подтверждённого результата. Отказ transition завершает текущий вызов с `NO_CONFIRMED_ADVANCE` и без повторного prompt.
5. AI clarification открывает Gate с текущей проверкой summary, turn и session, затем непосредственно вызывает `AcpProcessLifecyclePort.stop`. `WAITING_FOR_GATE` возвращает после успешной остановки. Сохранить текущие exception paths, включая случай отказа stop после уже committed Gate, при котором исходный queued fence больше не актуален. Проверить, что возвращаемый `NO_CONFIRMED_ADVANCE` / `UNCHANGED` сохраняет фактически открытый Gate и не порождает новый запуск. Ответ загружает прежнюю сессию и продолжает существующую попытку.
6. Не расширять обработку `RuntimeException`, `PromptFailure`, `AcpRuntimeException` и capacity exceptions: pre-commit capacity остаётся `CAPACITY_UNAVAILABLE`, failure на repair continuation committed attempt сохраняет исходную ошибку, а lost ownership возвращает существующую семантику без нового перехода.
7. Удалить бывшие callback methods из `RunStepService`, заменить mocks step service на новый owner contract и удержать проверки количества prompts, audit, commit order и возврата результата. Добавить architecture guard для отсутствия зависимости AI и общего service от coordinator, а также зависимости `OwnedStepTransitions` от конкретных executor beans, включая method signatures и nested classes.

**Зависит от** — шага 2.

**Проверка** — `StepResultTest`, suites AI/repair/clarification и `OwnedRunCreationPostgresTest` (включая lost commit reply, self-rework, auto-retry, prompt/Stop). `OwnedRunStepServiceTest` для capacity, invalid NodeKind и отсутствия подтверждённого продвижения. `RuntimeArchitectureTest`, Worker/Standalone context tests. Ни одной ссылки из AI production code на `RunStepService` или callback координатора.

### Шаг 4 — Замкнуть Command step на существующем executor (medium)

**Цель** — собрать lifecycle Command в одной точке и использовать общие операции completion/revisit/failure.

**Файлы**

- `service/{OwnedCommandNodeExecutionService,RunStepService,OwnedStepTransitions}.java`, `NodeExecutionTxService.java`, `support/CheckpointService.java`.
- `CommandNodeExecutionServiceTest`, `OwnedRunCreationPostgresTest`, `RunStartFailurePostgresTest`, `PerAttemptReworkIntegrationTest`, `PerAttemptReworkTransitionIntegrationTest`, `OwnedRunStopPostgresTest`.

**Детали реализации**

1. Перенести существующую последовательность из `processOwnedCommand` и `completeOwnedCommand` во вход `execute(OwnedNodeStep)` сервиса Command. Сохранить `invokeOwned` как внутренний уровень для уже committed attempt и текущих прямых тестовых потребителей. Использовать общий typed result.
2. Сохранить порядок `requireInitialReady → подтверждённый ACP stop → QUEUED fence/admission → pre-attempt checkpoint → commitOwnedAttempt → чтение текущих Run/attempt → invokeOwned`. В самом `invokeOwned` сохранить повторный ACP stop, fence и exact active attempt checks: его контракт применяется и к уже зафиксированному запуску Command. Shell и Git IO выполняются вне DB-транзакции.
3. После `CommandOutput` сохранить `resolveOwnedRevisit`, handler/loop validation, вызов общей финализации и специальные коды ошибок. `Optional.empty()` от `invokeOwned` или commit становится `NO_CONFIRMED_ADVANCE`. Ошибка до начала попытки остаётся на существующей стадии обработки, а после commit обрабатывается для active fence. ACP completion failure и `RunCancelledException` сохраняют действующие пути.
4. Удалить из coordinator Command-specific preparation, result handling и зависимости, которые после переноса ему больше не нужны. Сохранить workspace paths, artifact carry-forward, command template/working directory и timeout/exit code.

**Зависит от** — шага 3.

**Проверка** — Command / smoke / PostgreSQL suites выше; проверить exact attempt перед shell, output/route, on_rework, keep_changes, shared session и implicit failure, stale fence, Stop в подготовке и во время shell. Смешанный `AI → AI → Command → AI` сохраняет прежнюю границу ACP process и checkpoint и не создаёт лишний тик.

### Шаг 5 — Typed Gate/Terminal результаты и окончательный coordinator (medium)

**Цель** — завершить миграцию результатов на `StepResult`, убрать mutable pause state и сузить ответственность `RunStepService`.

**Файлы**

- `service/{RunStepService,OwnedHumanGateOpening,OwnedGateInputApplier,OwnedGateApprovalApplier,RunTerminalService,OwnedStepTransitions}.java`.
- `../externalgate/service/{ExternalGateRunPreparation,ExternalGateOpenTxService}.java` в execution artifact. При необходимости небольшой Gate step coordinator рядом с существующим Gate opening; вне-транзакционную часть terminal оставить компактной или извлечь только при ясном уменьшении зависимостей.
- `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/{WorkerOwnedDispatchConfiguration,WorkerNodeExecutionConfiguration,WorkerHumanGateOpeningConfiguration}.java` и другие действующие imports только при необходимости.
- `OwnedHumanGateOpeningTest`, `OwnedRunStepServiceTest`, `RuntimeGateDecisionServiceTest`, `GateReviewFinalizationTest`, `OwnedExternalGateCallbackPostgresTest`, `OwnedExternalGatePollingTest`, `OwnedRunDispatcherTest`, `OwnedRunCreationPostgresTest`, `OwnedRunStopPostgresTest`.

**Детали реализации**

1. Human Gate сохраняет приоритет pending input/approval/rework command перед новым стартом. Различать отсутствие pending command и присутствующую команду с отказом применения. Последняя даёт `NO_CONFIRMED_ADVANCE` и не допускает создания ещё одной попытки. Gate opening возвращает `WAITING_FOR_GATE` или `ROUTED` (auto-skip). Сохранить вычисление `shouldSkipGate` до открытия и соответствующую границу тика при ошибках, включая ValidationException и ACP stop failure. Gate review и takeover сохраняют существующие use cases и транзакции.
2. External Gate сохраняет commit active attempt перед остановкой ACP и подготовкой, admission/fence callback и `ExternalGateOpenTxService` как owner записи. Подтверждённое открытие и подтверждённый failure завершают тик. Сохранить отдельные dispatch stages для external callback/poll и publish.
3. Terminal сохраняет `requireInitialReady`, ACP stop и `RunTerminalService.completeOwnedTerminalNode`, внутри которой terminal attempt start и queue publication либо terminal failure фиксируются одной транзакцией. Возвращать `TERMINAL_HANDLED` только после её подтверждения. `COMPLETED` Run появляется по действующему publish/merge lifecycle.
4. Свести coordinator к загрузке Run/Flow, проверке queued fence и версии, распознаванию clarification continuation, capacity guard, выбору offered attempt, dispatch по NodeKind и единственному mapping `StepResult → Outcome`. Убрать `boolean[]`, `Runnable pauseTick`, `outcome(boolean, boolean)`, неиспользуемые helpers и временные методы. `canContinueOwnedTick` сохраняет проверку `QUEUED`, resource version и отсутствия queued clarification gate. Избегать повторных запросов Run/Flow и повторного чтения attempt metadata сверх существующего поведения без конкретной причины.
5. Зафиксировать фактические границы зависимостей в `RuntimeArchitectureTest` и существующем `ArchitectureTest`. Проверить запрет зависимости executor/transition → `RunStepService`, запрет зависимости `OwnedStepTransitions` от конкретных AI/Command/Gate/Terminal executors, сохранение owner-only beans в Worker/Standalone и существующие module graph правила P1. Временно внесённые запрещённые зависимости (executor → coordinator и common transition → executor) должны быть отклонены новыми проверками, после чего восстановить код и повторить положительную проверку.
6. Обновить [Run Lifecycle design](../../../spec/execution/run_lifecycle/design.md) (в том числе ссылку на retry service) и [Control Plane / Execution Plane](../../../spec/architecture/control-plane-execution-plane.md). Не изменять наблюдаемый product contract. В журнале сравнить обязанности/зависимости coordinator до/после и пояснить остающиеся вызовы.

**Зависит от** — шага 4.

**Проверка** — все указанные Gate/Terminal/dispatcher suites, PostgreSQL terminal rollback/retry, fast Gate answer, skip policies, queued decisions, external gate failure/publish stages. Одинаковые Outcome относительно матрицы шага 1. Owner context tests, архитектурные проверки и `verifyBackendModuleGraph` проходят.

### Шаг 6 — Итоговая приёмка и передача в P3 (high)

**Цель** — подтвердить эквивалентность execution lifecycle, сохранение production composition и готовность сравнения нагрузки на одной финальной ревизии.

**Файлы и средства проверки**

- `.gitverse/workflows/ci.yml`, `deploy/tests/verify-backend-jars.py`, `deploy/tests/verify-backend-images.sh`, `deploy/k8s/README.md`.
- `docs/releases/backend-module-release-acceptance.md`, `docs/releases/worker-execution-v2-kubernetes-baseline.md`, журналы приёмки P0/P1 и [матрица тика](../2026-12-16-run-tick-lifecycle/plan.md#матрица-kubernetes).
- Existing `testing/e2e/scripts/run-local.sh`, `testing/e2e/tests` и targeted backend suites предыдущих шагов.

**Детали реализации**

1. Для каждого промежуточного среза с Java 21 выполнить из `backend/`:

   ```sh
   ./gradlew compileJava testClasses :verifyBackendModuleGraph
   ./gradlew :standalone:test --tests '*ArchitectureTest'
   ./gradlew :modules:orchestration:execution:test --tests '*OwnedRunDispatcherTest'
   ```

   Добавлять соответствующие проверки из шагов 1–5. При изменении wiring запускать `:worker:test --tests '*WorkerModuleContextTest'`, а также `:standalone:test --tests '*WorkerRuntimeCompositionTest' --tests '*StandaloneCompositionContractTest'`. Использовать `:standalone:e2eClasses` при изменении Java signatures.

2. На immutable candidate SHA выполнить полную свежую проверку из `backend/` с Java 21 и Docker:

   ```sh
   ./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest --rerun-tasks --continue
   ./gradlew :control-plane:bootJar :worker:bootJar :standalone:bootJar
   ```

   Сверить JUnit XML с P1 и новыми coverage cases. Использовать существующие настройки role inventory и legacy packaged API fixture P0 из журнала приёмки P1, чтобы actor-aware receipt process/compatibility tests выполнились. Проверить production JARs на SHA candidate, роль Worker и Standalone (единственный новый common transition bean, точный состав заявленных imports, отсутствие его в Control Plane), role classpaths и images существующими verifiers. Проверить actual packaged Standalone и split smoke по действующему процессу.
3. Из корня репозитория запустить полный `testing/e2e/scripts/run-local.sh` на изолированном H2 стенде. Проверить в том числе AI clarification, Gate Input/Approval/rework/multireview/takeover, external Gate callback и Jenkins, Run cancel/artefacts, debug continuation и webhook/analytics. Из `testing/e2e/` выполнить `npm run typecheck`. Сверить 109 базовых сценариев и новые сценарии при наличии. При сбое разобрать API response, backend.log и test data по AGENTS.md.
4. Выполнить целевые Linux/native сценарии на candidate с действующим `hgsdlc-process-supervisor` по CI: prompt only after committed attempt, STOPPING при занятом пуле, дерево ACP/shell, отсутствие запуска перед подтверждением stop, stale generation и restart recovery. Как минимум `OwnedLinuxSupervisorStopPostgresTest` и native cases `OwnedRunCreationPostgresTest` должны быть фактически исполнены там, где предоставлены соответствующие fixture/settings. Отметить результат каждой группы и OS/credential-bound skips; macOS запуск сам по себе этих сценариев не покрывает.
5. На изолированном packaged split стенде проверить сценарии ниже с PostgreSQL и deterministic ACP/shell fixtures. Использовать действующий двухворкерный стенд, если доступен, либо disposable split с зафиксированной сопоставимой конфигурацией. Итоговая полная Kubernetes 2×2 и сравнительная нагрузочная приёмка относятся к P3. На P2 обязательны функциональные проверки процессов, fence и восстановления; открытые native/split failures требуют разбора до принятия P2.
6. На том же изолированном split стенде провести обязательную двустороннюю проверку обновления и отката Worker, а также три process crash scenarios по матрице ниже. Сохранить артефакты фактических исходной и candidate ревизий, версии, команды запуска и замены, результаты независимых проверок БД и подтверждения выхода процессов. Проверка совместимости требует запуска реальных сборок обеих версий.
7. Выполнить независимую проверку итогового diff относительно фактической исходной ревизии и сверить границы `OwnedStepTransitions`. Убедиться в эквивалентности транзакционных аннотаций, реальных proxy boundaries, порядка IO/commit, fencing, durable states и аудита. Зафиксировать accepted SHA, тесты, объяснённые skips, ограничения и сведения для повторного нагрузочного прогона P3. Ссылку в общей дорожной карте и итоговый статус обновить после приёмки.

**Зависит от** — шагов 1–5.

**Проверка** — полный backend и PostgreSQL migrations, изолированный E2E, production JAR/image/role smoke, целевые native/split сценарии и архитектурное ревью выполнены на одной candidate revision. Подтверждены фактические upgrade/rollback Worker и все три контролируемых аварийных окна. Нагрузка P3 имеет проверенную исходную ревизию и итоговую ревизию P2 для сопоставления.

### Функциональная матрица итоговой проверки

Во всех конкурентных сценариях применять управляемые test barriers и сверять `run_id`, `worker_id`, `incarnation_id`, resource version, attempt/turn ID, audit order, checkpoint, состояние процессов и результат API/БД. Для непрерывности тика использовать task ID, для непрерывности ACP — launch ID/session ID.

| Сценарий | Проверяемый инвариант |
| --- | --- |
| AI → AI → Command → AI → Gate | Один task до ожидания; ACP соседних AI сохраняется по текущей политике, затем подтверждённо закрывается до shell checkpoint; после Gate ответ начинает новый task. |
| AI без capacity и capacity loss на repair | До commit нет лишней попытки/prompt, ожидающий Run уступает место, после освобождения слота выполняется один запуск. Committed repair failure сохраняет исходный failure согласно текущим правилам. |
| Invalid output → repair → route/revisit; отказ финализации | Та же attempt/session, растущий turn, правильные token usage/audit, success audit только после подтверждённой операции. При stale fence никаких дублированных prompt/commit. |
| Clarification → быстрый ответ / restart / lost commit reply | Исходная attempt и сохранённая session, корректное время без периода ожидания, ровно одна claim/prompt на версию. Старая process task завершена перед новым тиком. |
| Межпопыточный retry, exhausted retry, self/cross revisit | Выбран правильный checkpoint и attempt, сохраняются currentLine/excluded attempts, keep_changes и session_policy. Ошибки сохраняют коды, audit и failure terminal route. |
| Human Input/Approval (skip, pending, rework), External Gate | Правильное решение, действующий `Outcome`, одна попытка/команда/операция; callback, review receipt, ожидание и reprioritization не дублируются. |
| Terminal success/failure и rollback/retry | Terminal attempt и публикация фиксируются атомарно; повтор после rollback создаёт один результат. Failure terminal не запускает публикацию. |
| Stop или смена incarnation во время prompt/shell/retry/revisit/finish | Проигравший fence не фиксирует итог. Не происходит нового физического запуска после прекращения допуска. Закрытие процессов и финализация Stop выполняются существующим control path. |
| Перезапуск Worker с RUNNING, QUEUED или сохранённым Gate | Прежний writer не допускается, RECOVER для CRASHED сохраняет checkpoint, queued и waiting states продолжают действующий lifecycle с тем же owner workspace. |

#### Обновление и откат Worker между версиями

Использовать два реальных production Worker JAR/образа с точными исходным SHA P1 (либо принятой исправленной исходной ревизией) и candidate SHA P2. Зафиксировать версию Control Plane, одну disposable PostgreSQL, прежний workspace и стабильный `worker_id`. Для каждого направления подготовить отдельные Run в `WAITING_GATE` для AI clarification и Human Gate первой версией. Штатно завершить первую версию с подтверждением выхода писателей, заменить её сборкой второй версии на том же workspace и дождаться `READY` с новым incarnation. Продолжить Run штатным ответом через API. Приёмка включает 4 случая (2 состояния × 2 направления):

| Сценарий | Проверяемый инвариант |
| --- | --- |
| P1 → P2, AI clarification и Human Gate | P2 читает исходное состояние P1, сохраняет owner/workspace, Gate ID, существующую attempt и checkpoint при наличии. AI продолжает сохранённую session следующим turn, Human Gate применяет решение один раз и Run достигает ожидаемого итога. |
| P2 → P1, AI clarification и Human Gate | После отката P1 читает состояние, записанное P2, и выполняет те же операции с теми же гарантиями. Для обеих версий проверить отказ stale fence старого incarnation, отсутствие повторного открытия Gate и дублированных audit/transition effects. |

#### Аварийное завершение Worker на границах финализации

В каждом случае использовать отдельный Run на P2 Worker с production classes candidate SHA, deterministic ACP fixture и изолированной PostgreSQL. Достигнуть указанной точки через воспроизводимый test barrier, подтвердить состояние независимым чтением БД и принудительно завершить процесс Worker (`SIGKILL` / эквивалент). Для синхронизации использовать внешнюю fixture, breakpoint в отдельной disposable JVM или probe из test source set. Production hooks не требуются. Сохранить доказательство фактического завершения Worker и выхода писателей. Новое поколение запускается с тем же `worker_id` и workspace через действующий механизм подтверждения предыдущего поколения. При неподтверждённом выходе оно остаётся в `STARTING`.

| Точка принудительной остановки | Состояние до и после замены Worker |
| --- | --- |
| После физического запуска ACP и начала prompt подтверждённой attempt, до фиксации результата | До остановки имеется одна RUNNING attempt, выполнен фактический prompt, результат перехода не зафиксирован. После startup reconciliation Run/attempt становятся `CRASHED` (`RUNTIME_CRASHED`). До явного Recover prompt не повторяется. Recover возобновляет выполнение с точного checkpoint по существующим правилам. |
| После фактического восстановления checkpoint, до commit `queueOwnedRetry` | Workspace уже восстановлен, прежняя attempt остаётся RUNNING, retry transition и его audit отсутствуют. После startup reconciliation Run/attempt становятся `CRASHED`, автоматическая повторная попытка отсутствует. Явный Recover использует тот же checkpoint и допускает одну новую попытку. |
| После подтверждённого commit `completeOwnedNode`, до возврата `StepResult` | Независимое чтение видит SUCCEEDED source attempt, новую resource version, зафиксированный route/audit и Run в QUEUED на следующей ноде. Новый Worker продолжает с сохранённой следующей ноды. Source prompt, attempt, transition и соответствующий audit не дублируются. Устаревший fence отклоняется. |

Все три окна проверяются реальным аварийным завершением процесса на достигнутой точке. Для каждой точки сверить состояние Run, attempt, audit, checkpoint, число физических запусков и результат дальнейшего выполнения. В журнале отдельно указать способ синхронизации, факт commit/отсутствие commit и условие допуска нового incarnation.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
| --- | --- | --- | --- |
| Вынесенная финализация AI меняет repair eligibility или порядок auditable success | High | High | Завершать переход внутри существующего AI try/catch; отдельные pre/post-commit characterization cases. |
| `PAUSED` вычисляется по текущему Run status и быстрый ответ помещает продолжение в прежний task | High | High | Явный `TickBoundary` для результата, сохранение mapping, fast-answer и process-scope tests. |
| Fencing теряет active attempt или incarnation при переносе общего guard | Medium | High | Exact `RunWork` для read guard и прежний `lockForTransition` при записи, конкурентный stale/Stop/restart test. |
| Spring self-invocation или новая граница удерживает DB-транзакцию во время ACP/Git/shell | Medium | High | Явно зарегистрированный application bean, `NEVER` outer scope, сохранить отдельные `REQUIRES_NEW` / `MANDATORY` transaction beans и проверить фактическую транзакцию на портах. |
| `OwnedStepTransitions` аккумулирует детали различных executors | Medium | High | Ограниченный набор общих операций, делегирование policy/checkpoint/transaction существующим владельцам, architecture guard и итоговый review обязанностей. |
| `NO_CONFIRMED_ADVANCE` ошибочно интерпретируется как гарантия отсутствия изменений в БД | Medium | High | Документация enum, полный тест допустимых пар и mapping, тест committed Gate с неподтверждённым ACP stop, failed lock/commit-response reconciliation. |
| Command переносит или удаляет ACP stop, checkpoint либо error catch | Medium | High | Сохранить текущий порядок обоих stop checks и commit; shell/AI/Stop/failure tests на реальном fence. |
| Возникает новая универсальная иерархия исполнителей с лишним контекстом, чтениями и зависимостями | Medium | Medium | Минимальный внутренний contract, explicit kind switch, целевые типы и повтор прежнего профиля нагрузки в P3. |
| Изменение retry трактует REQ-005 как новую бизнес-функцию Command | Medium | High | Зафиксировать фактическое AI-only поведение и сохранить существующую политику до отдельного продуктового решения. |
| Сохранённое состояние Gate несовместимо между P1 и P2 | Medium | High | Обновление и откат реального Worker с одной БД и прежним workspace в обоих состояниях ожидания. |
| Авария между IO, commit и возвратом результата меняет recovery или повторно запускает исполнение | Medium | High | Три обязательных process crash scenarios на управляемых точках с независимой проверкой durable state и fencing. |

## Критические точки

- P3 baseline снимается на принятой исходной ревизии до изменения ядра P2. При предварительных исправлениях production-кода замеры привязываются к принятому исправленному SHA. Все последующие измерения привязываются к immutable SHA.
- Шаг 2 должен пройти PostgreSQL проверки переходов и rollback до изменения AI result contract.
- Шаг 3 должен сохранить exact start/claim work, обработку repair, stop-on-clarification и audit после подтверждённой финализации. Внутренние callbacks координатора удаляются в этом срезе.
- Шаги 4–5 сохраняют stop-before-checkpoint, committed attempt перед физическим исполнением и атомарность Terminal. Матрица `StepResult → Outcome` проверяется до финальной регрессии.
- P2 принимается после функциональной проверки новой координации, production roles, двустороннего upgrade/rollback и трёх аварийных окон. Сравнение нагрузки и финальная полная кластерная acceptance завершаются в P3.

## Итоговые критерии готовности

- [x] Исходный профиль нагрузки P3, исторический P1 SHA, фактический baseline SHA (с предварительными исправлениями при наличии), команды и результаты зафиксированы до первого production commit P2.
- [x] `RunStepService` отвечает за queued step dispatch и mapping результата. AI executor и общая финализация не ссылаются на coordinator по Java dependencies, signatures или callbacks. Архитектурная проверка и отрицательный контроль подтверждают это.
- [x] AI, Command, Human/External Gate и Terminal возвращают типизированный record `StepResult`. Все допустимые и недопустимые комбинации двух enum и mapping проверены. `NO_CONFIRMED_ADVANCE` при уже committed state покрыт тестом. Нет mutable pause callback, `boolean[]` и разрозненных mapping в dispatcher `Outcome`.
- [x] Completion, failure, retry и revisit используют один общий owner service и существующие authoritative transactions. `OwnedStepTransitions` ограничен общими guard/finalization operations, policy/checkpoint/transaction и специализированное исполнение остаются у действующих владельцев. Сохранены точные fences, attempt/turn IDs и admission checks. Архитектурная проверка отклоняет зависимость общего сервиса от конкретного executor.
- [x] Сохраняются ACP lifecycle, repair/clarification, route/loop validation, checkpoints, retry policies, failure codes, audit/usage, Gate decision и Terminal publication, в том числе для состояния, созданного до P2.
- [x] Тик продолжает готовые узлы с прежней семантикой `Outcome`, Gate boundaries, backpressure, Stop, recovery и отсутствия дублированных физических запусков. Матрица подтверждена сценариями.
- [x] Реальные Worker upgrade P1 → P2 и rollback P2 → P1 подтверждены для сохранённых AI clarification и Human Gate (4/4 случая) на одной БД и прежнем workspace с новым incarnation.
- [x] Все три принудительных завершения Worker на границах ACP/результата, checkpoint/retry commit и commit/возврата `StepResult` выполнены с проверкой БД, процессов, checkpoint и дальнейшего исполнения по действующему recovery/fencing.
- [x] Сохранились Gradle module boundaries, production roles, схема БД, REST/JSON, RBAC и P0 command receipt guarantees.
- [x] Целевые backend/architecture/native/split scenarios, `./gradlew test`, отдельные PostgreSQL migrations, packaged checks, изолированный E2E и E2E typecheck прошли; новых необъяснённых warnings/skips/failures нет.
- [x] Журнал и техническая спецификация актуальны, принятое SHA и результаты зафиксированы, P3 может повторить исходный профиль и сравнить результаты на принятой P2 revision.

Все критерии подтверждены на принятом candidate SHA `ce9b16a466e732388569e8525044fbc79607cf60`. [Журнал приёмки P2](execution-journal.md) и [исходный профиль P3](baseline.md) фиксируют результаты. Следующий этап — сравнительный нагрузочный профиль и кластерная приёмка P3.
