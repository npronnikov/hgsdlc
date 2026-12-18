# План реализации модуля Scheduler

## Краткое резюме

Выделяем доменный Gradle-модуль `backend/modules/scheduling` для глобальных и адресных бизнес-таймеров. Движок `db-scheduler` хранит расписания в общей PostgreSQL платформы, координирует реплики и восстанавливает прерванные вызовы. Модуль запускается внутри API (Control Plane) и standalone.

Это детализация шага 2 [плана Control Plane и Execution Plane](../2026-12-17-service-decomposition/plan.md). Восемь шагов сохраняют текущий календарный контракт, локальные очереди Worker и данные платформы. Основные риски — параллельная работа реплик, потеря ответа после фиксации бизнес-операции и совместимость H2.

## Архитектурные решения

- Scheduling владеет временем срабатывания, журналом, доставкой команды, её повтором и диагностикой результата. Локальные доменные use cases Control Plane выполняют глобальные операции над данными, Worker выполняет адресные задачи на своём workspace и управляет ACP-процессами.
- В качестве движка используем `com.github.kagkarlsson:db-scheduler` после проверки совместимости. Используются один каталог системных заданий, одна таблица `scheduled_tasks`, одна реализация планирования и история выполнения. [Документация db-scheduler](https://github.com/kagkarlsson/db-scheduler#how-it-works)
- Для глобальных заданий используются Java-интерфейсы доменов. Адресные бизнес-команды Worker доставляются через порт, который в split вызывает приватный HTTP, а в standalone — локальный адаптер. Получатель вызывает локальные Java use cases соответствующего домена и фиксирует результат в общей DB. Граница совпадает с [Java-контрактами исполнения](../2026-12-17-service-decomposition/plan.md#6-java-контракты-исполнения-и-локальные-события) основного плана.
- Получатель проверяет сохранённое поручение, допустимый тип задания, owner и incarnation. Проверки и фиксация результата выполняются транзакционными use cases непосредственно в JVM Worker, с его ограниченной DB-ролью. Приватный транспорт проверяет доверенный источник, допустимый вид команды и привязку к владельцу.
- `scheduled_tasks` хранит будущее выполнение и служебное состояние планировщика. Журнал исполнения хранит фактическую команду и итог обработчика, журнал доставки — компактные сведения об адресных HTTP-попытках. Бизнес-состояние принадлежит своим модулям.
- `RunScheduleService` остаётся источником бизнес-правил cron и overlap. `SKIP`, `QUEUE_ONE`, `START_ANYWAY`, проверка версии, UTC-окно, квитанция календаря и создание Run в одной транзакции сохраняются. [Дизайн расписаний](../../../spec/execution/run_schedule/design.md)
- Worker сохраняет резервное чтение своей очереди, heartbeat, локальные расписания управления процессами и ресурсами. Принятая работа продолжает исполняться при остановке Scheduling.

Механизмы SSE, PostgreSQL `LISTEN/NOTIFY`, локальная доставка событий, heartbeat клиентских соединений и восстановление подписок относятся к транспортной инфраструктуре Event Stream в Control Plane и работают независимо от состояния Scheduling; они не регистрируются в `db-scheduler`. Каждая API-реплика обслуживает свои SSE-соединения. Создание Run и другие бизнес-операции, инициированные Scheduler, публикуют события через те же доменные контракты фактического writer, что и обычные пользовательские команды (см. [событийную модель](../2026-12-17-service-decomposition/plan.md#81-событийная-модель-и-масштабирование-чтения)).

### Развёртывание

```mermaid
flowchart LR
    subgraph split["Split"]
        API["Control Plane × N / Scheduling"]
        W["Worker × N"]
        PG[(Общая PostgreSQL)]
        API -->|Приватные owner-команды| W
        API <--> PG
        W <-->|Данные исполнения| PG
    end
    subgraph combined["Standalone"]
        SS[Scheduling] -->|Java| SA[Control Plane]
        SS -->|Java| SW[Worker]
        SS <--> DB[(Общая БД)]
        SA <--> DB
        SW <-->|Данные исполнения| DB
    end
```

Split/cluster поддерживается на PostgreSQL; H2 используется для standalone и тестов. В split каждая реплика Control Plane содержит движок. Право подобрать конкретную запись системного расписания распределяется через общую таблицу. Воркер по-прежнему определяется владельцем Run или benchmark. Состояние каталога обслуживает Control Plane.

| Конфигурация | Движок Scheduling | Обработчики |
|---|---|---|
| `standalone` (PostgreSQL/H2), local, E2E | Встроен, включён по умолчанию | Java-вызовы доменов и Worker |
| `:api` + `:worker`, Compose/Kubernetes, PostgreSQL | Встроен в API, включён по умолчанию | Домены локально, Worker через owner transport |
| Временное отключение глобальных таймеров | `hgsdlc.scheduler.mode=disabled` | Локальные таймеры Worker активны |

Предлагаемая настройка `hgsdlc.scheduler.mode` принимает `embedded` (default для Control Plane и standalone) и `disabled` (режим обслуживания). Общий режим выбирается одинаково для всех API-реплик. Отдельная роль приложения и отдельная БД Scheduling не предусмотрены выбранной архитектурой.

### Инвентарь заданий

Текущие объявления и регистрации находятся в [SystemJobs.java](../../../../backend/core/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobs.java), [JobRegistry.java](../../../../backend/core/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/JobRegistry.java), [WorkerSystemJobs.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/worker/WorkerSystemJobs.java) и [WorkerRuntimeSchedule.java](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeSchedule.java).

| Текущее задание | Где определяется срок | Где выполняется | Действующий интервал по умолчанию |
|---|---|---|---|
| `run-schedule-dispatch` | Scheduler, один экземпляр на кластер | API | 30 с, первый через 10 с |
| `pr-queue` — PR Run | Scheduler, по одному экземпляру на worker | Worker-владелец | 30 с, первый через 20 с |
| `catalog-pr-queue` | Scheduler, один экземпляр на кластер | Catalog через локальный use case | 30 с, первый через 20 с |
| `benchmark-dispatch` — запуск и Gate | Scheduler, экземпляр на worker | Worker-владелец | 60 с, первый через 15 с |
| `benchmark-evidence` | Scheduler, экземпляр на worker | Worker-владелец | 30 с, первый через 18 с |
| `benchmark-judge` | Scheduler, экземпляр на worker | Worker-владелец | 30 с, первый через 22 с |
| `benchmark-judge` — публикация отчёта | Scheduler, отдельный `benchmark-report` на кластер | API | Те же 30/22 с |
| `worker-external-gate-poll` | Scheduler, экземпляр на worker | Worker-владелец | 30 с |
| `assistant-chat-expiry` | Scheduler, на кластер | API | Каждый час в HH:11 |
| `worker-metric-prune` | Scheduler, на кластер | API | Ежедневно в 04:00 |

Групповые `pr-queue` и `benchmark-judge` разделяются по области выполнения. Настройки исходного интервала и первого запуска переиспользуются для обоих обработчиков, включая действующие fallback-ключи. Публикации каталога уже перенесены в API по [плану каталога](../2026-12-17-api-catalog-lifecycle/plan.md). Переключение `catalog-pr-queue` отключает прежнюю регистрацию API и сохраняет один активный обработчик.

Следующие семь системных таймеров сохраняются в JVM Worker (и в worker-части standalone).

| Задание | Что обслуживает |
|---|---|
| `worker-heartbeat` | Регистрацию worker, сверку его настроек |
| `worker-run-queue` | Резервный подбор готовых Run, остановку по запросу оператора, задания обнаружения моделей |
| `acp-process-sweep` | Завершившиеся и простаивающие ACP-процессы |
| `acp-deferred-cleanup` | Повтор отложенной очистки ACP |
| `assistant-acp-session-sweep` | Простаивающие ACP-сессии ассистента |
| `workspace-cleanup-queue` | Локальный workspace и очередь его очистки |
| `server-metric-sample` | Замеры CPU и памяти данного worker |

Таймеры SSE, потоков Assistant, watchdog HTTP-чтения, timeouts и контроль локальных процессов остаются в транспортных адаптерах/исполняющем процессе. Существующие локальные настройки, их периодическая сверка и `ReplaceableJobSchedule` продолжают обслуживаться `JobRegistry`.

### Планирование, доставка и результат

Идентификаторы экземпляров `db-scheduler` имеют стабильное значение `global` или `worker:<workerId>`. Для каталога используется один глобальный экземпляр, вызывающий Catalog в Control Plane. Кластерное системное задание `scheduler-worker-sync` (предлагаемый default 10 с) сверяет регистрации, создаёт отсутствующие адресные экземпляры, приостанавливает их для недоступных worker и вновь допускает после появления готового поколения. Срок и номер incarnation читаются из реестра непосредственно перед вызовом. Готовность и допуск работы остаются проверками получателя.

```mermaid
sequenceDiagram
    participant D as db-scheduler
    participant B as PostgreSQL
    participant S as Scheduler
    participant A as API
    participant W as Worker
    D->>B: Подобрать наступившее задание
    D->>S: Выполнить invocationId
    S->>B: Сохранить поручение PENDING
    S->>A: execute(invocationId), run-schedule-dispatch
    Note over A: локальный Java-вызов Orchestration
    A->>B: Проверить поручение и принять исполнение
    A->>B: Run + owner + receipt + cursor (commit)
    A->>W: Wake конкретного Run (внутренний HTTP)
    W->>B: Проверить текущего владельца и готовность Run
    W-->>A: 202 Accepted
    A->>B: Итог поручения
    A-->>S: Статус и краткий итог выполнения
    S->>B: Завершить запись доставки
    D->>B: Следующий срок + новый invocationId
    Note over A,W: При потере wake Run виден в очереди Worker
```

Для `run-schedule-dispatch` callback подбирает сохранённые `next_fire_at`/`pending_fire_at`. Пропущенные во время простоя календарные окна обрабатываются согласно действующим правилам `RunScheduleService`. Периодический вызов Scheduler имеет собственный срок, отличный от пользовательского cron-окна Run.

Адресный бизнес-таймер доставляется по тому же контракту, но Scheduler вызывает соответствующий Worker. Для фиксированного интервала следующая постановка отсчитывается от завершения обработки поручения. Системные cron используют согласованную зону `hgsdlc.scheduler.zone` (по умолчанию зона существующего Spring-планировщика), очередное окно вычисляется после завершения; при длительном простое выполняется одна просроченная системная проверка с переходом к следующему будущему окну. Существующий callback Judge может поставить ACP-работу в пул, поэтому его завершение означает завершение подбора и постановки, а оценка benchmark отражается в собственном состоянии оценки.

Каждый логический вызов получает `invocationId`, сохраняемый в типизированном `task_data` вместе с версией DTO и исходным сроком. При повторе и восстановлении прерванного вызова он сохраняется. Новый идентификатор записывается вместе с новым сроком в операции персистентного перепланирования. Использовать stateful/custom recurring API библиотеки для такого перехода и проверить поведение именно выбранной версии. [Примеры stateful/custom-задач](https://github.com/kagkarlsson/db-scheduler#examples)

### Журнал исполнения и HTTP-доставки

Предлагаю сохранять факт вызова и его итог в БД. Причина — раздельное выполнение: сетевой timeout может произойти после фиксации результата на другой JVM. История нужна для восстановления и расследования отказов, а полный HTTP-body для этого избыточен.

```mermaid
erDiagram
    SCHEDULED_TASKS ||--o{ SCHEDULER_JOB_EXECUTIONS : "общее имя и instance, логическая связь"
    SCHEDULER_JOB_EXECUTIONS ||--o{ SCHEDULER_DELIVERY_ATTEMPTS : "попытки"
    SCHEDULED_TASKS {
        string task_name PK
        string task_instance PK
        timestamp execution_time
        binary task_data
        boolean picked
        timestamp last_heartbeat
        int version
    }
    SCHEDULER_JOB_EXECUTIONS {
        uuid invocation_id PK
        string job_name
        string instance_id
        timestamp scheduled_for
        string target_kind
        string worker_id
        uuid incarnation_id
        string state
        int attempt_generation
        timestamp started_at
        timestamp finished_at
        string result_code
        json result_summary
    }
    SCHEDULER_DELIVERY_ATTEMPTS {
        uuid id PK
        uuid invocation_id FK
        string action
        string target_id
        timestamp sent_at
        timestamp response_at
        int http_status
        string outcome
        string error_code
    }
```

`scheduled_tasks` использует DDL библиотеки. Связь со старой историей по имени и instance логическая, поэтому удаление расписания сохраняет завершённую историю до истечения retention.

- В `scheduler_job_executions` хранится типизированное поручение с состоянием `PENDING`, `RUNNING`, `SUCCEEDED`, `DEFERRED` или `FAILED`, время приёма/завершения, текущая попытка получателя, временная отметка её жизнеспособности и итоговые счётчики (например, `processed`, `created`, `skipped`, `failed`). Индекс — по `job_name`, `instance_id`, `scheduled_for`; первичный ключ — `invocation_id`.
- В `scheduler_delivery_attempts` хранится каждая HTTP-попытка, включая wake созданного Run при наличии parent invocation. Сохраняются действие, адресат/его поколение, correlation ID, время отправки/ответа, статус HTTP, тип результата и безопасный код ошибки. Для wake дополнительно `run_id`. Утрата ответа фиксируется как `UNKNOWN`; полный результат восстанавливается чтением поручения. Java-вызов отражается в записи самого поручения.
- Содержимое `result_summary` ограничено схемой конкретного задания, например числом подобранных работ. Даты, идентификаторы и классификация ошибок достаточны для диагностики. Сообщения ассистента, промпты, логи ACP, секреты адаптеров, HTTP-заголовки и произвольные тела ответа в журнале отсутствуют.
- Предлагаемый default хранения завершённых записей — 7 дней, настраивается через `hgsdlc.scheduler.history-retention-days`. Поручения с неопределённым исходом сохраняются до разрешения. Добавить одно глобальное задание `scheduler-history-prune` с порционным удалением завершённых записей и их попыток. Для проверки частоты и оценивания объёма использовать кластеры с двумя и несколькими воркерами; при 30-секундных заданиях история растёт линейно с числом владельцев.

```mermaid
stateDiagram-v2
    [*] --> PENDING: Создано поручение
    PENDING --> RUNNING: Получатель принял
    RUNNING --> SUCCEEDED: Результат зафиксирован
    RUNNING --> DEFERRED: Работа отложена по бизнес-правилу
    RUNNING --> FAILED: Ошибка завершила попытку
    RUNNING --> PENDING: Прерванный получатель, проверка fence
    PENDING --> PENDING: Недоступный адресат, повтор доставки
    SUCCEEDED --> [*]: Перепланирование
    DEFERRED --> [*]: Перепланирование
    FAILED --> [*]: Перепланирование после исчерпания повторов
```

`UNKNOWN` относится к отдельной попытке доставки. При повторе одного `invocationId` получатель возвращает ранее зафиксированный ответ или `202 RUNNING`. Получатель атомарно принимает поручение в короткой транзакции, защищает исполнение поколением попытки и проверяет его при защищённых записях. Утратившая допуск попытка завершает работу. Для API глобальный допуск проверяется в транзакции защищённого результата, для worker дополнительно сохраняются проверки owner/incarnation и писателя. При живом получателе повтор не создаёт вторую активную попытку. Срок восстановления долгого исполнения должен учитывать heartbeat получателя и состояние его собственного доменного claim.

---

## Шаги реализации

### Шаг 1 — Проверка db-scheduler и выделение модуля (medium)

**Цель** — подтвердить инфраструктурную совместимость и границы сборки до переноса таймеров.

**Файлы**

- `backend/settings.gradle.kts`, `backend/build.gradle.kts`, `backend/modules/scheduling/build.gradle.kts` — добавить модуль и разрешённые транзитивные зависимости в `verifyBackendModuleGraph`.
- `backend/api/build.gradle.kts`, `backend/standalone/build.gradle.kts` — добавить зависимость на Scheduler. Worker продолжает зависеть от `core`.
- `backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/` — выделить конфигурацию движка, каталог заданий и порт доставки. Общие DTO/порт адресных обработчиков размещаются в `core`.

```mermaid
flowchart TD
    ST[":standalone"] --> A[":api"]
    ST --> W[":worker"]
    ST --> S[":modules:scheduling"]
    ST --> C[":core"]
    A --> S
    A --> C
    S --> C
    W --> C
    S --> L[db-scheduler]
```

**Детали реализации**

- Проверить `db-scheduler` на Java 21, Spring Boot 3.3.0 и используемых JDBC-драйверах, закрепить проверенную стабильную версию. Начальная кандидатура — опубликованный релиз `com.github.kagkarlsson:db-scheduler:17.0.0` с явным Java builder и Spring-managed lifecycle. Spring Boot 3 starter также доступен, но явное создание движка здесь позволяет управлять `embedded/disabled`, H2-диалектом, временем запуска и тестовыми экземплярами. [Официальное подключение](https://github.com/kagkarlsson/db-scheduler#getting-started) · [Релиз 17.0.0](https://github.com/kagkarlsson/db-scheduler/releases/tag/v17.0.0)
- PostgreSQL входит в поддерживаемую матрицу библиотеки. H2 отсутствует в официальной матрице, поэтому сначала проверить generic polling, DDL H2 и при необходимости `JdbcCustomization` или UTC timestamp binding. E2E и standalone на H2 должны работать через тот же контракт. Если адаптация H2 окажется несовместимой, зафиксировать результат эксперимента и использовать ограниченный H2-адаптер поверх `JobRegistry` либо пересмотреть выбор зависимости до следующего этапа. [Матрица БД и настройки](https://github.com/kagkarlsson/db-scheduler#database-compatibility)
- Тестовый сценарий должен использовать два движка на одной PostgreSQL и доказать подбор единственной активной записи, реакцию на потерю процесса, сохранение `task_data` при dead execution, перепланирование, fixed delay после завершения и cron с явно заданной зоной. Проверить также запуск, перепланирование, сохранение task_data и перезапуск standalone на H2. Многорепличный кластер проверяется на PostgreSQL.
- Выбрать общий `SchedulerJobDefinition` с существующими именами `SystemJobs`, интервалами, областью действия, первым сроком и кодом обработчика. Для планировщика выделить собственный небольшой пул исполнения и опрос БД, например начальный polling interval 1 с и heartbeat 15 с с пределом 4 пропуска. Подтвердить задержку и число DB-запросов тестами; параметры остаются настраиваемыми.

**Зависит от** — нет зависимостей.

**Проверка** — `./gradlew :modules:scheduling:test :verifyBackendModuleGraph`, компиляция текущих ролей, минимальный тест на PostgreSQL и H2. Регистрации существующих бизнес-таймеров продолжают работать до этапа переключения.

### Шаг 2 — Схема БД, история и устойчивое исполнение (high)

**Цель** — обеспечить единую персистентную модель периода и результата исполнения.

**Файлы**

- `backend/core/src/main/resources/db/changelog/db.changelog-master.yaml` и новый changeset со следующим свободным номером после актуальных миграций (включая 149–151 переноса каталога) — таблица `scheduled_tasks` согласно закреплённой версии библиотеки, `scheduler_job_executions`, `scheduler_delivery_attempts`, индексы и миграция обеих схем.
- `backend/core/src/main/java/ru/hgd/sdlc/application/scheduling/` — команды, результат, статусы и контракты журнала. `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/scheduling/` — JDBC-реализации.
- `backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/` — преобразование каталога заданий в статические/динамические экземпляры и внешний callback; сверка актуальных worker; удаление завершённой истории.

**Детали реализации**

1. Использовать официальный DDL библиотеки для PostgreSQL, адаптировать типы H2 по результатам шага 1. Liquibase выполняется существующим API/standalone до запуска встроенного движка. Версию библиотеки и DDL обновлять вместе. [PostgreSQL DDL](https://github.com/kagkarlsson/db-scheduler/blob/v17.0.0/db-scheduler/src/test/resources/postgresql_tables.sql) · [Миграции версий](https://github.com/kagkarlsson/db-scheduler/blob/master/UPGRADING.md)
2. Сериализация `task_data` — версионированный компактный JSON с `jobName`, `instanceId`, `invocationId`, `scheduledFor`. Сохранение срока и следующего идентификатора выполняется одной операцией перепланирования. Использовать `scheduleIfNotExists` для первого создания. Сверка настроек сохраняет активное поручение и применяет новый интервал после его завершения. Применить имеющиеся ключи `runtime.scheduler.run-schedules.*`, `runtime.pr-queue.*` и `benchmark.*` с действующими fallback.
3. Реализовать команду `execute(invocationId, expectedTarget)` с атомарным принятием и результатом, доступным повторному получателю. В долгих scan-операциях обновлять признак жизнеспособности принятой попытки независимо от HTTP-соединения. Поколение попытки полагается в КЗ при записи её итога и при защищённых доменных изменениях. Использовать `TransactionTemplate`, короткие транзакции для допуска и результата, сетевые/файловые операции вне транзакции.
4. Реализовать обработку временного сбоя: краткий ограниченный backoff для повторной доставки того же invocation, опрос принятой операции при `202`, затем `DEFERRED` либо `FAILED` по политике задания и новый нормальный срок. Ошибка одной адресной задачи не блокирует остальные. Простой Scheduler приводит к подбору просроченных системных записей при восстановлении, а календарь Run повторно оценивает собственные сохранённые окна.
5. Ввести изначальные тесты упорядочивания блокировок и рестарта между коммитом результата и продвижением `scheduled_tasks`. У `db-scheduler` собственный commit завершения задачи, поэтому проверка повторного `invocationId` обязательна. [Ограничения db-scheduler](https://github.com/kagkarlsson/db-scheduler#things-to-note--gotchas)

**Зависит от** — шаг 1.

**Проверка** — `SchedulerJournalPostgresTest`, `SchedulerJournalH2Test`, `SchedulerRecoveryPostgresTest`: параллельное принятие одного ID, восстановление после падения, обе границы коммита, сохранение результата при утрате соединения, retention с незавершёнными записями. Проверить чистую установку и миграцию существующей БД, включая `:standalone:postgresMigrationTest`.

### Шаг 3 — Доменные и адресные обработчики (high)

**Цель** — дать Scheduler общий порт локального вызова домена или адресного вызова Worker.

**Файлы**

- `backend/core/src/main/java/ru/hgd/sdlc/application/scheduling/` — порт `ScheduledJobHandler`, компактные DTO результата и справочник допустимых операций.
- `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/` — композиция локальных обработчиков; `backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/scheduler/` — внутренние owner-контроллеры. `backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/transport/` — порт доставки и адаптеры; обработчик вызывает локальный транзакционный use case соответствующего домена.
- `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/SecurityConfig.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/worker/WorkerHttpConfiguration.java` — выделить контур внутренних endpoint Scheduler. Существующий [WorkerWakeEndpoint](../../../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerWakeEndpoint.java) и [WorkerHttpClient](../../../../backend/api/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerHttpClient.java) обслуживают обычные пользовательские запросы.
- `backend/core/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerRouteDirectory.java` — переиспользовать проверенный маршрут Worker; для внутреннего порта использовать адрес из реестра и согласованную настройку порта.

**Детали реализации**

| Endpoint | Контракт |
|---|---|
| `POST /internal/scheduler/executions/{invocationId}/execute` (Worker) | Получить существующее поручение из БД, проверить вид/адресат, атомарно принять и исполнить |
| `GET /internal/scheduler/executions/{invocationId}` (Worker) | Вернуть состояние принятого поручения и компактный итог |
| `POST /internal/scheduler/runs/{runId}/wake` (Worker) | Проверить владельца и текущую incarnation, разбудить уже сохранённую работу для Run |

- Предполагаемый внутренний порт — `8081`, настраиваемый для split. Основной HTTP-порт (`8080`) отвергает эти маршруты независимо от предоставленных заголовков. Standalone использует локальный Java-адаптер. В Compose порт доступен в приватной сети контейнеров, Nginx проксирует публичный порт API. В Kubernetes создать внутренний Service/port и NetworkPolicy с доступом от Control Plane, включая существующие сетевые правила БД и worker. Документировать требование доверенного внутреннего сетевого контура и проверить, что ingress его не публикует.
- HTTP transport передаёт `invocationId`, проверяет версию внутреннего протокола и допускает только доверенный Control Plane с проверяемым binding операции. DTO имеет фиксированный набор действий; адресат и бизнес-параметры читаются из общей БД и реестра через локальный use case. Worker фиксирует допуск и результат под тем же ключом в транзакции; DB grants ограничиваются адресными поручениями и необходимыми данными исполнения. Получатель сверяет `workerId` и `incarnationId`, готовность, допустимый тип задания и его текущее состояние. `404` для отсутствующего поручения, `409` для устаревшего поколения, `202` для принятой работы, `200` для законченного результата, `429/503` для отложенного допуска. Одинаковый ID с терминальным результатом возвращает сохранённый результат.
- Развести локальный вызов и сетевую доставку через один интерфейс, например `DeliveryResult deliver(JobInvocation invocation)`. Для локального вызова использовать тот же механизм приёма поручения. Долгие операции выполнять через ограниченный исполнитель адресата; `202` выдаётся после успешного сохранения и допуска выполнения. При переполнении пула освобождать допуск, чтобы Scheduler повторил вызов. Сетевой клиент имеет ограниченные connect/read timeout и отключённые redirect.
- После коммита нового планового Run вызывать системный wake текущего владельца. Текущий `WorkerHttpClient.send` рассчитан на пользователя и без пользовательской аутентификации возвращает `UNAVAILABLE`. Для Scheduler применять выделенный системный порт/адаптер с сохранением `RunWakeUseCase` after-commit и последующей проверкой `OwnedRunDispatcher`. При потере ответа действующий `worker-run-queue` подберёт работу по БД.

**Зависит от** — шаг 2.

**Проверка** — HTTP-тесты реальных ролей с API и Worker: вызов доверенного Control Plane с внутреннего порта, отклонение постороннего источника, ответ на повтор и утраченный ответ, отклонение неизвестного ID, неверного адресата, прежней incarnation и обращения к внутреннему маршруту через публичный порт. Проверить одновременные пользовательские wake/Stop, а также совместимость существующих RBAC-тестов `WorkerWakeEndpointTest`, `WorkerWakeRoutingTest`, `WorkerSplitOwnerHttpPostgresTest`.

### Шаг 4 — Перенос создания Run, очистки чатов и метрик в API (high)

**Цель** — перевести глобальные операции на Scheduler и убрать зависимость этих операций от лидера Worker.

**Файлы**

- `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerScheduleDispatchConfiguration.java`, `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/RoleRunScheduleConfiguration.java`, `backend/core/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java` — перенос диспетчера/регистрации в API, замена calendar leadership на fence принятого исполнения.
- `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/ScheduleLeadership.java`, `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/OwnedRunScheduleStateImpl.java` — граница проверки допущенного исполнителя и календарное время БД.
- `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobConfiguration.java`, `backend/core/src/main/java/ru/hgd/sdlc/application/assistant/service/AssistantChatService.java` — отделить регистрацию `assistant-chat-expiry` от общих бинов чата.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/serverstate/service/ServerMetricSamplerJob.java`, `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/serverstate/WorkerMetricSampleRepositoryImpl.java`, `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/ServerMetricPersistenceConfiguration.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerMetricOwnershipConfiguration.java` — отдельно локальная запись метрик и глобальное порционное удаление.

**Детали реализации**

1. API уже импортирует `RoleRunScheduleConfiguration`. Перенести туда границу подбора `RunScheduleDispatchJob`, использовать `RuntimeStartupAdmission` API (для standalone сохраняется допуск локального runtime), выбор срока PostgreSQL и действующие page/limit. Выполнять `dispatchOwnedDueSchedule` с текущим допущенным выполнением вместо `WorkerRegistrationSession` избранного лидера.
2. Сохранить порядок блокировок проекта, проверки допущенного Scheduler-вызова, регистраций принимающих Worker и записи расписания. В той же транзакции повторно проверить активность и версию расписания, `pending_fire_at`, eligibility и receipt исходного окна. При отсутствии совместимого READY-worker действующая ветка retry сохраняет окно до появления возможности создать Run. Ручной `trigger-now` продолжает использовать свою квитанцию и пользовательские права. Отдельно проверить паузу/удаление расписания пока внешний вызов готовит Run.
3. У `assistant-chat-expiry` оставить `AssistantChatService.sweepExpiredConversations` и существующий soft-delete по сроку хранения/сессии. Регистрация принадлежит Scheduler, локальный ACP sweep принадлежит Worker. Очередь очистки assistant workspace и текущие правила владельца сохраняются.
4. Вынести из `ServerMetricSamplerJob` глобальное удаление `worker_metric_samples`. API читает текущий retention из настройки и удаляет старые записи порциями с проверкой допуска на каждой транзакции. Worker по-прежнему применяет локальный интервал замера и пишет историю своего поколения. Сохранить исторический путь H2/legacy для fixtures и проверить отсутствие двойного удаления.
5. Переключать эти регистрации на новые обработчики в одном изменении сборки, сохраняя временное согласованное отключение старых таймеров на этапе перехода. Проверить контексты API без worker-бинов и worker с локальными метриками.

**Зависит от** — шаги 2 и 3.

**Проверка** — адаптировать `RunScheduleLeadershipPostgresTest`, `RunScheduleDispatchJobTest`, `RunCreationPostgresTest`, `RunScheduleDispatchJobLoggingTest`, `CalendarWorkerFixture` к API-владению календарём. Параллельное исполнение на двух API, падение выбранной API-реплики, отсутствие READY-workers, `SKIP/QUEUE_ONE/START_ANYWAY`, PAUSE/DELETE при подготовке и сохранение одного Run/receipt на исходное окно. Добавить проверки глобального expiry и prune на двух API-репликах и локального сбора метрик при остановке Scheduler.

### Шаг 5 — Бизнес-таймеры, требующие Worker (high)

**Цель** — перенести сроки срабатывания PR, benchmark и polling Gate, сохранив выполнение на владельце данных и локальную ёмкость пула.

**Файлы**

- `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/worker/WorkerSystemJobs.java`, `WorkerRuntimeSchedule.java`, `WorkerRuntimeTimersConfiguration.java` — разделить локальные регистрации и адресные обработчики.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/RunPrStateService.java`, `backend/worker/src/main/java/ru/hgd/sdlc/application/publication/PublicationPrPollService.java` — обработчики двух видов PR.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkDispatcher.java`, `OwnedBenchmarkGateDispatch.java`, `OwnedBenchmarkEvidenceService.java`, `OwnedBenchmarkJudge.java` — обработчики существующих выборок владельца.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkReportPublication.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerBenchmarkReportTimer.java`, `WorkerBenchmarkReportConfiguration.java` — выделить DB-only публикацию отчёта в API/core, заменить concrete `WorkerScheduleLeadership` общим fence вызова.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/externalgate/service/OwnedExternalGatePolling.java`, `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunWorkerQueueRepositoryImpl.java` — адресный обработчик наступившего Gate.

**Детали реализации**

1. Зарегистрировать экземпляр задания на конкретный `workerId`. При отсутствии свежей регистрации Scheduler отложит экземпляр. Для нового поколения проверять актуальный маршрут по `WorkerRouteDirectory`, на стороне Worker — incarnation и `acceptsWork()`/`RunActivityRegistry`. При перезапуске использовать тот же идентификатор экземпляра, а поручение прежнего поколения разрешить как отложенное и переоценить на текущем.
2. В `pr-queue` сохранить опрос `RunPrStateService.pollAwaitingMergeRuns` на владельце каждого Run. Для `catalog-pr-queue` подключить существующий `PublicationPrPollService` API через локальный use case Catalog. Сохранить его lease/recovery и действующий интервал; удалить старую регистрацию этого задания при переключении.
3. Для benchmark переиспользовать owner-выборки, существующие claim, writer permit, ACP-слоты, executor и блокировки. `benchmark-dispatch` сохраняет два callback (постановка кандидатов и Gate). `benchmark-judge` только подбирает задания Judge, выполнение ACP остаётся в пуле Worker. Разделить публикацию отчёта и Judge: отчёт вычисляется из сохранённых данных, API сериализует версию snapshot и сверяет текущий допуск в транзакции.
4. `OwnedExternalGatePolling` сделать адресным обработчиком. Сроки `next_poll_at`, `next_dispatch_at` и `deadline_at` остаются в БД. Опрос соблюдает `enterWhenIdle`, actual owner и текущее состояние Gate; при busy/timeout очередное срабатывание повторно читает актуальное состояние. Callback и deadline/retry через `worker-run-queue` сохраняют действующее поведение. При длинных scan ограничить batch и сохранять справедливость обхода, чтобы один медленный внешний сервис не блокировал таймеры других worker.
5. После переключения всех зависимых глобальных заданий удалить регистрации `WorkerScheduleDispatchConfiguration`, `WorkerScheduleLeadershipConfiguration`, `WorkerBenchmarkReportTimer` и зависимости глобального pruning от Worker. Поле `run_workers.schedule_leader` считать устаревшим, обнулить при миграции и сохранить на переходный период для совместимости чтения старых данных. Диагностику переключить на экземпляры Scheduler.
6. Сохранить `worker-heartbeat`, `worker-run-queue`, `acp-*`, `assistant-acp-session-sweep`, очистку workspace и локальные замеры в их существующих конфигурациях. События освобождения слота, ответ на Gate, ручной wake и последовательное исполнение тика используют действующую очередь. [План жизненного цикла тиков](../2026-12-16-run-tick-lifecycle/plan.md)

**Зависит от** — шаги 3 и 4. Использовать уже перенесённый обработчик `catalog-pr-queue` API.

**Проверка** — `WorkerBenchmarkPostgresTest`, `WorkerBenchmarkReportPostgresTest`, `ExternalGateOwnershipPostgresTest`, `ExternalGateJournalPostgresTest`, `OwnedExternalGateCallbackPostgresTest`, `ApiCatalogClusterPostgresTest`, `CatalogPublicationGuardPostgresTest`. Проверить два worker с разными Run, независимую частоту вызовов, старое поколение, неготовность, потери/повторы HTTP, однократное создание результата benchmark, сохранение порядка прохода и локального ACP-допуска.

### Шаг 6 — Встраивание в Control Plane и Standalone (medium)

**Цель** — подключить одну реализацию Scheduler ко всем штатным конфигурациям.

**Файлы**

- `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/api/ApiModuleConfiguration.java`, `backend/standalone/src/main/java/ru/hgd/sdlc/bootstrap/HgdSdlcApplication.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/worker/WorkerModuleConfiguration.java`, `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/ApplicationRole.java` — явные imports, lifecycle и роли.
- `backend/app-resources/application*.yml`, `backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/bootstrap/` — встроенная Spring-конфигурация и переключатель embedded/disabled.
- `deploy/backend.Dockerfile`, действующие Compose/Kubernetes manifests, `.gitverse/workflows/ci.yml`, `deploy/tests/verify-backend-jars.py` — включить модуль в API и standalone JAR, проверить отсутствие scheduler engine в worker-only JAR.

**Детали реализации**

- Lifecycle движка привязать к успешному завершению миграций и запуску API или standalone. Во время graceful shutdown остановить допуск новых поручений; активная запись восстанавливается другой репликой после завершения принятых операций либо проверки их состояния. Таймаут согласовать с текущими graceful shutdown и Kubernetes termination grace period.
- API-реплики регистрируют один и тот же каталог экземпляров в общей БД. Standalone импортирует только один экземпляр движка и локальные адаптеры. Worker содержит адресные обработчики и локальные таймеры.
- Согласованно переключать каждое задание: остановить его старую регистрацию, применить добавочные миграции, затем включить запись нового Scheduler. Для обслуживания можно использовать `disabled`. Откат — остановить новый источник и вернуть прежнюю регистрацию с сохранением бизнес-таблиц. Существующие `run_schedules`, Run, benchmark, Gate и chat сохраняются.

**Зависит от** — шагов 4 и 5.

**Проверка** — `:verifyBackendModuleGraph`, `:api:bootJar`, `:worker:bootJar`, `:standalone:bootJar`. Контекстные тесты `ApiModuleContextTest`, worker role tests, standalone contexts; добавить `SchedulerModuleContextTest` для embedded/disabled. Проверить одну регистрацию каждого задания в нужной конфигурации, готовность без READY-worker и недоступность приватных owner-маршрутов из публичного HTTP. Выполнить smoke штатных split и standalone конфигураций.

### Шаг 7 — Наблюдаемость, история и документация (medium)

**Цель** — показать реальное состояние Scheduler и отдельно локальные таймеры Worker.

**Файлы**

- `backend/api/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java`, `backend/core/src/main/java/ru/hgd/sdlc/domain/serverstate/SystemJobSchedule.java`, `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/JobRegistry.java` — дополнить диагностический контракт `/api/settings/jobs` данными Scheduler из общего хранилища и предоставить пагинированное чтение недавних выполнений по праву просмотра настроек.
- `frontend/src/domains/platform/settings/model/systemJobs.ts`, `api/settingsApi.ts`, `hooks/useSystemJobSchedules.ts`, `ui/SystemJobsSection.tsx` — показать место планирования, адресат, ближайший срок, последний результат, время, длительность и историю HTTP-попыток. В standalone локальные и глобальные задания отображать по их назначению.
- `frontend/src/domains/platform/settings/ui/WorkersTable.tsx`, `WorkerDetails.tsx`, `SettingsPage.monitoring.test.tsx`, `frontend/src/shared/i18n/locales/{ru,en}.json` — заменить отображение устаревшего worker schedule leader актуальным статусом Scheduler.
- `docs/spec/execution/run_schedule/{spec,design}.md`, `docs/spec/execution/run_lifecycle/worker-execution-design-v2.html`, спецификация нового Scheduler, `docs/onboarding/developer-onboarding.md`, `docs/user-guide/getting-started/`, `deploy/k8s*/README.md` — описать владение, встроенный режим, owner routing и recovery.

**Детали реализации**

- `JobRegistry.schedules()` продолжает показывать локальные таймеры. Глобальные сроки берутся из `scheduled_tasks`, итоги и состояние доставки — из истории БД. Классификация включает `scheduled`, `running`, `deferred`, `failed`, `offline`, фактический адресат, просрочку и открытую попытку. Любая реплика Control Plane может прочитать общий статус.
- Вывести компактную таблицу выполнений на экране фоновых задач с фильтром задания/адресата, количеством обработанных объектов, статусом, временем и деталями попыток. Сохранять существующее отображение cron/zone/interval. Статус HTTP `202` отображается как принятая работа. Ошибку или неопределённость доставки отличать от результата выполнения.
- Структурированное логирование по `invocation_id`, `job_name`, `instance_id`, `worker_id`, `incarnation_id`, `delivery_attempt_id`. Автоматическое удаление завершённой истории и индексы проверить на рабочем объёме. Для health показать работающий движок и время последнего успешного доступа к БД; при остановке движка Scheduling уже созданные Run продолжают обрабатываться.

**Зависит от** — шаг 6.

**Проверка** — `SettingsPage.monitoring.test.tsx`, API-тесты `/api/settings/jobs` и истории с проверкой RBAC, locale parity, `npm test`, `npm run typecheck`, `npm run lint`. Проверить историю на двух API-репликах, standalone и недоступном Worker, действующие настройки интервалов и сохранение результата после потери HTTP-ответа.

### Шаг 8 — Интеграционная и нагрузочная приёмка (high)

**Цель** — подтвердить эквивалентность бизнес-поведения и восстановление после отказов в настоящем кластере.

**Файлы**

- `backend/standalone/src/test/java/ru/hgd/sdlc/` — новые `SchedulerClusterPostgresTest`, `SchedulerSplitHttpPostgresTest`, `SchedulerHistoryRetentionPostgresTest` и обновление существующих интеграционных fixtures.
- `testing/e2e/` — при необходимости расширить сценарии Run Schedule и страницы мониторинга; запуск через существующий изолированный runner. `deploy/k8s-split/smoke/` — сценарии split и standalone.

**Проверки**

| Сценарий | Ожидаемый результат |
|---|---|
| Две API-реплики, два READY-worker, одно cron-окно | Единственная активная запись выполнения; один Run и одна квитанция на окно, назначение по текущему placement |
| API Scheduler погиб до создания Run | Другая реплика подбирает прерванную задачу; окно доступно до создания Run |
| API погиб после commit Run и до ответа/перепланирования | Повтор получает сохранённый результат или повторно сверяет receipt; Run существует один раз, replay не создаёт новое бизнес-событие |
| Потеря HTTP-ответа Worker, его обработчик завершился | История отправки показывает UNKNOWN, повтор получает итог ранее принятого поручения |
| Worker погиб во время RPC | Прежняя попытка утрачивает допуск; следующее поколение выполняет только актуальный порученный объём своей работы |
| Один Worker завис в Gate/SCM polling | Остальные Worker, Run-календарь, чат expiry и benchmark продолжают обслуживаться независимо |
| Ни одного READY-worker | API Scheduler продолжает работать; календарное окно с retryable ошибкой сохраняется; после появления Worker создаётся Run по сохранённому исходному сроку |
| `QUEUE_ONE`, pause/resume/delete, `SKIP`, `START_ANYWAY` | Поведение соответствует спецификации календаря и при повторной доставке |
| Scheduler остановлен на несколько интервалов | Уже созданные Run, ручной wake, Stop, heartbeat, метрики, очистка, ACP sweep и событийная доставка SSE продолжаются; бизнес-таймеры возобновляются после старта |
| Приостановка Scheduling через disabled и повторное включение | Существующие экземпляры и история сохраняются, отсутствует повторная первичная регистрация и дублирование Run |
| Смена интервала и рестарт API | Старая активная попытка корректно завершается, новый срок применяется один раз, zone/initial delay проверяются |
| Недоступен внешний Gate или webhook/SCM | Отказ отражён в истории без неконтролируемого повтора вызовов; действующие лимиты и правила Gate сохраняются |
| Истечение retention | Завершённые старые поручения и попытки удаляются порциями; активные и неопределённые поручения доступны |
| Запрос к internal endpoint через публичный API | Отклонён; доверенный внутренний запрос работает с валидным сохранённым поручением и проверенной привязкой к owner |
| Standalone с H2 и E2E | Те же действия через локальные Java-вызовы, дефолтный Scheduler запускается и пользовательское расписание работает |

**Зависит от** — шаги 1–7.

**Команды приёмки**

```sh
# backend/
./gradlew :verifyBackendModuleGraph :modules:scheduling:test
./gradlew test
./gradlew :standalone:postgresMigrationTest
./gradlew :api:bootJar :worker:bootJar :standalone:bootJar

# frontend/
npm test
npm run typecheck
npm run lint
npm run build

# Из корня репозитория после установки зависимостей E2E и подготовки Java 21 и HGSDLC_SECRET_STORE_ENCRYPTION_KEY
testing/e2e/scripts/run-local.sh
```

Запуск PostgreSQL-тестов выполнять с доступным Docker/Testcontainers. Для P0 выполнить реальные split Kubernetes/Compose сценарии выше на двух API и двух Worker, включая аварийное завершение scheduler JVM и отказ после commit. Сверять БД, текстовые журналы и состояние Run/воркеров, фиксировать результаты команд и классификацию каждого отказа. Для нагрузки проверить 1/2/10 воркеров, задержку планового запуска относительно срока, число scheduled/active команд и время DB polling, рост истории, доступность API и локальный ACP pool. Использовать существующие лимиты тестирования и реальные измерения для выбора параметров polling/heartbeat/executor.

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|---|---|---|---|
| H2 отличается от официально поддерживаемых диалектов db-scheduler | high | high | Первая техническая проверка на реальной H2-схеме, generic fetch/customization, совместимый контракт адаптера при необходимости |
| Сбой после бизнес-коммита и до обновления scheduled task | medium | high | Стабильный invocation ID, сохранённый ответ, доменная идемпотентность и тест границы commit |
| Одновременная работа старых таймеров и нового Scheduler при обновлении | medium | high | Согласованный cutover через режим обслуживания, проверка регистрации ролей и сброс старой лидерской метки |
| Недоступный worker порт или stale incarnation | medium | medium | Проверка актуальной регистрации при каждом допуске, независимое перепланирование адресных задач |
| Утрата HTTP-соединения оставляет выполняющуюся команду | high | high | Приём/результат в БД, повтор по invocation ID, fence поколения и heartbeat получателя |
| Долгая операция занимает Scheduler-поток | medium | high | Ограниченный executor, короткий ответ 202 и проверка результата, batch scan, независимые экземпляры на worker |
| Внутренний маршрут становится доступен публично | low | high | Отдельный connector/порт, route guard, private Service/NetworkPolicy, тест публичного порта и ingress |
| Изменение cron/zone меняет привычное время срабатывания | medium | medium | Сохранение действующих defaults и fallback, явная зона для общего Scheduler и тесты DST/смены настроек |
| Растёт история частых таймеров | high | medium | Минимальная схема итогов, короткий настраиваемый retention, порционное удаление и нагрузочная оценка |
| Пересечение с обязанностями Catalog и текущим планом тиков | medium | high | Единый каталог системных задач, одна регистрация PR каталога в Control Plane и существующий механизм локальной очереди Worker |

## Критические точки

- Совместимость библиотеки с PostgreSQL и H2, состояние task-data после dead execution и атомарное продвижение invocation проверяются до переноса первого производственного задания.
- Вызов бизнес-операции через HTTP возможен с одного и того же сохранённого поручения после отказа сети. Получатель должен сохранять итог и проверять поколение попытки. Создание Run дополнительно защищено существующей календарной квитанцией.
- Лидерство планировщика больше не привязано к доступности конкретного Worker. Удаление прежнего механизма происходит после перевода календаря, отчётов benchmark и pruning метрик.
- В split остаются проверки реального owner/incarnation на Worker. Остановка Scheduler сохраняет резервный подбор Run, управление локальными процессами и жизненный цикл чата ассистента.
- Доступ к owner-командам опирается на согласованный внутренний транспорт, проверяемую привязку участника и поручения, ограниченные маршруты и допустимый набор операций. Проверка публичного ingress входит в приёмку.

## Итоговые критерии готовности

- [x] `:modules:scheduling` существует как доменный Gradle-модуль, API и standalone запускают его по умолчанию; Worker сохраняет свои семь локальных системных таймеров.
- [x] Scheduling включён в существующие API и standalone JAR; выключение и повторное включение движка сохраняет историю, расписания и работоспособность локального Worker.
- [x] `db-scheduler` и схема DDL закреплённой версии проходят PostgreSQL/H2-проверки; подтверждено восстановление после падения реплики и сохранение идентичности поручения.
- [x] Адресные HTTP-вызовы Control Plane → Worker принимаются на приватном порту, проверяют доверенный источник, сохранённое поручение, назначение и поколение владельца.
- [x] Календарные Run, PR, benchmark, External Gate polling, expiry чатов и pruning метрик запускаются общим Scheduler; каждая операция имеет срок, назначение и фактический результат.
- [x] История содержит фактический запрос и ответ в компактном типизированном виде, фиксирует timeout/UNKNOWN, позволяет восстановить результат, очищается по установленному retention.
- [x] Повтор вызова, падение JVM и потеря HTTP wake сохраняют идемпотентность, корректный календарный курсор и обработку уже сохранённой работы.
- [x] Страница системных таймеров показывает реальные сроки и историю Scheduler и локальные задания выбранного Worker при всех способах развёртывания.
- [x] `./gradlew test`, модульный граф, PostgreSQL-миграции, сборки трёх JAR, frontend checks, изолированный E2E и split/standalone smoke пройдены; результаты и измеренные параметры приложены к реализации.
