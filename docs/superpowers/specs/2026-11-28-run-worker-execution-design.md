# Исполнение Run на закреплённом worker

Проект от 28 ноября 2026. Исследован код на `8c63d0349703325a1c5160e1beeb89ec57939f0c`. Основной код и миграции не изменяются. Ниже явно разделены наблюдаемое поведение и предлагаемый контракт.

## 1. Главные решения

1. Владелец Run — постоянный `worker_id`, например `dc1/hgsdlc/0` или `dc2/hgsdlc/0`. Ordinal без ЦОД и имени StatefulSet недостаточен. API-pod не становится исполнителем принятого запроса.
2. Общая БД хранит решения и ожидающую работу. Только владелец меняет PVC, запускает ACP, shell и публикацию. Таймер и немедленное пробуждение вызывают один dispatcher. Потеря пробуждения влияет только на задержку.
3. Один локальный слот Run охватывает поставленное в executor задание, исполнение и очистку. Возврат Java-потока не означает освобождение Run или ACP-ёмкости. При оставшемся процессе Run остаётся заблокированным для нового тика.
4. Короткие транзакции защищают принятие решения и фиксацию результата. Git, ACP, shell и файловые операции выполняются вне транзакций. Поздний результат никогда не перезаписывает `STOPPING`.
5. Для длительных действий нужен сохранённый intent с неизменными входами. Существующие receipts и `GateFinalizationIntent` — основа; повтор HTTP возвращает ссылку на ту же операцию и не вызывает подготовку.
6. ACP-процесс принадлежит непрерывному участку AI-нод. ACP-сессия принадлежит попытке или Run. Это разные времена жизни. Уточнение продолжает прежнюю попытку; rework создаёт новую попытку.
7. `RUNNING` после рестарта становится `CRASHED`. Уже сохранённые `CREATED`, `QUEUED`, `WAITING_GATE` сохраняют смысл. `STOPPING` доводится до физической остановки и только затем до `CANCELLED`.
8. Однократность решения в БД достижима. Для произвольного внешнего эффекта без ключа дедупликации или способа сверки исход может остаться неизвестным. Его нельзя скрывать автоматическим повтором.

Эта конфигурация не требует конкуренции шести worker за общую очередь Run, распределённого семафора ACP или автоматического переназначения владельца. При потере worker его Run ждут восстановления того же worker и PVC. Отказ ЦОД и недоступность общего первичного узла БД — отдельные условия доступности.

## 2. Что сейчас делает код

Ссылки C01–C19 приведены в конце документа. Утверждения о потенциальных гонках получены из порядка вызовов и границ блокировок; это не утверждение, что все гонки воспроизведены на шести pod.

| Путь | Текущее поведение | Следствие для целевой конфигурации |
|---|---|---|
| Создание | `prepareRun` пишет user files на локальный диск API-pod **до** сохранения Run. Run и repository bindings сохраняются с `CREATED`. Facade вызывает локальный `dispatchStartRun` после commit [C01]. | Даже первоначальные вложения нужно передавать владельцу через долговечное хранилище. Одного `worker_id` в Run мало. |
| Старт | `prepareStartLocked` под JVM-lock вызывает `markRunStarted`, затем checkout/bootstrap/readiness. Переход `CREATED → RUNNING` уже закоммичен перед checkout [C02]. | Подготовка и время исполнения смешаны; Stop на том же pod ждёт длинный lock. |
| Очередь | `AcpCapacityScheduler` читает общую очередь по `acp_capacity`/`executor_capacity`, без владельца. `markRunResumed` блокирует строку Run и сверяет epoch/version/node, затем коммитит `RUNNING` **до** ACP [C03]. | DB-проверка уже защищает конкретное устаревшее задание, но не закрепляет PVC и процесс за worker. |
| Локальные тики | `RunWorkflowLockService` — `ConcurrentHashMap` с `ReentrantLock`; `DebugWorkerEpochService` считает ожидающие/работающие задания только в JVM. Это прямо указано в комментарии класса [C04]. | Другой API-pod не знает, что старый тик ещё работает или завершает процесс. |
| Попытка AI | `createNodeExecution` сразу создаёт `RUNNING` и `started_at`. `executeNodeTurn` объединяет spawn, session/new/load и prompt. `assignAgentSessionAndModel` вызывается **после ответа prompt** [C05]. | При падении во время prompt ACP ID может ещё отсутствовать в БД. Нужен отдельный этап открытия сессии до отправки. |
| ACP-процесс | Manager хранит процесс по `runId`, повторно использует его между нодами. После prompt статус `IDLE`; на Gate процесс может жить до idle timeout. Изменение MCP fingerprint пересоздаёт процесс [C06]. | Это процесс Run, а не процесс ACP-хода. Выход тика сам по себе его не закрывает. |
| AI Clarification | В `GateKind` только `HUMAN_INPUT`, `HUMAN_APPROVAL`. AI execution обрабатывает маршруты summary; отдельного durable pause на той же AI-попытке нет [C05, C07]. | Сценарий ИИ2 требует нового runtime-контракта. Надпись `requestClarification` в AuditTab его не реализует. |
| Завершение AI | Есть completion barrier: учитываются дочерние работы и финальный ответ родителя. `ACP_COMPLETION_STOP_UNCONFIRMED` запрещает повтор и повторное использование workspace в JVM [C08]. | Это нужно сохранить и распространить на рестарт. `end_turn` одного родителя недостаточно. |
| Обычный Gate | На каждый вход `openGate` создаёт новый UUID, привязывает его к новой node execution и ставит Run в `WAITING_GATE`. Gate/Run/attempt имеют `@Version` [C07]. | Идентичность экземпляра Gate уже есть; новый `gate_generation` не требуется. |
| Approve/rework approval | REST использует явный UUID-ключ. Короткая receipt-TX берёт Gate `FOR UPDATE`, сохраняет frozen intent и повышает версию. После commit API-pod делает Git/revisit, затем отдельная TX закрывает Gate, меняет Run на `QUEUED`, завершает receipt и пишет audit [C09]. | Два **разных** решения обычно отсекаются до мутации файлов. Но I/O выполняет не владелец. |
| Повтор pending rework | Тот же receipt может вернуть существующий intent; `executeReserved` снова начинает его исполнение. Сериализация внешних эффектов — только JVM-lock [C09]. | Точный повтор через другой pod может одновременно выполнить тот же Git/revisit. Финальная версия БД не откатывает уже сделанные файлы. |
| Другие Gate-пути | Legacy/direct service overloads и rework у HUMAN_INPUT могут идти без durable reservation. `prepareRevisit` меняет workspace **до** `commitGateReworkTransition` [C09, C10]. | Нельзя считать все входы защищёнными только потому, что approval REST уже использует receipt. |
| HUMAN_INPUT | Под JVM-lock сервис валидирует версию, затем `applyAndValidateHumanInputSubmission` пишет файлы и версии артефактов; только после этого отдельная TX принимает Gate и ставит следующий узел в `QUEUED` [C11]. HTTP-заголовок клиента здесь не подключён ни к `@Idempotent`, ни к явному receipt. | Два API-pod могут изменить файлы до того, как один проиграет DB-конфликт. Принятые метаданные и фактический файл могут расходиться. |
| Review | Start-review блокирует Gate и создаёт один cycle. Verdict блокирует Gate → cycle → slot, проверяет **общую** cycle version; каждый verdict повышает её. Два голоса по одной версии, даже разных ролей, дают один успех и один конфликт [C12]. | Уже выбран строгий контракт с явным повторным подтверждением после refresh. Его можно оставить. |
| Обсуждение | Comment/reply — независимые INSERT, receipt в той же TX, Gate `FOR SHARE`. Они не меняют Gate version и не захватывают reviewer slot. Finalization с `FOR UPDATE` ждёт их; после intent новые сообщения запрещены [C13]. | Разные сообщения не теряются, точный повтор не дублируется. Но версия решения не отражает появление нового сообщения. |
| Rework-контекст | UI собирает текст выбранных CODE-веток и причин reviewer, отправляет `review_comments_included=true`. Сервер сохраняет этот текст как есть. Legacy-ветка добавляет все доступные комментарии/ответы. При file comments сервер может корректировать `keep_changes` на этапе finalization [C14]. | В выбранный клиентом текст не попадёт ещё не загруженный ответ. Проверки `expected_gate_version` для обнаружения этого недостаточно. |
| Stop | Под JVM-lock TX сразу ставит `CANCELLED`, закрывает Gate и попытки, затем вызывается `stop(runId)` локального Manager [C15]. Shell executor опрашивает БД на `CANCELLED`. | UI может показать остановленный Run раньше остановки ACP. Другой pod не содержит нужного ProcessHandle; удалённый ACP prompt может продолжаться до ответа/ошибки/тайм-аута. `STOPPING` отсутствует. |
| Рестарт | Recovery читает **все** активные Run, а не свои. Обычный незапущенный `CREATED`/`RUNNING` без попыток становится start-crashed; работающий `RUNNING` — crashed; QUEUED/WAITING_GATE напрямую не портятся. Есть исключения для benchmark/debug [C16]. | Перезапуск одного pod может объявить crashed Run другого. Существующий restart-контракт CREATED не подходит. |
| Сироты | Startup ищет записанные `ACTIVE/IDLE + pid`; сравнивает start time и command. Sweep обходит tracked map в JVM. Marker `process.json` появляется после initialize. Нет worker/boot/tick identity [C06, C16]. | Невидим процесс, погибший для JVM до записи PID. PID другого pod не является локальной идентичностью процесса. |
| Terminal/publish | Успешный terminal вызывает `WAITING_PUBLISH`, даже LOCAL проходит общий publish pipeline. Для PR после push/create PR текущий код ждёт `AWAITING_MERGE`, и лишь затем завершает Run [C17]. | Терминальная нода и пользовательский Stop — разные действия. Нужно явно решить, считается ли публикацией открытие PR или его merge. |

### Текущая последовательность обычного Run

В этой последовательности нет закреплённого worker: исполнителем становится JVM, которой передали dispatch. V — её локальный workspace, он не обязан совпасть с PVC при следующем API-запросе.

| Шаг | API-pod | Исполняющая JVM | БД | PVC / ACP | Экран |
|---|---|---|---|---|---|
| 1 | Пишет user files до create-TX; сохраняет Run | — | Create-TX: CREATED и bindings | Файлы на диске API | CREATED |
| 2 | После commit локальный dispatch | JVM-lock → `markRunStarted` | Отдельная TX: RUNNING/started_at | ACP ещё нет | Уже RUNNING |
| 3 | — | Под тем же lock готовит workspace | Base SHA по repos и audit пишутся отдельными вызовами/TX | Checkout/context/rules | RUNNING во время подготовки |
| 4 | — | Создаёт попытку AI | TX: attempt RUNNING | До session/new/load | Нода уже started |
| 5 | — | `executeNodeTurn`: spawn/reuse → session → prompt | Process state пишется отдельно; session ID попытки ещё не сохранён | Агент выполняет prompt | RUNNING |
| 6 | — | Получил prompt result/barrier | TX assign session/model, затем result/transition отдельными TX | Процесс IDLE и переиспользуется | Следующая нода |
| 7 | — | Достиг обычного Gate | Gate-TX: execution WAITING_GATE, новый Gate UUID, Run WAITING_GATE | ACP может оставаться живым до idle sweep | Панель Gate |
| 8 | Любой API-pod принимает keyed approve/rework | Этот API-pod после reserve-TX делает Git/revisit | Reserve-TX → I/O → final-TX: Gate result + QUEUED + receipt/audit | I/O выполняется на диске принявшего pod | После ответа обновляется Gate |
| 9 | Локальный event/dispatch либо scheduler | `markRunResumed` коммитит RUNNING, затем запускает ноду | Проверка version/epoch/node | ACP-процесс выбирается из локального Manager | QUEUED → RUNNING |
| 10 | — | Terminal → publish task | WAITING_PUBLISH, затем COMPLETED либо AWAITING_MERGE | Push/PR вне TX | Публикация/ожидание merge |

На ИИ2 текущая реализация не выполняет требуемую паузу Clarification. Вопрос в тексте ответа сам по себе не создаёт Gate той же попытки: дальше применяются обычные output validation и routing; в зависимости от результата будет обычный переход либо ошибка ноды.

### Что сейчас видит фронтенд

`created`, `queued`, `running`, `waiting_gate` входят в список активных статусов и продолжают polling; `stopping` неизвестен. На подготовке пользователь может видеть `running`, хотя AI ещё не начался. После cancel — `cancelled`, хотя процесс ещё может завершаться [C18].

`useGateReview` уже хранит неизменный запрос для повтора после transport/5xx, а на `409` перечитывает review и обсуждение, запрещает новый verdict до явного refresh. Черновики комментариев и ответов сохраняются в состоянии hooks. Это полезная основа; перенос на иной Gate/actor сбрасывает контекст, перезагрузка страницы не равна долговечному сохранению черновика [C19].

Есть два пробела. Во-первых, polling обновляет актуальную Gate version, а отдельной версии **показанного пользователю решения** нет. Во-вторых, `useReworkComments` по умолчанию выбирает новые сообщения, если пользователь ещё не задал для них выбор. Нужен зафиксированный контекст редактора решения; нельзя незаметно обновлять его token или состав.

Спецификации в `docs/spec/execution/run_lifecycle/spec.md` местами ещё описывают `WAITING_GATE → RUNNING`, тогда как текущие transaction services уже ставят `QUEUED`. Для выводов выше использован исполняемый код.

## 3. Инварианты, данные и границы ответственности

### 3.1. Run, операция, попытка, ACP-ход

- **Run**: business status и текущая нода; владелец неизменен.
- **Попытка**: существующая `NodeExecutionEntity`. Уточнение меняет фазу той же попытки. Rework ИИ2 создаёт `attempt_no + 1`; прежняя история сохраняется через существующий `current_line`.
- **Операция**: долговечное намерение и его результат. Может пережить HTTP и JVM. Например, подготовить workspace или применить принятое решение.
- **Тик**: одна фактическая локальная попытка исполнения операции, со случайным `tick_id` и `worker_boot_id`. При безопасном повторе операции её ID прежний, tick ID новый.
- **ACP-ход**: тик `AI_SPAN`, содержащий одну или несколько последовательных AI-нод. Один процесс в нормальном ходе. Никакой процесс не переносится в следующий ход.
- **ACP prompt invocation**: один отправленный запрос в рамках попытки. У ИИ2 до и после ответа это разные invocation, но одна попытка и одна ACP-сессия.

### 3.2. Минимальные изменения данных

Это проект схемы, не исполняемая миграция.

| Изменение | Назначение и сценарий |
|---|---|
| `runs.worker_id NOT NULL`, immutable; индекс `(worker_id, status, queued_at, id)` | Закрепление Run, выбор своих CREATED/QUEUED/STOPPING и recovery. Запросы через разные pod. |
| `runs.workspace_ready_at`, `workspace_manifest_hash` | Готовность как сохранённый факт; проверка точного manifest на PVC. Потерянный ответ после сохранения готовности. Ненулевой marker на диске без проверки ещё не готовность. |
| `RunStatus.STOPPING` | Принятая остановка до физического завершения checkout, prompt, rework или publish. |
| Одна новая таблица `run_operations` | Неизменные входы, pending работа, фазы запуска, результаты и неизвестные эффекты. Убирает исполнение из HTTP-повтора; закрывает окно до ACP ID. |
| Новый `GateKind.AI_CLARIFICATION`; question/answer в payload Gate с `node_execution_id` | Пауза ИИ2 и ответ той же попытке. Каждый новый вопрос получает новый UUID Gate. |
| Existing `gate.resource_version` повышается при каждом новом сообщении и смене review snapshot | Контекст решения меняется при comment/reply. Отдельный `discussion_version` не нужен в минимальном варианте. |
| `gate.payload.review_snapshot` и привязка CODE-комментария к immutable source snapshot | Учитывает uncommitted файлы, которые невозможно однозначно описать только двумя commit SHA. Старый diff остаётся историческим. |
| Повторное использование `agent_session_id`, `run_session_id`, `base_head_sha`, repository base SHA | Нужные данные уже есть. Меняется **момент** сохранения, а не добавляется второй источник истины. |
| Расширение existing receipt response: `{operation_id, accepted_at}` для долгих команд | Receipt фиксирует однократное принятие. Итог читается через operation GET. Короткие comment/reply по-прежнему возвращают сохранённое сообщение. |

```java
// Sketch. Один record хранит работу и дочерние внешние вызовы.
class RunOperation {
    UUID id; UUID runId; UUID parentId;
    UUID gateId; UUID nodeExecutionId;
    Integer invocationNo;   // только для дочернего ACP_PROMPT, по порядку в попытке
    OperationKind kind;
    OperationStatus status;
    String inputJson;       // immutable, включая hashes содержимого
    String resultJson;      // immutable после результата
    UUID workerBootId; UUID tickId;
    Instant startedAt; Instant deadlineAt;
    Instant appliedAt; Instant finishedAt;
    @Version long resourceVersion;
}
enum OperationKind {
    WORKSPACE_PREPARE, GATE_APPLY, AI_SPAN, COMMAND, PUBLISH,
    ACP_PROMPT // дочерний журнал; scheduler его напрямую не подбирает
}
enum OperationStatus {
    PENDING, STARTING, EXECUTING, DRAINING, CLEANUP_REQUIRED,
    DONE, CANCELLED, FAILED, CONTEXT_CHANGED, UNKNOWN
}
```

`inputJson` содержит только нужные данному виду данные: для rework — исходный Gate/attempt, destination, checkpoints всех repos, instruction и выбранные message/slot IDs с их содержимым, параметры keep/session; для HUMAN_INPUT — принятые байты или долговечные DB blob references и checksums; для prompt — checksum, session/attempt, порядковый номер invocation. Неизвестный исход prompt нельзя представлять просто полем `attempt.succeeded=false`.

| Поля операции | Зачем нужны, где проверяются |
|---|---|
| `id`, `runId`, `kind`, `status` | Один долговечный предмет исполнения и его фаза. H3: HTTP retry находит ту же работу; S2: STARTING отличается от отправленного prompt. |
| `gateId`, `nodeExecutionId` | Привязка к точному экземпляру/попытке: H9 и продолжение E2 в S4. Не заменяются одним node_id. |
| `parentId`, `invocationNo` | Несколько prompt внутри одного AI-хода и одной попытки E2. S7: какой именно вызов имеет неизвестный результат; номер нужен и для DB-уникальности. |
| `inputJson`, hashes/snapshots в нём | H1/H5/H7: отклонённая инструкция или bytes не подменяют входы winner; повтор не читает новый набор комментариев. |
| `resultJson`, `appliedAt` | H3/S3: решение/файловый этап уже применены, но процесс ещё очищается. Не выполнять действие повторно из-за pending cleanup. |
| `workerBootId`, `tickId` | S2/S3/S5: отличить остаток старой JVM/тика и отклонить поздний callback от действующего исполнения. |
| `startedAt`, `deadlineAt` | S2: обнаружить зависший initialize/session/load без преждевременного RUNNING. Поля не дают права на takeover тика. |
| `finishedAt`, `resourceVersion` | H3/S5: зафиксированный терминальный outcome и защита конкурентной фиксации результата/control/recovery. |

OS identity/launch token живут в control manifest supervisor на PVC; их не надо дублировать новыми колонками Run. Source snapshot содержит полные данные исторического diff или ссылку с гарантированным сроком хранения, не только диагностический hash.

Ограничения БД: не более одного открытого Gate на Run; не более одной активной корневой операции Run в `STARTING/EXECUTING/DRAINING/CLEANUP_REQUIRED`; уникальный `(node_execution_id, invocation_no)` для prompt; существующая уникальность receipt `(scope,key)`. У остальных видов `invocation_no=NULL`; номер prompt возрастает в пределах попытки даже через смену хода. `PENDING` разрешён рядом с завершающимся старым ходом — это необходимо для раннего ответа на уточнение. Корневая операция `UNKNOWN` запрещает дальнейшее исполнение проверкой допуска, пока исход не разобран.

`worker_boot_id` создаётся один раз на старт JVM, не хранится как постоянная идентичность worker. `tick_id` не равен debug epoch: debug epoch уже имеет смысл смены линии исполнения. Поля `lease_until`, heartbeat-claim другого worker и новый `gate_generation` не добавляются.

### 3.3. Локальная координация

`RunExecutionRegistry.tryReserve(runId)` атомарно ставит слот **до** `executor.execute`. При rejection слот освобождается, БД остаётся runnable. При очередном event/timer существующий слот запрещает повторную постановку. Выдача тика на executor ещё не меняет `CREATED`/`QUEUED` на `RUNNING`.

Слот имеет состояния `SUBMITTED → EXECUTING → DRAINING → FREE`, либо `CLEANUP_REQUIRED`. Для перехода в FREE нужны оба факта: тело Java-задачи закончило работу и supervisor подтвердил отсутствие всех процессов тика; также должен быть разрешён исход всех DB commits этого тика. Если Java-задача закончилась с живым агентом, слот остаётся `CLEANUP_REQUIRED`; sweep завершает процесс и только затем освобождает Run. ACP-процесс продолжает учитываться в локальной ёмкости. Потерянный ответ `beginNextWork` сверяется по сохранённому tick ID до освобождения слота, а не оставляет бесхозный STARTING.

Для Stop не берётся длинный workflow lock. API меняет БД; отдельный control loop владельца замечает `STOPPING`, отменяет работу и останавливает процессы. Он не должен зависеть от свободного потока того же занятого runtime pool. Тайм-аут тика не разрешает запустить второй тик рядом с ещё живым первым.

### 3.4. Транзакции

Для нового контракта выбирается единый порядок: **receipt → Run → Gate → cycle → slot → operation/attempt**. Все multi-row write paths переводятся на этот порядок, включая Stop, review, cleanup и recovery. Недопустимо оставить старый путь Gate→Run рядом с новым Run→Gate. При receipt-конфликте чтение winner выполняется в новой TX после rollback.

Короткая TX работает с authoritative primary DB и `READ COMMITTED`, берёт нужные строки `FOR UPDATE`, проверяет доступ, экземпляр, статус и token, пишет mutation + audit + receipt атомарно. Lock timeout имеет ограничение; timeout не доказывает принятие или отклонение запроса. Чтение результата после неизвестного commit идёт по прежнему operation/request ID через primary. PostgreSQL держит row locks до конца TX; они не блокируют обычный SELECT. [Документация PostgreSQL 16](https://www.postgresql.org/docs/16/explicit-locking.html).

Ни checkout, ни проверка Git checkpoint, ни process initialize, ни session/load, ни prompt, ни запись файлов, ни push не выполняются внутри TX. В частности, текущие `freezeRework` с Git-read и CODE-comment validation с Git-read необходимо вынести из DB-lock: API использует сохранённый manifest, worker сверяет его с PVC перед мутацией.

Отдельные Spring beans с `@Transactional` или `TransactionTemplate` задают границы; self-invocation `this.txMethod()` не применяется. Перед сериализацией версии/receipt делается flush в той же TX. Network I/O не запускается из `afterCommit`: там только best-effort wakeup.

Текущие `AuditTxService.appendAudit` и `recordArtifactVersion` используют `REQUIRES_NEW`. Их нельзя напрямую вызвать из нового atomic result commit: аудит/артефакт закоммитится отдельно, а вложенная artifact-TX может ждать Run-lock приостановленной внешней TX. Для final commit нужны методы, присоединяющиеся к текущей TX (`MANDATORY`/внутренний repository helper); отдельные `REQUIRES_NEW` остаются для самостоятельных progress-событий вне основной TX.

### 3.5. Маршрутизация и хранилище

Создание Run выбирает worker из конфигурационного списка пригодных владельцев с готовым PVC. Простейший детерминированный выбор из доступных worker либо уже существующее правило назначения фиксируется в create-TX. После commit перегрузка, рестарт, недоступность ЦОД и изменение списка не меняют owner существующего Run.

API хранит launch snapshot и загрузки в общей БД/долговечном blob store до ответа `201`. В минимальном варианте небольшие user files и HUMAN_INPUT content хранятся в БД, с существующими лимитами размера. В памяти API и на его временном диске они не могут быть единственной копией.

API читает статусы, операции, Gate и обсуждения из БД. Чтения code/diff/log/artifact и все существующие workspace-мутации направляются внутренним авторизованным вызовом к владельцу; адрес worker разрешается через service discovery. Этот RPC не является очередью исполнения. Если worker недоступен, метаданные и обсуждение доступны; для живых файлов UI показывает недоступность worker, не пустой diff и не потерю артефакта. Закрытые Gate читают сохранённые snapshots.

Данные агента находятся на PVC: постоянный абсолютный CWD Run и agent-specific history home. Сейчас launcher явно задаёт `.codex-home` для Codex; этого недостаточно для остальных агентов. Для каждого разрешённого provider нужны pinned версия bridge, `loadSession=true`, постоянные настройки путей истории и проверка восстановления в новом процессе. ACP session/load поддерживается только при объявленной capability; протокол описывает восстановление истории, а не произвольного незавершённого RPC. [ACP session setup](https://agentclientprotocol.com/protocol/v1/session-setup).

## 4. Основной Flow по участникам

Обозначения: **A** — произвольный API-pod, **W** — назначенный worker, **D** — общая БД, **V** — его PVC, **P** — ACP-процесс. `TX{…}` заканчивается commit до следующей строки. Все V/P/Git действия находятся **между** TX. Пустое действие участника обозначено `—`.

Граф: `ИИ1 → ИИ2 → Gate G → ИИ3 → Команда → Terminal`. У ИИ2 есть внутренняя пауза Clarification. У G: `on_approve → ИИ3`, `on_rework → ИИ2`; после доработки ИИ2 снова идёт в G.

| № | API-pod | Назначенный worker | БД: сохранение и TX | PVC | ACP-процесс | Пользователь |
|---|---|---|---|---|---|---|
| 1 | Принимает create, snapshots/загрузки | — | TX C: Run=`CREATED`, owner, immutable inputs, repo bindings, PREPARE=PENDING, receipt/audit | — | — | `201`, «Подготовка workspace» |
| 2 | После commit даёт best-effort wakeup | Таймер и wakeup вызывают `tryDispatch(runId)` | TX P0: проверка owner/CREATED, операция STARTING с boot/tick | Создаёт staging и durable manifest плана | — | CREATED, этап checkout |
| 3 | — | Checkout точных SHA; work branches; skills/context | Только короткие отдельные progress/audit TX, без готовности | Готовит все repos, проверяет ветки/файлы, атомарно публикует manifest | — | CREATED весь этап |
| 4 | — | Завершает подготовку | TX P1: при всё ещё CREATED и том же op/tick сохраняет все base SHA, ready_at/hash, Run=`QUEUED`, PREPARE=DONE, AI_SPAN=PENDING | Готовый manifest уже durable | — | QUEUED |
| 5 | — | Освобождает prep-slot; тот же dispatcher резервирует AI-тик | TX A0: AI_SPAN=STARTING, новый boot/tick, Run всё ещё QUEUED | Пишет control intent **до spawn** | Запускает новый ACP server command | «Запуск агента» при QUEUED |
| 6 | — | Initialize, session/new для ИИ1, выбор модели | Run пока QUEUED; prompt отсутствует | Agent home/history на PVC | P1 готовит S1/S | QUEUED до готовности сессии |
| 7 | — | Принимает session handle | TX A1: проверка owner/op/tick/QUEUED; попытка E1 RUNNING + started_at + ACP ID; shared Run.session=S; Run=RUNNING, started_at; дочерний prompt intent | Контекст/skills E1 готовы до отправки | **Только после commit** отправляет prompt ИИ1 | RUNNING, ИИ1 |
| 8 | — | Ждёт completion barrier, проверяет outputs | TX A2: invocation DONE, E1 SUCCEEDED, summary/artifacts/transition на ИИ2 вместе | Результат и history сохранены | Тот же P1 | ИИ1 завершён |
| 9 | — | Готовит ИИ2 и открывает сессию | TX A3 после session ready: E2 RUNNING, ACP ID, prompt intent; Run RUNNING | Skills/context ИИ2 | P1: isolated new S2; shared тот же S | ИИ2 работает |
| 10 | — | Получает завершённый результат `CLARIFICATION_REQUIRED` | TX Q: invocation завершён; E2=`WAITING_GATE`; новый Gate Q(question,E2,S2/S); Run=`WAITING_GATE`; AI_SPAN=DRAINING | История вопроса и данные паузы durable | P1 больше не получает задач; завершается | Вопрос ИИ2 с привязкой к E2 |
| 11 | Любой pod принимает answer | Старый тик может ещё завершать P1 | TX R: exact Q/version, answer + receipt; Q SUBMITTED; E2 остаётся той же; Run=`QUEUED` на ИИ2, следующий AI_SPAN=PENDING | Пока не меняет workspace | P1 останавливается независимо | «Ответ сохранён; ожидание завершения предыдущего хода» |
| 12 | — | После подтверждения stop P1 и выхода старого тика освобождает слот; начинает новый AI_SPAN | TX A4: STARTING, Run QUEUED | Та же history/CWD | Новый P2, **load S2/S** | QUEUED, восстановление сессии |
| 13 | — | Готовит prompt только с принятым ответом/контекстом продолжения | TX A5: E2 снова RUNNING без нового attempt_no/checkpoint; session ID; Run RUNNING; новый invocation intent | Материализует ответ из D | После commit P2 продолжает E2 | Та же попытка ИИ2 |
| 14 | — | Получает итог ИИ2, проходит barrier; открывает G | TX A6: E2 SUCCEEDED и переход; затем короткая TX G создаёт новую gate attempt EG1 и Gate G1, Run WAITING_GATE. Вторая TX безопасно завершается без повторного AI | Публикует immutable review snapshot | P2 завершается при выходе из AI-участка | Обычный Gate |
| 15 | Принимает approve/rework | — | TX G0: version/context/доступ; frozen GATE_APPLY и receipt; G1 зарезервирован, Run пока WAITING_GATE | — | — | `202`, «Решение принято, применяется» |
| 16a | — | Для approve делает idempotent Git commit, если требуется | TX G1: Gate APPROVED, EG1 SUCCEEDED, Run QUEUED на ИИ3, op DONE, audit | Commit/checksum привязан к операции | — | Продолжение на ИИ3 |
| 16b | — | Для rework применяет frozen keep/reset и session policy | TX G1: Gate REWORK_REQUESTED, old line invalidated, Run QUEUED на ИИ2, op DONE | Проверенные checkpoint/ветки; runtime history сохранена | — | Доработка. Следующий E2' — новая попытка |
| 17 | — | После approve начинает третий AI-ход | TX STARTING; после session ready TX: E3/session/Run RUNNING/prompt intent | Новый контекст E3 | Новый P3: isolated new S3; shared load S | ИИ3 |
| 18 | — | Итог ИИ3, completion barrier | TX: E3 SUCCEEDED, current_node=Команда, Run QUEUED, COMMAND=PENDING, AI_SPAN=DRAINING | Outputs/history | P3 останавливается; до подтверждения COMMAND не начинается | «Ожидание командной ноды» |
| 19 | — | После освобождения прежнего слота выполняет командный тик | TX: COMMAND EXECUTING, Run RUNNING, execution/dispatch intent; затем shell **вне TX**; TX итог + переход на Terminal | Shell меняет V | ACP отсутствует | Лог команды |
| 20 | — | Выполняет Terminal в этом же не-ACP тике | TX: terminal success; LOCAL → COMPLETED; иначе WAITING_PUBLISH + PUBLISH=PENDING | — | — | Flow штатно закончен; либо публикация |
| 21 | — | Тот же owner выполняет publish unit | Короткие TX intent/result на repo; финальная TX COMPLETED после настроенного критерия публикации | Локальные commits, затем remote push/PR вне TX | — | Готово либо publish_failed/awaiting_merge |

В строке 14 фиксация результата AI и перехода к Gate атомарна. Если worker упал перед созданием G, Run ещё RUNNING и по принятому контракту станет CRASHED, но подтверждённую ИИ2 нельзя заново отправлять при recovery. Восстановление использует уже сохранённую границу после E2.

### Сессии в двух режимах

| Этап | isolated_attempt_sessions | shared_run_session |
|---|---|---|
| Первый ход, E1 | P1/new S1; E1.agent_session_id=S1 | P1/new S; Run.session=S и E1.session=S |
| Первый ход, первый вызов E2 | P1/new S2; E2.session=S2 | P1 использует S; E2.session=S |
| Ответ на Clarification E2 | Новый P2/load **S2**, прежний E2 | Новый P2/load **S**, прежний E2 |
| Rework обратно в ИИ2 | Новый E2'; new или load session **замороженной исходной попытки** по принятому параметру | Новый E2'; load S, как уже требует shared policy |
| После approve, ИИ3 | Новый P3/new S3; E3.session=S3 | Новый P3/load S; E3.session=S |

Уточнение имеет приоритет перед обычным выбором isolated/new: сначала проверяется незавершённая попытка с принятым answer, и только для новой попытки — режим Run и rework policy. ACP ID хранится у **каждой** попытки до prompt, включая shared.

ИИ2 может задать несколько вопросов в одной попытке: каждый получает свой Gate UUID и следующий invocation number. Поздний ответ старому вопросу не закрывает новый. `commitAiOutcome` блокирует точный invocation и при уже сохранённом результате возвращает его Gate/result, а не создаёт второй вопрос или переход после потери commit-ответа.

### Как именно агент отдаёт Clarification

Портативный минимальный контракт: агент заканчивает текущий prompt структурированным `CLARIFICATION_REQUIRED` с `question_id`, вопросом и данными продолжения. Completion barrier подтверждает отсутствие фоновых writers. Runtime сохраняет Gate Q, оставляет E2 незавершённой и закрывает процесс. В следующем процессе новый prompt в загруженной сессии передаёт `{question_id, accepted_answer}` и продолжает задачу.

Это не ответ в прежний JSON-RPC stream. Если агент ждёт незавершённый tool/permission RPC, простое убийство процесса и session/load не гарантируют продолжения. Такой provider должен иметь отдельный проверенный durable pause/resume adapter; иначе этот режим не допускается. `session/load` не служит доказательством, что неизвестный prompt не был выполнен.

## 5. Сбои, Stop и сироты

### S1. Stop во время checkout

Сейчас тот же API-pod ждёт workflow lock подготовки; другой pod может раньше закоммитить CANCELLED, но он не управляет локальным ACP/checkout первого pod. Целевой порядок:

| Шаг | API-pod | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | — | Checkout вне TX | Run CREATED, PREPARE EXECUTING | Частичная подготовка | — |
| 2 | Любой pod принимает Stop | Не обязан освободить подготовку для HTTP | TX S: lock Run, status STOPPING, stop audit, отмена pending работ/резерваций | Пока прежние/частичные файлы | — |
| 3 | Отвечает `202 STOPPING` | Control loop отменяет Git-процесс, ждёт завершения I/O и тела тика | Run STOPPING | Возможны уже записанные файлы | — |
| 4 | — | Поздняя подготовка пытается `commitWorkspaceReady` | TX P1 видит STOPPING: **не пишет QUEUED**, не создаёт AI_SPAN | Готовые или частичные файлы сохраняются для разбора | — |
| 5 | — | Подтверждает quiescence | TX S1: PREPARE CANCELLED, Run CANCELLED, finished_at | Без новых writers; cleanup отдельной политикой | — |

Stop не означает rollback Git/файлов. Пользователь до шага 5 видит «Останавливается». Если остановка не подтверждена, остаётся STOPPING с причиной, а не ложный CANCELLED.

### S2. Агент запущен, но ACP ID и RUNNING ещё не сохранены

| Шаг | API-pod | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | — | Резервирует слот, пишет STARTING | TX: AI_SPAN STARTING, boot/tick/deadline; Run QUEUED | Control intent до spawn | Запуск/initialize |
| 2a: зависание | Может принять Stop | Отдельный watchdog достигает deadline | TX записывает startup error, не RUNNING | Не допускает следующий тик | TERM → KILL, проверка всего containment |
| 3a | — | После подтверждённого завершения возвращает безопасную операцию в PENDING с backoff или FAILED после лимита | Run QUEUED, видна причина; prompt ещё не разрешался | Контекст прежний | Старый процесс отсутствует |
| 2b: JVM упала | — | Новый boot сначала admission/recovery | По D: QUEUED + STARTING, нет закоммиченного prompt intent | Находит control/cgroup даже без DB PID | Убирает процесс старого boot |
| 3b | — | Только после cleanup повторяет открытие сессии | TX: старый запуск закрыт; тот же work unit PENDING, следующий tick ID | Невостребованная пустая ACP-сессия допустима как garbage | Новый процесс |

Сбой commit A1 — отдельный случай. Worker сначала читает Run/op/attempt/invocation по фиксированным ID: если A1 не сохранилась, остаётся QUEUED без разрешения prompt; если A1 сохранилась, Run RUNNING и session ID известен. В живой JVM единственный tick после достоверной сверки может продолжить; после рестарта применяется RUNNING → CRASHED. Пока исход commit неизвестен, prompt не отправляется. Простой retry `newSession` после исключения SQL неверен.

Тайм-аут не освобождает слот, если зависший Java-код ещё способен писать. Непрерываемая задача требует остановки/fencing JVM; timeout в таблице не является правом на параллельное исполнение.

### S3. Поток вернулся, ACP-процесс остался

Сейчас sweep видит только tracked map, а после рестарта — лишь записанный PID; полный поиск по marker отсутствует. Предлагается сохранять управляющую запись до spawn в `PVC/.hgsdlc/processes/<boot>/<tick>/` и использовать локальный supervisor/launcher с containment.

| Шаг | API-pod | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | — | Тело тика закончено, stop дал сбой | Op DRAINING/CLEANUP_REQUIRED; Run уже может быть WAITING_GATE или QUEUED | Control record содержит незакрытый tick | Процесс жив |
| 2 | Принимает новые DB-команды | Registry удерживает Run и ACP capacity; sweep сопоставляет все control records с registry | Нет нового STARTING этого Run | Перечитывает marker и containment | Определяет точную идентичность |
| 3 | — | Останавливает остаток, ждёт подтверждения | TX: cleanup завершён | Marker закрыт только после подтверждения | Процесс и потомки отсутствуют |
| 4 | — | Если Java-тело тоже завершено, освобождает слот; общий dispatcher читает новое состояние | Сохранённый QUEUED становится исполнимым | — | Новый ход получает новый процесс |

Идентичность: `(worker_id, worker_boot_id, run_id, tick_id, launch_token, host boot_id, pid namespace, OS start time, containment id)`. PID и command — только дополнительные признаки; command может быть одинаковой у многих агентов. В marker не сохраняются secrets/env. После каждого запуска wrapper/supervisor регистрирует OS identity **до разрешения initialize/prompt**. Запись marker — temp + fsync + atomic rename в том же filesystem.

**Действующий процесс** имеет точное совпадение token с локальным активным тиком текущего boot; STARTING и DRAINING тоже учитываются. `Run.status=RUNNING` сам по себе не доказывает активный ход; `WAITING_GATE` не доказывает сироту в коротком окне shutdown. Процесс без такого владельца — остаток для cleanup. Непроверенную identity нельзя убивать наугад; Run блокируется с диагностикой.

Чтобы найти процесс при падении **между spawn и записью PID**, containment создаётся с launch token до spawn, и child помещается в него до exec. На Linux рекомендуемый механизм — отдельная cgroup на tick через worker-local supervisor с доступной delegation. `cgroup.kill` охватывает поддерево и конкурентные fork; после него всё равно проверяется отсутствие процессов. Это требование к окружению, обычный unprivileged pod не получает delegation автоматически. [Документация Linux cgroup v2](https://docs.kernel.org/admin-guide/cgroup-v2.html).

Один `ProcessHandle.descendants()`/process group без запрета выхода потомков недостаточен для строгой гарантии: потомок может переподчиниться или создать новую сессию. Если containment недоступен, fallback допускается только с явным контрактом «агент и инструменты не выходят из группы»; непроверенный остаток блокирует новый ход. Нельзя заявить выполнение требования о сиротах без этой предпосылки.

Если перезапущена только JVM в том же окружении процессов, новый boot находит и убивает остатки старого boot до допуска. Если заменён контейнер/pod, прежние PID нельзя интерпретировать в новом namespace. Требуется подтверждение завершения старого контейнера/узла; после fencing старые markers закрываются как больше не относящиеся к живому namespace. При сетевой изоляции старого узла новая JVM не имеет права объявить его writers умершими только по тайм-ауту.

### S4. Ответ пришёл во время остановки прежнего агента

| Шаг | API-pod | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | — | Сохранил вопрос, выходит из хода | WAITING_GATE, E2 WAITING_GATE, old AI_SPAN DRAINING | История E2 | P1 завершает работу |
| 2 | Сохраняет answer из любого pod | Не берёт длинный Run lock для API | TX: Q закрыт, accepted answer, Run QUEUED на E2, next AI_SPAN PENDING | Ответ пока только в D | P1 ещё жив |
| 3 | Возвращает receipt | Wakeup видит занятый слот и ничего не запускает | Ответ не теряется | — | P1 останавливается |
| 4 | — | Confirm stop + Java done; освобождает, перечитывает D | TX следующего STARTING только теперь | Материализация accepted answer | P2/load прежней сессии |

Если Stop пришёл после ответа, он ставит STOPPING и отменяет pending продолжение; answer остаётся в истории, но не исполняется. Если Stop принят раньше answer, новое действие получает конфликт, а точный повтор ранее принятого answer возвращает receipt без запуска.

### S5. Рестарт worker с тем же PVC

Startup admission закрыт для новых тиков. API может продолжать принимать разрешённые DB-команды. Recovery выбирает только `worker_id=self` и перечитывает строки под lock, а не сохраняет старые снимки.

| Сохранённый статус | API-pod | Worker и ACP | Транзакционное решение | PVC и экран |
|---|---|---|---|---|
| RUNNING | Только status/Stop и допустимые recovery-команды | Убирает старые processes; prompt/shell не повторяет | При обнаружении старого boot TX: незавершённые attempts CRASHED, Run CRASHED; неоднозначный effect UNKNOWN. Допуск recovery остаётся закрыт до confirmed cleanup | Частичные файлы сохраняются; пользователь видит место сбоя и неизвестные эффекты |
| STOPPING | Повтор Stop возвращает тот же смысл | Доводит остановку checkout/rework/shell/ACP/publish; не начинает их заново | TX: pending CANCELLED; active operation завершена/остатки устранены; Run CANCELLED | Состояние диска после последнего завершённого I/O, без обещания rollback |
| CREATED | Метаданные/Stop доступны | После cleanup сверяет manifest и продолжает только PREPARE | Готовность фиксирует атомарно как в P1; не start-crashed по факту рестарта | Корректные готовые файлы использует; частичные repair/recreate только до первого исполнения |
| QUEUED | Действия по статусу | Убирает старый STARTING/DRAINING; проверяет отсутствие UNKNOWN | Сохраняет очередь; начинает новый tick при допуске | Не делает повторный bootstrap поверх готового workspace |
| WAITING_GATE | Может принять сообщение/answer/rework | Убирает старый idle/closing ACP; не запускает AI сам по себе | Сохраняет Gate, попытку, discussion; pending accepted GATE_APPLY восстанавливает из frozen input | История Gate из БД; ACP history на PVC; для ответа загрузится прежняя сессия |
| WAITING_PUBLISH / PUBLISH_FAILED | Статус и сверка публикации | Выполняет reconciliation remote refs/PR по сохранённым intents | Неизвестный publish не повторяет вслепую; оставляет PUBLISH_FAILED до сверки | UI показывает по каждому repo push/PR и неизвестный шаг |

При WAITING_GATE с pending apply после рестарта либо stage безопасно повторяется, либо UNKNOWN требует разбора. Это не автоматическое повторное человеческое решение. При QUEUED с operation UNKNOWN бизнес-статус не даёт допуска к исполнению: UI показывает причину блокировки.

### S6. Потерян ответ на сохранение workspace ready

| Исход | API-pod | Worker | БД | PVC | ACP / пользователь |
|---|---|---|---|---|---|
| Commit P1 состоялся | — | По operation ID перечитывает через primary; видит DONE и QUEUED | SHA, ready/hash, DONE и QUEUED сохранены одной TX | Manifest соответствует сохранённому hash | ACP ещё не отправлялся; выполняется обычный dispatch QUEUED |
| Commit P1 не состоялся | — | Видит CREATED/PREPARE; проверяет полный manifest и frozen SHA, повторяет **только фиксацию** или repair недостающего этапа | Нет частичной DB-готовности | Полностью готовые файлы не checkout заново; `.git exists` не считается доказательством | UI CREATED до успешного P1 |
| БД пока недоступна | Stop может быть недоступен вместе с primary | Не угадывает исход; удерживает слот/блокировку и повторяет чтение | Исход неизвестен | Ничего разрушительно не сбрасывает | Новый prompt запрещён |

Manifest закрепляет Run ID, prepare operation ID, hashes launch inputs/skills/context и SHA/branch всех repositories. Чтобы retry не выбрал уже сдвинутый remote HEAD, выбранные SHA сначала записываются в durable план на PVC, затем checkout идёт по ним. Если worker упал до записи плана, подготовка ещё не имела сохранённого результата и может выбрать SHA заново. Нельзя «восстанавливать» исходный SHA чтением HEAD после исполнения AI.

### S7. Эффект возможен, результат ещё не сохранён

| Эффект | API-pod | Worker / последовательность | БД | PVC / внешняя система | Что видит человек и можно ли повторить |
|---|---|---|---|---|---|
| ACP prompt | Только status/Stop/recovery | TX intent+session/attempt → send вне TX → barrier/output → TX result+transition. Падение между send и последней TX | Invocation UNKNOWN, Run CRASHED после restart | История/файлы могли измениться | «Результат неизвестен». Не переотправлять исходный prompt автоматически. Допустим provider-specific поиск результата по invocation token; иначе явное решение recovery |
| Shell command | То же | TX dispatch intent → process вне TX → TX exit/result/transition | COMMAND UNKNOWN при потере результата | Команда могла изменить PVC, remote API, БД иной системы | Файл stdout или отсутствие PID не доказывает отсутствие эффекта. Автоповтор только при документированной идемпотентности команды или внешнем key+status API |
| Git push | Status по repo; retry означает сверку | TX intent с remote/ref/expected-old/new SHA → push → TX result | Pending/UNKNOWN до сверки | Remote мог уже принять commit | `ls-remote`/SCM read: ref=new — результат принят; ref=old — безопасный retry условного push; ref иной — конфликт. Не force-push поверх чужого изменения |
| Create PR | Status по repo | Сначала детерминированная branch/operation identity, затем create-or-find | PR number/result после сверки | PR мог быть создан | Поиск по repo/head/base/operation marker; точное совпадение переиспользуется |

Для push `ref != new` не доказывает, что push не произошёл: после него ветка могла сдвинуться. Проверяется ancestry/аудит SCM, а при невозможности — UNKNOWN/конфликт. Multi-repo publish не атомарен: уже опубликованные репозитории сохраняют подтверждённый результат, повтор касается оставшихся шагов.

Даже TX intent перед отправкой не делает send атомарным с БД. Сбой сразу после TX и до фактического send даёт то же persisted состояние, что сбой сразу после send. Поэтому промпт/произвольную shell-команду по одному intent нельзя признать безопасно повторяемыми. Существующие auto-resume/compaction/retry пути должны применять ту же классификацию, а не превращать EOF/timeout в повтор исходной задачи.

### S8. Три класса результата

| Класс | Пример | Правило |
|---|---|---|
| Завершённый переход | Gate закрыт, current_node/QUEUED, audit и operation result сохранены одной TX | Точный HTTP-повтор возвращает прежний результат/handle. Ни I/O, ни новая continuation не повторяются. |
| Безопасно повторяемый этап | Материализация принятых байтов по hash; restore закреплённого checkpoint без writers; повтор P1 после чтения D | Сначала проверка owner/status/op/tick и сохранённого плана, затем reconciliation. `APPLIED` marker без проверки файлов не достаточен. |
| Внешний эффект с неизвестным исходом | Prompt, non-idempotent shell или непроверенный push | Остановить writers, сохранить evidence, запретить автоповтор. Сверка с authoritative внешней системой либо явное recovery-решение. |

## 6. Человеческие действия с разных API-pod

### H1. Два разных rework по одной версии Gate

Сейчас keyed approval REST уже сохраняет один frozen intent под DB-lock: другой ключ/actor конфликтует до `prepareRevisit`. Это полезная гарантия. Она не распространяется на все overloads, HUMAN_INPUT rework и точный повтор одного pending intent на разных pod [C09–C11].

| Шаг | API-pod A / B | Назначенный worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | A и B отправляют v=7 с разными instruction, selection, keep/session | — | Пока Gate G1 v7 OPEN | Не меняется | — |
| 2 | A принимает решение | — | TX A: receipt→Run→G1; версии совпали; сохраняет **все** входы opA, reservation G1→opA, Gate v8; commit | Не меняется | — |
| 3 | B дожидается lock | — | TX B: видит reservation/version mismatch; rollback, `409 CONTEXT_CHANGED` | Ни staging, ни reset, ни файлы инструкции B не создаются | — |
| 4 | A получает `202`, B — обновлённый Gate | Только W исполняет opA | После I/O TX: Gate REWORK_REQUESTED, target=ИИ2, QUEUED, opA DONE | Применён только план A | Запускается позже, новым ходом |

Отказ должен происходить **до** любых filesystem effects. В частности, API не может сначала записать instruction в общий файл, а потом попытаться принять решение. Вход следующей ноды читается из принятого immutable opA, не из последнего HTTP body и не из изменяемого `latest-rework.json`.

### H2. Approve, start-review и rework одновременно; два verdict

| Шаг | API-pod | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | A=approve, B=start-review, C=rework используют G1 v7 | — | Три короткие TX конкурируют за Run/Gate | — | — |
| 2a | Победил start-review | — | Создаёт cycle C1/slots, phase REVIEW_IN_PROGRESS, Gate v8, receipt | Ничего не меняется | — |
| 3a | Остальные получают 409 | — | Нет GATE_APPLY и нет перехода | Ничего не меняется | — |
| 2b | Победил approve либо rework | — | Frozen GATE_APPLY/reservation/Gate v8 | Пока ничего | — |
| 3b | Другие TX получают 409 | W применяет только winner | Один итоговый transition | Только winner | Новый ход после применения |
| 4 | Reviewer R1 и R2 отправляют C1 v3 | — | Первый verdict принят, cycle v4; второй видит mismatch, rollback без голоса/receipt | — | — |
| 5 | Второй читает новый Gate/cycle/discussion и явно подтверждает заново | — | Новый request ID, expected C1 v4; если всё ещё допустимо, сохраняется второй verdict | — | — |
| 6 | Последний согласованный verdict завершает cycle | W позже применяет итог | В **той же TX** создаётся единственный GATE_APPLY со frozen initial proposal + принятыми verdict evidence | I/O после TX | Не из HTTP finalizer |

Минимальный проект сохраняет общую cycle version, как уже проверяет `GateReviewConcurrencyTest`: один из двух одновременных голосов требует явного refresh даже для разных ролей. Переход на независимые slot versions возможен отдельно, но это иной UX и не требуется для данного проекта. Команда verdict дополнительно несёт `cycle_id` и версию контекста Gate, чтобы новый комментарий нельзя было проигнорировать только потому, что cycle version не менялась.

Initial REWORK в start-review — неизменный принятый proposal. Новые обсуждения в ходе review не дописываются в него автоматически. Reviewer видит proposal и текущие сообщения и подтверждает оба. Если новые CODE-комментарии делают ранее принятый `keep_changes=false` недопустимым по существующей policy, итог не меняет параметр молча: Gate переходит в `AWAITING_FINAL_ASSIGNEE_DECISION`, с причиной POLICY_CHANGED; assignee собирает и подтверждает новое решение. Так сохраняется существующее правило о file comments без незаметной подмены входов.

### H3. Точный повтор rework через другой pod

| Шаг | API-pod A / B | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | A принимает key K/body H | — | Одна TX: receipt K/H содержит operation ID O; O PENDING, входы immutable | — | — |
| 2 | B получает тот же K/H до завершения O | W уже исполняет O либо ещё не начал | Receipt replay возвращает тот же O с актуальной ссылкой на status; если приёмная TX ещё открыта, B ждёт unique key/lock в пределах timeout | B ничего не готовит | B ничего не запускает |
| 3 | HTTP A потерян; клиент снова отправляет K/H | W продолжает один tick | Ответ снова ссылается на O; при DONE GET O содержит итог | Без повтора подготовки | Без второго хода |
| 4 | Приходит K/H' с изменёнными instruction/selection/keep/session/token | — | `409 IDEMPOTENCY_KEY_REUSED`; никакая новая операция не создаётся | Не меняется | Не меняется |

Hash строится по нормализованной смысловой команде: kind, Run/Gate/cycle, actor, версии, отсортированные set IDs, manual instruction, bytes hashes, keep/session и reviewed artifact IDs. Display names профиля и порядок ключей JSON не являются смысловой частью. Изменение текста/параметров после **известного конфликта** создаёт новый request ID. При **неизвестном HTTP-исходе** UI сохраняет старые key и body до сверки; новая версия Gate не подставляется в retry.

Receipt scope включает тип команды, gate instance и actor. Переиспользование K другим actor — другая область, а конкуренция за G1 всё равно решается Gate-lock. Уже принятый receipt можно вернуть после закрытия Gate, но только после проверки текущего доступа к Run. Такой replay не является действием над новым Gate.

### H4. Два разных сообщения в одном обсуждении

Сейчас независимые INSERT с receipts и Gate `FOR SHARE` уже позволяют сохранить оба сообщения и не повышают Gate version. Целевой вариант намеренно меняет только короткий guard/version, а не превращает discussion в замену всего JSON.

| Шаг | API-pod A / B | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | A отправляет M1/K1; B — M2/K2 | Не нужен | Для новых сообщений **нет** expected_gate_version | Не нужен | — |
| 2 | A берёт короткий Run/Gate FOR UPDATE | — | TX: проверяет открытый instance, INSERT M1, Gate v→v+1, receipt M1; commit | — | — |
| 3 | B берёт тот же guard | — | TX: Gate всё ещё открыт; INSERT M2, Gate v+1→v+2, receipt M2; commit | — | — |
| 4 | Повтор M1/K1 через иной pod | — | Тот же message ID; версия повторно не повышается; K1 с иным body — 409 | — | — |

Оба сообщения сохраняются, хотя TX коротко сериализуются. Они не сравниваются с версией, которую видел отправитель; версия нужна **решению**, а не независимому append. Порядок отображения детерминирован по `created_at,id`; idempotency не зависит от timestamp.

### H5. Rework собирают по старому обсуждению

**Точно сейчас:** UI может отправить instruction, составленную по M1, с `review_comments_included=true`. Другой человек уже сохранил ответ M2, Gate version не сменилась. Сервер примет прежний текст: **M2 туда не попадёт**, даже если `freezeIntent` перечислит актуальные included comment IDs. Legacy `false/absent` собирает все сообщения, доступные при freeze под Gate-lock; туда M2 попадёт, если его INSERT закоммичен первым. Сейчас в двух режимах получается разный набор, а `expected_gate_version` этого не обнаруживает [C13, C14].

| Шаг | API-pod / редактор | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | U1 открывает решение по G1 v20, cycle C1 v4, snapshot S; выбирает M1 | — | Контекст чтения возвращает token и exact message/slot IDs | Review snapshot неизменен | — |
| 2a | U2 добавляет M2 в выбранную ветку | — | TX: M2 + receipt + Gate v21 | — | — |
| 3a | U1 отправляет прежний token v20 | — | TX решения: mismatch → 409 до reservation/I/O | Не меняется | — |
| 4a | UI перечитывает согласованный Gate/cycle/discussion, показывает M2 и сохраняет draft/selection | — | Чтение нового token v21 | — | — |
| 5a | U1 явно подтверждает набор заново | — | TX: selected IDs, точные тексты/авторы/контекст, manual instruction, keep/session и token сохраняются в O | Только после этого W использует O | Prompt получит ровно snapshot O |
| 2b | Решение U1 выиграло guard раньше M2 | — | Reservation O уже принят; message TX затем видит запрет новых сообщений | — | — |
| 3b | U2 получает 409, draft остаётся | W применяет O | O содержит M1 и выбранные при принятии данные | Только O | Без M2 |

Выбор — явные `selected_message_ids` и `selected_reviewer_slot_ids`; manual instruction передаётся отдельно. Сервер собирает и сохраняет канонический текст из БД. Для выбранного ответа сохраняются snippet/path/side/range корня; body корня добавляется как сообщение только если выбрано явно. UI показывает этот же preview. Это устраняет зависимость от клиентского boolean «комментарии уже включены».

Согласованный GET использует одну `@Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)` для Gate/cycle/messages либо один SQL-запрос с общим MVCC snapshot. Одной обычной read-only TX при READ COMMITTED недостаточно для нескольких SELECT. Если ответы загружаются разными endpoint, сервер возвращает общий context token, а клиент проверяет согласованность. Простой `Promise.all` двух GET не создаёт snapshot БД. Изменение обсуждения после GET всё равно проверит decision TX.

Фоновый polling не заменяет захваченный token открытого редактора и не выбирает новые сообщения автоматически. После 409 UI хранит manual instruction, keep/session, выбранные IDs, artifact buffer; обновляет данные; показывает новые/исчезнувшие элементы; требует отдельного подтверждения. Refresh сам по себе не повторяет решение. Для сохранения после navigation/reload используется draft storage с ключом actor/run/gate; черновик старого Gate не переносится в новый.

### H6. Message одновременно с закрытием Gate; изменившийся diff

| Порядок | API-pod | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| Message первым | TX append получает guard, сохраняет M и повышает версию | — | Последующее решение по старой версии получает 409; после refresh M доступно для выбора | Не меняется | — |
| Решение первым | TX reserve/close получает guard | W позже делает I/O | Новый message получает 409 GATE_CLOSED/DECISION_PENDING, без INSERT/receipt. Точный replay уже принятого M возвращает его | Не меняется от rejected message | — |
| Stop первым | Stop-TX помечает STOPPING и закрывает возможность новых сообщений | Останавливает текущий тик | Message не создаётся; draft сохраняется | Возможные старые записи завершаются | Завершается |
| CODE modal открыт по S0, файл стал S1 | API принимает только идентификатор настоящего сохранённого S0 и snippet/range из него | При необходимости читает snapshot у owner вне TX | Если G открыт, сохраняет исторический M(S0), повышает Gate version. Несуществующий/mismatched snapshot → 409/400 | Live-файл S1 не переписывается; S0 доступен как immutable history | — |

Сохраняется существующая полезная семантика исторических комментариев: смена live-файла не делает сохранённый snippet выдуманным текущим кодом. UI показывает «Комментарий к прежней версии» и не выделяет эти строки в S1 без точного совпадения snapshot/range/text. Одних `base_sha/head_sha` недостаточно: uncommitted diff мог измениться при тех же SHA. Source snapshot включает tree/file hash и исходный текст либо долговечную ссылку на него.

Решение rework/approve дополнительно связано с **текущим review snapshot**. При управляемой смене snapshot worker публикует новый token и повышает Gate version. Если файл изменил внешний IDE-процесс, worker перед первым эффектом сверяет реальный tree с frozen snapshot. При расхождении он ничего не сбрасывает: op=`CONTEXT_CHANGED`, снимает reservation в короткой TX, публикует свежий snapshot/версию Gate. UI показывает тот же конфликт с сохранённым draft. Для асинхронного `202` это результат операции, а не второй HTTP-ответ 409 на старый запрос.

### H7. Два HUMAN_INPUT с разным содержимым

**Сейчас возможен плохой порядок:** A и B прочитали один Gate; A записал content A и принял Gate в БД; B поздно записал content B, затем получил version conflict. При общем filesystem downstream может прочитать B при принятом решении A; при отдельных PVC B окажется на чужом диске, а W может вообще не увидеть принятую правку. Кроме того, `recordArtifactVersion` коммитится своей `REQUIRES_NEW` до финального принятия Gate и обновляет запись с той же identity попытки: checksum/метаданные могут остаться от B при принятом решении A. Существующий поздний transaction guard не исправляет этот порядок [C11].

| Шаг | API-pod A / B | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | Декодируют/проверяют размеры, paths, schema по launch snapshot без записи в workspace | — | Пока Gate OPEN | Не меняется | — |
| 2 | A выигрывает приёмную TX | — | Сохраняет content A/checksums в БД, GATE_APPLY O, reservation/receipt; Gate version++ | Не меняется | — |
| 3 | B получает конфликт | — | Content B не становится принятой artifact version и не создаёт op | Ни один путь B не записывается | — |
| 4 | — | W читает **байты O из БД**, stages/validates все файлы; заменяет каждый через atomic rename | Во время I/O Run WAITING_GATE с pending O | После применения файлы A; промежуточное применение нескольких файлов не считается готовым | — |
| 5 | — | Сверяет hashes и durable applied manifest | TX: artifact versions A + hashes, Gate SUBMITTED, attempt SUCCEEDED, current_node/QUEUED, O DONE; все вместе | Содержимое совпадает с принятой A | Следующая AI-нода только после завершения слота |

Если W упал после части записей, O и accepted A остаются в БД; recovery дописывает тот же набор и проверяет hashes до шага 5. Допускается временно смешанный диск **внутри заблокированного этапа**, но downstream и live-редактирование запрещены. Для требования атомарного многопайлового чтения извне понадобится generation directory с атомарной сменой ссылки — для указанного «следующая нода получает A» достаточно барьера готовности.

Валидация обязательного «изменён» выполняется против frozen baseline, не против уже применённой A: иначе retry объявит неизменённый файл ошибкой. Невалидный payload не меняет рабочие файлы; UI получает validation result и сохраняет buffer. Если Stop выиграл до final commit, Gate не SUBMITTED, O отменён, часть/весь A на диске остаётся, нода не запускается.

### H8. Stop во время подготовки rework

| Шаг | API-pod | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | Rework уже принят | Выполняет frozen restore/keep plan вне TX | G WAITING с pending O; O EXECUTING | Файлы могут быть уже частично изменены | Старые ACP подтверждённо остановлены до rework |
| 2 | Другой pod принимает Stop | Не удерживает DB-lock на время restore | TX S: Run STOPPING; reservation больше не даёт права продолжить; PENDING work отменяются | Restore может закончить текущую запись | — |
| 3 | — | До следующего этапа замечает STOPPING; если не успел — final guard замечает его | TX apply **не закрывает Gate как rework и не ставит QUEUED**; O CANCELLED после quiescence | Частичный либо полностью восстановленный checkpoint остаётся на диске | Не запускается |
| 4 | — | Подтверждает отсутствие Java/OS writers | TX: Gate CANCELLED, Run CANCELLED, audit фактически пройденных этапов | Никакого автоматического «отката отмены» | — |

Если apply-TX закоммитилась **раньше** Stop, в истории остаётся выполненный rework и QUEUED-переход. Stop затем ставит STOPPING и запрещает следующий тик. Если следующий тик успел закоммитить RUNNING раньше Stop, это уже остановка начавшейся ноды; обещать, что она совсем не стартовала, нельзя. Во всех порядках после commit Stop новые start/prompt разрешения не выдаются; уже разрешённый внешний вызов может успеть начаться и должен быть остановлен.

Нельзя держать TX на весь restore, чтобы Stop «подождал»: тогда требование принять Stop во время I/O снова нарушено. Не нужно и откатывать файлы после позднего DB-конфликта — это способ затереть другую подтверждённую работу.

### H9. После rework снова открыт тот же узел Gate

| Шаг | API-pod | Worker | БД | PVC | ACP |
|---|---|---|---|---|---|
| 1 | — | Выполнил новую попытку E2', снова дошёл до узла G | Новая gate execution EG2, **новый UUID G2**, version может снова быть 0 | Новый review snapshot | Ход завершается |
| 2 | Старая вкладка отправляет approve/rework/comment для G1 | — | TX: G1 закрыт, не является открытым instance Run → 409/410. До файлов не доходит | Не меняется | Не меняется |
| 3 | Точный повтор ранее принятого действия G1 | — | Возвращает прежний receipt G1 после проверки доступа; не обращается к G2 | Не меняется | Не запускается |
| 4 | UI получает обновление | — | Явно предлагает открыть G2 | Старый draft остаётся под G1; перенести можно лишь явным действием и новым подтверждением | — |

Сравнения только `node_id` и версии недостаточно: обе вкладки могут иметь node=G/version=0. На всех endpoint обязательны instance UUID, привязка к execution и проверка текущего открытого Gate. Existing UUID уже решает задачу при последовательном соблюдении этих проверок.

## 7. Java/Spring: минимальные границы исполнения

Псевдокод ниже задаёт контракты; это не готовый patch. Репозитории и process-supervisor реализуют application ports, чтобы сохранить `ArchitectureTest`/`RuntimeArchitectureTest`.

### 7.1. Один dispatcher для таймера и немедленного запуска

```java
@Component
class AssignedRunDispatcher {
    private final WorkerIdentity self; // stable id + boot UUID
    private final RunExecutionRegistry registry;
    private final TaskExecutor executor;
    private final RunWorkTx tx;        // отдельный Spring bean
    private final RunWorker worker;

    @Scheduled(fixedDelayString = "${runtime.worker-poll-ms:1000}")
    void poll() {
        for (UUID runId : tx.findRunnableIds(self.workerId(), 100)) tryDispatch(runId);
    }

    void onWakeup(UUID runId) { tryDispatch(runId); }

    void tryDispatch(UUID runId) {
        if (!worker.admissionReady() || !tx.isAssignedTo(runId, self.workerId())) return;
        var slot = registry.tryReserve(runId); // SUBMITTED учитывается до execute()
        if (slot == null) return;
        try {
            executor.execute(() -> {
                try {
                    // Повторно проверяет status, owner, active/UNKNOWN ops и readiness.
                    var work = tx.beginNextWork(runId, self, slot.tickId());
                    if (work != null) worker.execute(work, slot.cancellation());
                } finally {
                    registry.markJavaBodyDone(slot);
                    worker.cleanupAndReleaseOrRetain(slot);
                }
            });
        } catch (RejectedExecutionException rejected) {
            registry.releaseUnstarted(slot); // durable CREATED/QUEUED/PENDING не меняются
        }
    }
}
```

`findRunnableIds` выбирает свои CREATED с PREPARE, QUEUED и WAITING_GATE с pending apply, WAITING_PUBLISH с pending publish; Stop обрабатывает отдельный control loop. Pending human command не может исполниться поверх `DRAINING/CLEANUP_REQUIRED/UNKNOWN`. Вызов `beginNextWork` идёт в короткой TX и не создаёт процесс. Все события после create/ready/answer/Gate finalization вызывают этот же путь; событие может потеряться, задублироваться или прийти до освобождения слота.

### 7.2. Подготовка с условной фиксацией готовности

```java
// Вне TX, под локальным слотом Run.
void prepareWorkspace(Work work, Cancellation cancel) {
    var manifest = workspace.reconcilePreparation(work.input(), cancel);
    workspace.requireCompleteAndDurable(manifest); // pinned SHA, skills, files, branches
    tx.commitWorkspaceReady(work.token(), manifest);
}

@Transactional
PreparationResult commitWorkspaceReady(WorkToken token, WorkspaceManifest manifest) {
    var run = runs.lock(token.runId());
    var op = operations.lock(token.operationId());
    requireOwnerAndExecutionToken(run, op, token);
    if (op.getStatus() == DONE) return storedPreparationResult(op); // unknown-commit replay
    if (run.getStatus() == STOPPING) return PreparationResult.STOP_REQUESTED;
    require(run.getStatus() == CREATED && op.acceptsPreparationResult());
    require(manifest.matches(run, op));
    repositories.recordAllBaseShas(manifest.repositories());
    run.setBaseHeadSha(manifest.primaryBaseSha());
    run.setWorkspaceReadyAt(clock.now());
    run.setWorkspaceManifestHash(manifest.hash());
    run.setStatus(QUEUED);
    operations.complete(op, manifest.result());
    operations.enqueueNext(run, AI_SPAN); // либо COMMAND/Gate для соответствующего Flow
    audit.workspaceReadyAndQueued(run, op);
    afterCommitWakeup(run.getId());
    return PreparationResult.READY;
}
```

Если TX отклонена из-за Stop, вызывающий код прекращает подготовку и отдаёт control loop подтверждение quiescence; он не вызывает «обычный» start и не ставит FAILED поверх STOPPING.

### 7.3. Сессия готова и сохранена до prompt

```java
// NOT_SUPPORTED. Жизнь одного span — try/finally вокруг всех смежных AI-нод.
void executeAiSpan(Work work, Cancellation cancel) {
    try (var process = acp.openOwnedProcess(work.token(), work.processConfig(), cancel)) {
        for (var node : consecutiveAiNodes(work)) {
            var plan = tx.reserveAttemptPlan(work.token(), node);
            // Resume Clarification имеет приоритет над isolated/new.
            var context = workspace.materializeAttempt(plan, cancel);
            var session = acp.openOrLoadSession(process, plan.sessionChoice(), context, cancel);
            var permit = tx.beginInvocation(work.token(), plan, session);
            if (!permit.accepted()) return; // например, Stop уже закоммичен
            // Нет HTTP-ретрая и нет создания новой сессии внутри этой операции.
            var outcome = acp.promptAndAwaitCompletion(process, permit, context, cancel);
            tx.commitAiOutcome(work.token(), permit.invocationId(), outcome);
            if (outcome.needsHuman() || !outcome.nextIsAi()) return;
        }
    } // graceful close -> TERM/KILL -> confirmed empty containment
    // Ошибка close сохраняет CLEANUP_REQUIRED; finally dispatcher не освобождает Run.
}

@Transactional
PromptPermit beginInvocation(WorkToken token, AttemptPlan plan, OpenSession session) {
    var run = runs.lock(token.runId());
    var op = operations.lock(token.operationId());
    requireOwnerAndExecutionToken(run, op, token);
    if (run.getStatus() == STOPPING) return PromptPermit.stop();
    requireStartableRunAndReadyWorkspace(run, op, plan);
    var attempt = attempts.startOrResumeExact(plan); // resume не увеличивает attempt_no
    attempt.setAgentSessionId(session.id());
    attempt.setStartedAtIfAbsent(clock.now());
    attempt.setStatus(NodeExecutionStatus.RUNNING);
    if (run.getAiSessionMode() == SHARED_RUN_SESSION) assignOrCheckRunSession(run, session.id());
    run.setStartedAtIfAbsent(clock.now());
    run.setStatus(RUNNING);
    var invocation = operations.appendPromptIntent(op, attempt, session, plan.promptHash());
    audit.invocationStarted(run, attempt, invocation);
    return PromptPermit.accept(invocation.getId(), session.id());
}
```

`PromptPermit` означает сохранённое разрешение, а не доказанный send. Stop, закоммиченный после выдачи permit, может состязаться с началом отправки. Control loop отменяет такой вызов; новые разрешения после Stop запрещены. На результате TX проверяет token и STOPPING заново; сохраняет факты эффекта, но не продвигает Flow поверх остановки. Поздний callback старого tick не может сохранить результат нового.

`reserveAttemptPlan` сохраняет точный выбранный attempt/checkpoint/session source без долгого I/O. Для новой попытки можно зарезервировать UUID/номер в операции и создать `NodeExecutionEntity` только в `beginInvocation`: существующий non-null `started_at` тогда не надо делать nullable. Для Clarification используется прежняя execution, checkpoint перед ней не создаётся повторно.

### 7.4. Принятие человеческой команды и применение владельцем

```java
@Transactional
AcceptedOperation acceptGateCommand(UUID gateId, GateCommand command, RequestKey key, User actor) {
    auth.requireCurrentAccess(gateId, actor); // также на replay
    var receipt = receipts.lockOrInsert(key.scope(gateId, actor), hashCanonical(command));
    if (receipt.isCompleted()) return receipt.originalAcceptance();
    var run = runs.lockByGateId(gateId);
    var gate = gates.lock(gateId);
    requireNotStoppingOrTerminal(run);
    requireCurrentOpenGate(run, gate, command.expectedGateId());
    requireNoPendingDecision(gate);
    requireExpectedContext(gate, command.context());
    // Только БД: selected messages/replies/slots, snapshot manifests, принятые bytes.
    var input = decisions.freezeFromDatabase(run, gate, command, actor);
    var op = operations.enqueueGateApply(run, gate, input);
    gate.reserve(op.getId()); // существующий payload intent, Gate @Version меняется
    var result = new AcceptedOperation(op.getId(), clock.now());
    audit.commandAccepted(run, gate, op, actor);
    receipts.complete(receipt, result); // acceptance и intent в одной TX
    afterCommitWakeup(run.getId());
    return result;
}

// Вне TX, только на owner worker, после завершения прежнего тика.
void applyGateOperation(Work work, Cancellation cancel) {
    var source = workspace.verifyFrozenSnapshot(work.input(), cancel); // пока read-only
    if (!source.matches()) { tx.markContextChanged(work.token(), source); return; }
    var applied = workspace.reconcileGateOperation(work.input(), work.id(), cancel);
    tx.commitGateOperation(work.token(), applied);
}

@Transactional
void commitGateOperation(WorkToken token, AppliedManifest applied) {
    var run = runs.lock(token.runId());
    var gate = gates.lockByOperation(token.operationId());
    var op = operations.lock(token.operationId());
    requireOwnerAndExecutionToken(run, op, token);
    if (op.getStatus() == DONE) return;
    if (run.getStatus() == STOPPING) { operations.cancelAfterQuiescence(op); return; }
    requireReservationAndExactInstance(gate, op);
    requireAppliedHashesAndPlanMatch(op, applied);
    artifacts.acceptVersionsFromAppliedOperation(op, applied);
    attempts.applyGateOutcomeAndLineChanges(op);
    gates.closeWithAcceptedDecision(gate, op);
    runs.queueAtAcceptedTarget(run, op);
    operations.complete(op, applied.result());
    audit.gateAndTransitionApplied(run, gate, op);
    afterCommitWakeup(run.getId());
}
```

Для Stop-пути `cancelAfterQuiescence` разрешён только когда вызывающий worker подтвердил конец файлового этапа; API не помечает работающую операцию завершённой. Повтор `acceptGateCommand` возвращает acceptance, а не входит в `applyGateOperation`. `commitGateOperation` проверяет сохранённую reservation, а не прежнюю клиентскую Gate version, изменившуюся при принятии. Замороженные параметры не пересчитываются по текущим комментариям.

Для Clarification answer файлового apply может не быть: короткая API-TX под теми же guards сохраняет answer/receipt и закрывает Q, ставит QUEUED на **ту же execution**, добавляет pending AI_SPAN. Existing DRAINING-токен прежнего хода остаётся занятым. Для comment/reply используется аналогичная короткая TX INSERT+receipt с принудительным повышением Gate version, без сравнения expected version.

### 7.5. Stop и recovery

```java
@Transactional
RunView requestStop(UUID runId, User actor) {
    var run = runs.lock(runId);
    auth.requireOperate(run, actor);
    if (run.getStatus() == STOPPING || run.getStatus().isTerminal()) return view(run);
    run.setStatus(STOPPING);
    operations.cancelPending(runId);
    gates.preventNewActionsAndCancelOpen(runId);
    audit.stopRequested(run, actor);
    afterCommitControlWakeup(runId);
    return view(run); // физическая остановка ещё не подтверждена
}

// Отдельный control executor, без DB-TX и без зависимости от runtime pool.
void reconcileStop(UUID runId) {
    registry.requestCancellation(runId);
    supervisor.stopAllOwnedExecutionProcesses(runId); // ACP, git, shell, publish
    if (!registry.javaBodyFinished(runId) || !supervisor.confirmEmpty(runId)) return;
    tx.finishCancellationIfStillStopping(runId);
    registry.releaseConfirmed(runId);
}

void recoverBeforeAdmission() {
    admission.close();
    identity.requireExclusiveWorkerAndPvc();
    // Сначала зафиксировать прерванные RUNNING как CRASHED; никаких новых эффектов.
    tx.markPreviousBootRunningRunsCrashed(identity.workerId());
    supervisor.reconcilePreviousBootsAndUntrackedLaunches(identity);
    // Каждый Run перечитывается под guard; STOPPING завершается только после cleanup.
    for (UUID id : tx.ownedRecoveryIds(identity.workerId())) tx.reconcilePersistedRun(id);
    admission.openForConfirmedRuns(); // не открывает Run с неподтверждённой очисткой
    dispatcher.poll();
}
```

Нормальное завершение процесса сверяет OS identity и убирает его из учёта **после** confirmed empty. Если JVM упала до DB cleanup TX, повтор reconciles тот же marker и завершает TX. Безопасность записи на PVC требует единственной живой incarnation одного worker; это предпосылка заданной конфигурации, а не следствие `worker_id` в SQL.

## 8. Изменения фронтенда

| Место | Что сохраняется | Изменение |
|---|---|---|
| Run/detail/console и общие status helpers | Текущая модель polling и timeline | Добавить STOPPING как активный статус, запрет повторного запуска/редактирования; CREATED показывает подготовку, QUEUED — ожидание/запуск сессии; время AI от started_at, отдельно preparation duration |
| Gate API/hooks | Existing точный retry и conflict handling | Долгие мутации возвращают operation handle; polling operation, а `onResolved` только после подтверждённого итогового Gate/Run; pending не показывается как успешное продолжение |
| Редактор rework | Manual draft и выбранные сообщения | Зафиксировать context token при открытии/явном refresh, передавать IDs+manual instruction, показывать канонический preview. Новые сообщения помечать новыми; не включать автоматически |
| Ответы/комментарии | Независимый append, receipt и сохранённый snippet | Не требовать expected_gate_version для append; хранить pending key/body отдельно от редактируемого draft; closed/pending Gate read-only, exact replay остаётся доступным |
| Conflict UI | Уже существующее перечитывание review/comments | Обновлять согласованный snapshot, сохранять draft/selection/артефакты, явно подтверждать новый context; различать IDEMPOTENCY_KEY_REUSED и pending операции |
| Clarification | Новый вид Gate | Показывать вопрос, AI node/attempt, ответ и его состояние. После отправки «сохранён, ждёт предыдущий ход», затем QUEUED/RUNNING той же E2 |
| Code/diff/log | Существующие компоненты workbench | Читать через owner API; различать worker unavailable, нет изменений и исторический snapshot. Старый snippet никогда не подсвечивает чужой текущий текст |
| Черновики | React state для текущей вкладки | Для заявленной сохранности после reload/navigation — draft store по actor/run/gate/root с ограничением объёма и явным удалением после принятия. Не переносить в G2 автоматически |

Русские и английские locale keys обновляются вместе. В обычном продуктном экране достаточно «Подготовка», «Ожидание агента», «Решение применяется», «Останавливается», «Нужна проверка результата». Tick IDs, PID/cgroup и boot UUID нужны только диагностике.

## 9. Что ещё нужно учесть

1. **Единственная incarnation worker.** Два StatefulSet в разных ЦОД могут иметь одинаковый ordinal; ID включает ЦОД/StatefulSet. Startup проверяет соответствие PVC сохранённой identity. Принудительное удаление StatefulSet pod может нарушить гарантию единственного процесса: нельзя одновременно оживить старый и новый worker с тем же ID. Локальный/PVC lock полезен только при известных свойствах filesystem; для разделённых узлов нужно инфраструктурное fencing, а не только DB token. [Kubernetes о force delete StatefulSet](https://kubernetes.io/docs/tasks/run-application/force-delete-stateful-set-pod/).
2. **Все пути к PVC должны иметь владельца.** Кроме сценариев выше это code editor, takeover local/IDE, Gate Ask, retry/recovery, checkpoint/snapshot, workspace cleanup, purge, user files, benchmark и scheduled launch. Иначе main flow будет закреплён, а побочный API продолжит писать чужой локальный диск. Synthetic assistant/model-probe процессы не должны попасть под cleanup Run по одному PID.
3. **Общий agent launch envelope внутри AI-хода.** Сейчас смена MCP fingerprint может пересоздать процесс. Для обязательного ИИ1→ИИ2 в P1 совместимость startup args/env/provider/MCP проверяется до запуска. Изменяемые per-node model/skills передаются сессии/контексту поддержанным provider способом. Несовместимая пара либо отклоняется при validation, либо требует явного изменения требования о границе хода. Нельзя молча выдать два процесса за один.
4. **Compaction и transport retry.** Текущий compaction пересоздаёт процесс внутри AI invocation и переотправляет prompt. При строгом «один процесс на ход» это нарушение. Минимальный режим требует compaction in-process; при необходимости restart сохраняется явная граница нового хода и безопасный checkpoint/continuation. Неизвестный эффект не разрешает автоматический replay. Замену процесса из-за сбоя нельзя скрывать как штатный один ход.
5. **Готовность provider history.** Наличие session ID не доказывает fsync истории. Проверяется фактический load после graceful stop и hard crash на нужной версии агента/bridge. Потерянная/нечитаемая сессия — явная ошибка resume, без молчаливого newSession. Очистка runtime/checkpoint не должна удалять session home или контекст, необходимый shared history.
6. **Stop имеет предел.** Удалённый Git server или shell-запрос могли уже принять эффект; остановка локального процесса не отменяет его. CANCELLED означает отсутствие дальнейшего локального исполнения, а не возврат remote-ветки назад. Timeline сохраняет подтверждённые и неизвестные эффекты. Stop после COMPLETED не отменяет завершённый Flow.
7. **Старт не обязательно AI.** Flow может начинаться командой или HUMAN_INPUT. Workspace всё равно проходит CREATED→QUEUED, ACP запускается только перед первой реально исполняемой AI-нодой. Открытие Gate без AI не тратит ACP slot.
8. **Публикация и PR.** Рекомендован сохранить текущий контракт PR: push/create → AWAITING_MERGE → COMPLETED после merge всех PR. Если требование пользователя понимает публикацию как открытие PR, это отдельное осознанное изменение, а не часть исправления concurrency. LOCAL завершает штатный terminal без внешней публикации.
9. **Недоступная БД и DC partition.** Stop нельзя обещать принятым без commit в primary. Worker при потере связи не выдаёт новые side-effect permits, пытается остановить текущий процесс; уже выданный эффект может остаться UNKNOWN. Чтения с lagging replica не подходят для resolve/replay решений. Единственная writable DB — предпосылка, два независимых primary не решаются этим проектом.
10. **Справедливость и нагрузка.** Локальные bounded pools, backoff на startup/session errors, дедлайны checkout/initialize/load/shutdown, очередь по возрасту в пределах worker; насыщенный ACP не должен блокировать COMMAND/Stop/Gate DB append. Существующие benchmark/assistant quotas сохраняются как локальные.
11. **Rollout и старые Run.** Перед включением owner-фильтра старые Run без worker_id нужно привязать к фактическому PVC; нельзя хешировать старый UUID и отправлять его на случайный worker. Нужен drain старого runtime, проверка существующих процессов, backfill и лишь затем NOT NULL/новый dispatcher. Смешанный rollout старого executor и нового DB-контракта небезопасен.
12. **Проверяемость восстановления.** Метрики по worker и операции: возраст CREATED/QUEUED/STOPPING, startup timeout, pending Gate apply, cleanup_required, orphan count, UNKNOWN effects. В аудит включаются operation/tick/attempt IDs и hashes, без токенов/секретов. Retention receipts должна быть не короче срока поддержанного retry; удалённый старый key не превращается в новую команду закрытому Gate.

## 10. Проверка проекта

Нужны тесты на PostgreSQL с двумя application contexts, общей БД и **разными временными workspace roots**. Два потока одного сервиса и один JVM-lock не моделируют разные API-pod. ОС-сценарии проверяются на Linux с тем supervisor/containment, который будет в pod.

| Набор | Обязательные проверки |
|---|---|
| Ownership и dispatch | Все шесть ID уникальны; чужой worker ни подбирает, ни recover, ни трогает PVC; timer/event/rejection дают один tick; accepted task до старта тоже удерживает слот |
| Workspace | CREATED весь checkout; all-repo ready/SHA/QUEUED одной TX; оба исхода lost commit; partial manifest; Stop во время checkout; remote branch сдвинулась между подготовкой и retry |
| ACP | Нет prompt до commit session/attempt/RUNNING; session ID у каждой попытки; isolated/shared; E2 clarification продолжает тот же ID/attempt; deadline STARTING; crash между spawn и PID; side effects UNKNOWN |
| Процессы | Thread done + alive child удерживает slot/capacity; parent died/child alive; concurrent fork during stop; process surviving JVM; PID reuse и namespace mismatch не убивают чужого; current tick не принят за orphan |
| Gate | H1/H2/H3/H9 на разных contexts; повтор pending/completed key; иной body; reservation не читает чужой PVC; результат+transition+audit одной TX; rejected command не создаёт даже временный файл |
| Discussion/context | H4–H6, оба порядка закрытия; replies не меняют cycle slot; два append сохраняются; повтор не повышает версию; comments меняют decision token; stale diff сохраняется как historical snapshot |
| HUMAN_INPUT | H7: winner A в БД и на PVC владельца, loser B не пишет; crash между файлами; frozen baseline validation при retry; Stop до/после apply TX |
| Recovery/publish | Каждая строка S5; owner-only startup; lost commit до/после prompt permit; stdout не доказывает идемпотентность; push old/new/другая ветка; multi-repo partial success; сохранение AWAITING_MERGE |
| Frontend | Stale context → conflict+fresh snapshot+draft+explicit reconfirm; polling не меняет editor token; exact unknown retry сохраняет key/body; G1≠G2; STOPPING продолжает polling; owner unavailable не выглядит пустым diff |

Практические команды и результаты существующих тестов, а также порядок будущих изменений записаны в [плане реализации](/Users/nick/IdeaProjects/hgsdlc/docs/superpowers/plans/2026-11-28-run-worker-execution.md). Новый runtime этим документом ещё не реализован.

## 11. Источники в текущем коде

Все ссылки относятся к исследованному checkout; номера обозначают начало существенного участка, не утверждение о единственной строке реализации.

- **C01**: [RunLifecycleService.prepareRun, user files и create](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java:289), [RunCreationFacade.afterCommit](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunCreationFacade.java:23), [createRun TX](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java:91).
- **C02**: [prepareStartLocked](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java:535), [markRunStarted](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java:187), [workspace bootstrap](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java:80).
- **C03**: [AcpCapacityScheduler](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCapacityScheduler.java:45), [dispatchQueuedRunStepLocked](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java:399), [markRunResumed](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java:225), [общая выборка QUEUED](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunJpaRepository.java:148).
- **C04**: [RunWorkflowLockService](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkflowLockService.java:16), [DebugWorkerEpochService](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/support/DebugWorkerEpochService.java:1), [RunStepService tick](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java:108).
- **C05**: [создание RUNNING attempt](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/NodeExecutionTxService.java:49), [executeNodeTurn и позднее assignAgentSession](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java:252), [session selection](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java:620), [ACP new/load/prompt](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpRuntimeAdapter.java:119).
- **C06**: [AcpProcessManager spawn/reuse](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java:131), [identity/marker](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java:572), [sweep tracked processes](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessSweeper.java:30), [launcher/history paths](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessLauncher.java:67).
- **C07**: [GateKind](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/domain/execution/GateKind.java:1), [openGate](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/GateTxService.java:70), [GateInstanceEntity](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/domain/execution/GateInstanceEntity.java:1), [RunStatus](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/domain/execution/RunStatus.java:5).
- **C08**: [completion contract и ограничения](/Users/nick/IdeaProjects/hgsdlc/docs/spec/execution/acp_runtime.md:21), [RunStepService STOP_UNCONFIRMED guard](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java:192), [текущий compaction с заменой процесса](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpRuntimeAdapter.java:255).
- **C09**: [reserveDirect/freezeIntent/executeReserved](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java:382), [receipt service](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateReviewRequestReceiptService.java:119), [REST выбор keyed path](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java:608), [recovery finalizer JVM scope](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationService.java:20).
- **C10**: [prepareRevisit перед commit](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RevisitOrchestrationService.java:209), [freezeRevisit с Git-read](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java:175), [commitGateReworkTransition](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java:670).
- **C11**: [submitInputLocked](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java:139), [запись файлов до решения](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateSubmissionValidator.java:72), [артефакт в отдельной TX](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/AuditTxService.java:86), [финальная TX](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java:408), [REST input без receipt](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java:592).
- **C12**: [startReview/decideGuarded](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateReviewService.java:73), [тест двух verdict по одной версии](/Users/nick/IdeaProjects/hgsdlc/backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewConcurrencyTest.java:35).
- **C13**: [comment/reply guards и отсутствие смены Gate version](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateReviewCommentService.java:72), [исторический diff намеренно не сравнивается с текущим](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateReviewCommentService.java:152), [Gate FOR SHARE/UPDATE](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/GateInstanceJpaRepository.java:20).
- **C14**: [серверная сборка instruction](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateReworkInstructionService.java:36), [useGate composition](/Users/nick/IdeaProjects/hgsdlc/frontend/src/domains/runtime/gate/hooks/useGate.ts:77), [выбор новых сообщений](/Users/nick/IdeaProjects/hgsdlc/frontend/src/domains/runtime/gate/hooks/useReworkComments.ts:31), [composeCommentReworkInstruction](/Users/nick/IdeaProjects/hgsdlc/frontend/src/domains/runtime/gate/model/reworkComments.ts:30).
- **C15**: [cancelRunLocked](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java:622), [cancel TX](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java:283), [shell cancellation polling](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/DefaultProcessExecutionAdapter.java:68).
- **C16**: [recoverActiveRuns/cleanupRecordedAcpProcesses](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java:719), [RuntimeRecoveryInitializer](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializer.java:25).
- **C17**: [terminal](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGateOrchestrationService.java:139), [WAITING_PUBLISH TX](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/PublishPipelineTxService.java:65), [PR ожидает merge](/Users/nick/IdeaProjects/hgsdlc/backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java:272).
- **C18**: [frontend ACTIVE_RUN_STATUSES](/Users/nick/IdeaProjects/hgsdlc/frontend/src/shared/lib/ACTIVE_RUN_STATUSES.ts:6), [gateApi key handling](/Users/nick/IdeaProjects/hgsdlc/frontend/src/domains/runtime/gate/api/gateApi.ts:75).
- **C19**: [useGateReview conflict/retry](/Users/nick/IdeaProjects/hgsdlc/frontend/src/domains/runtime/gate/hooks/useGateReview.ts:107), [comments pending/drafts](/Users/nick/IdeaProjects/hgsdlc/frontend/src/domains/runtime/gate/hooks/useGateReviewComments.ts:158), [исторический Gate и разрешения](/Users/nick/IdeaProjects/hgsdlc/frontend/src/domains/runtime/gate/hooks/useGateRun.ts:239).
