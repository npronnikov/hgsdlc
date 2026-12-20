# План реализации — фоновые задачи и обслуживание платформы

## Краткое резюме

Перекомпоновать три раздела общесистемных настроек: «Фоновые задачи», «Обслуживание данных» и «Воркеры». Обеспечить единый каталог задач по назначению, диагностику экземпляров централизованного планировщика и локальных таймеров, переход к истории, а также понятный способ настройки каждой задачи с точными именами свойств конфигурации и переменных окружения. Реализация состоит из восьми шагов. Первый шаг (шаг 0) отменяет выборочный запуск задач Scheduler через production-конфигурацию, сохраняя изоляцию интеграционных тестов, и добавляет управляемый срок хранения истории планировщика в существующий runtime settings API. Главный риск — смешать состояние глобальной задачи, адресного поручения и локального таймера или показать догадку как фактическое состояние.

## Архитектурные решения

- **Граница изменения** — перекомпоновка в `frontend/`, тесты, пользовательская документация и два согласованных backend-изменения: исключить production-свойство `hgsdlc.scheduler.jobs` (`HGSDLC_SCHEDULER_JOBS`), добавить политику `scheduler_history_retention_days` в существующий runtime settings API. Сохранить остальные REST-контракты, схему БД, интервалы, бизнес-механизмы выполнения и права. Управление расписаниями через UI ограничить существующими полями runtime settings и новой политикой хранения истории планировщика. Новые API для запуска, приостановки, изменения системных интервалов и чтения локального журнала исполнения в этот план не входят.
- **Обязательные централизованные задачи** — включённый production Scheduler всегда регистрирует `EnumSet.allOf(SchedulerJobName.class)`, в том числе `scheduler-worker-sync`. Предельный набор для отдельных интеграционных тестов задаётся типизированной тестовой конфигурацией из `src/test/java`. Сохраняется общий переключатель Scheduler для режима обслуживания `hgsdlc.scheduler.enabled`. UI не предлагает выключение отдельных заданий и не показывает удалённый параметр в качестве действующего.
- **Единый каталог** — типизированное описание назначений, источников расписания и способов настройки в модели settings. Для текущих типов задач в каталоге должно быть 19 записей (14 Scheduler и 5 локальных таймеров Worker). Отображать также неизвестные идентификаторы из ответов API, если в более новой версии появится дополнительная задача. Каталог описывает возможности, реальные интервалы и состояния получаются из действующих регистраций.
- **Область исполнения** — задачу планирует Scheduler с глобальным экземпляром либо экземпляром на каждом воркере, или её запускает локальный таймер. «Все задачи» показывает общую картину, конкретный воркер — адресные задания и его локальные таймеры. Глобальные задачи Control Plane доступны отдельным фильтром. Worker Solo — отображаемое имя `worker_solo`, его данные проходят по тем же правилам.
- **Наблюдаемость** — обычная таблица показывает назначение, область, механизм, расписание, состояние и способ изменения. Следующий срок, последний результат, длительность, просрочку, экземпляр и HTTP-доставку показывать в подробностях с сохранением доступной диагностики. В standalone доставка может выполняться внутри процесса. После выбора задачи можно открыть её историю. Локальный реестр возвращает только расписание, поэтому история и результат локального исполнения в этой версии недоступны.
- **Срок хранения истории планировщика** — в «Обслуживании данных» отдельное редактируемое поле в днях. Сейчас источник ENV `HGSDLC_SCHEDULER_HISTORY_RETENTION_DAYS` / property `hgsdlc.scheduler.history-retention-days`, default 7, минимум 1. Цель — одно действующее значение `runtime.scheduler_history_retention_days` в `system_settings`, читаемое Scheduler при очистке и доступное через текущий endpoint runtime settings. Интервал запуска очистки истории при этом не меняется.
- **Настройки** — для настраиваемых через UI задач ссылка ведёт к соответствующему блоку общей формы обслуживания. Для deployment-настроек показать свойство, ENV при наличии, значение по умолчанию, роль приложения, единицы и связанные параметры. Для внутренних значений БД явно назвать их ключ и отсутствие текущего редактора. Для фиксированных интервалов показать факт фиксации в коде. Сохранить общую форму с шестью существующими редактируемыми полями, добавить седьмое — срок хранения истории планировщика. Сохранить частичный контракт обновления runtime settings.
- **Адресация интерфейса** — сохранить `section=background-jobs`, `section=cleanup-metrics` и `section=workers`, изменив видимые названия. Поддержать глубокие ссылки с `job`, `worker`, `view=history` у фоновых задач и `focus=workspace|metrics|history` у обслуживания. При обычном выборе воркера и вкладки его карточки оставить существующее локальное состояние. Параметры, относящиеся к другим разделам, удалять при обычной навигации между разделами, сохраняя посторонние параметры, например `source=project`.

## Целевая структура

| Раздел | Содержание |
| --- | --- |
| Фоновые задачи | Состояние Scheduler, каталог всех задач по группам, фильтры, подробности конкретного задания, вкладка «История планировщика» |
| Обслуживание данных | Общие политики workspace и метрик, ссылки на связанные задачи, общий журнал очистки, настраиваемый срок хранения истории планировщика, самостоятельное действие «Удалить запуски по дате» |
| Воркеры | Существующая таблица и детали. Вкладки «Обзор», «Метрики», «Фоновые задачи», «Журнал очистки», «Логи приложения» (с текущими правами), история восстановления |

### Используемые контракты

| API | Данные и назначение |
| --- | --- |
| `GET /api/runtime/server-state/workers` | Каталог воркеров, online/state, `incarnation_id`, `scheduler_embedded`. Имена и выбор экземпляра |
| `GET /api/settings/jobs[?worker_id=…]` | Состояние общего Scheduler со всеми адресатами, `local` текущего процесса, наблюдение `worker` для запрошенного доступного воркера. Отдельно проверять идентификатор и инкарнацию наблюдения |
| `GET /api/settings/jobs/history` | История только Scheduler, серверные фильтры `job_name`, `worker_id`, `state`, пагинация `offset`/`limit` |
| `GET /api/settings/jobs/history/{invocationId}/deliveries` | Попытки доставки конкретного исполнения |
| `GET/PUT /api/settings/runtime` | Существующие шесть полей обслуживания `disk_min_free_gb`, `workspace_retention_days_terminal`, `workspace_retention_days_active`, `workspace_cleanup_cron`, `server_metric_interval_seconds`, `server_metric_retention_days`, плюс новое поле `scheduler_history_retention_days` (additive) |
| `GET /api/runtime/workspace-cleanup/log[?worker_id=…]` | Журнал очистки рабочих пространств из БД, доступен и для offline worker |
| `POST /api/runs/purge` | Существующее удаление Run по выбранной дате с опцией включения защищённых Run бенчмарков |
| `GET /api/runtime/server-state/metrics` | Графики CPU/RAM конкретного воркера, используются без изменения контракта |

Фронтенд не получает фактическое содержимое `application.yml`, ENV, список внутренних DB-настроек или результаты выполнения локальных таймеров. Источник настройки и дефолт можно документировать в каталоге на основе существующего backend-кода и нового обязательного состава задач. Текущие значения показывать только по данным API. Отсутствие наблюдения означает «Нет данных», «Не зарегистрировано» или «Не наблюдается» в зависимости от доступного ответа, а не ошибку исполнения либо выключенный пользователем таймер. Для Scheduler различать отключённый модуль, недоступное хранилище и активный модуль с отсутствующей регистрацией.

## Инвентарь задач и параметров

Интервалы и параметры проверены по `SchedulerJobName`, `SchedulerJobCatalog`, `SchedulerTimingDefaults`, `SchedulerRuntimeConfiguration`, `SystemJobs`, `WorkerRuntimeSchedule`, `WorkerWorkspaceCleanupConfiguration`, `ApiSchedulerDomainConfiguration` и `backend/app-resources/application.yml` текущей рабочей копии. В таблице приведены значения по умолчанию. Сами интервалы для конкретной установки берутся из API. Обозначение «БД» означает внутреннюю системную настройку, «UI» — уже доступное редактируемое поле, «Deployment» — свойство Spring/ENV. Для fixed delay период считается после окончания предыдущего выполнения.

### Состав Scheduler

Общие параметры, показываемые один раз во вкладке диагностики Scheduler и доступные по ссылке из каждой централизованной задачи:

| Назначение | Свойство | ENV | По умолчанию |
| --- | --- | --- | --- |
| Включение Scheduler | `hgsdlc.scheduler.enabled` | `HGSDLC_SCHEDULER_ENABLED` | `true` у API/standalone entry point |
| Часовой пояс cron Scheduler | `hgsdlc.scheduler.zone` | `HGSDLC_SCHEDULER_ZONE` | Часовой пояс JVM |

Параметры применяются к Control Plane/standalone и одинаково задаются у всех его реплик. Все 14 типов обязательны и регистрируются автоматически при включённом Scheduler. У каждого задания остаётся стабильный технический идентификатор для диагностики и истории. Отдельных переключателей включения каждого задания нет. Список активных экземпляров расписаний поступает из API и может зависеть от наличия зарегистрированных воркеров. Параметры задаёт оператор при развёртывании, для применения изменения deployment-конфигурации требуется перезапуск соответствующих процессов.

### Задачи централизованного Scheduler (14)

| Группа / задача | Исполнение | Период / первый запуск | Как настроить период и параметры |
| --- | --- | --- | --- |
| Выполнение Run / `run-schedule-dispatch` | GLOBAL | 30 с / 10 с | `runtime.scheduler.run-schedules.dispatch-interval-ms` (`RUN_SCHEDULE_DISPATCH_INTERVAL_MS`), `runtime.scheduler.run-schedules.dispatch-initial-delay-ms` (`RUN_SCHEDULE_DISPATCH_INITIAL_DELAY_MS`). Пользовательское расписание конкретного Run настраивается отдельно в календаре Run |
| Выполнение Run / `pr-queue` | WORKER | 30 с / 20 с | `runtime.pr-queue.interval-ms` (`RUNTIME_PR_QUEUE_INTERVAL_MS`), `runtime.pr-queue.initial-delay-ms` (`RUNTIME_PR_QUEUE_INITIAL_DELAY_MS`) |
| Выполнение Run / `worker-external-gate-poll` | WORKER | 30 с / сразу | Фиксированный период `ExternalGateProperties.POLL_INTERVAL`. Отдельного параметра интервала нет |
| Бенчмарки / `benchmark-dispatch` | WORKER | 60 с / 15 с | `benchmark.dispatch-interval-ms` (`BENCHMARK_DISPATCH_INTERVAL_MS`), `benchmark.dispatch-initial-delay-ms` (`BENCHMARK_DISPATCH_INITIAL_DELAY_MS`) |
| Бенчмарки / `benchmark-evidence` | WORKER | 30 с / 18 с | `benchmark.evidence-interval-ms` (`BENCHMARK_EVIDENCE_INTERVAL_MS`), `benchmark.evidence-initial-delay-ms` (`BENCHMARK_EVIDENCE_INITIAL_DELAY_MS`) |
| Бенчмарки / `benchmark-judge` | WORKER | 30 с / 22 с | `benchmark.judge-interval-ms` (`BENCHMARK_JUDGE_INTERVAL_MS`), `benchmark.judge-initial-delay-ms` (`BENCHMARK_JUDGE_INITIAL_DELAY_MS`) |
| Бенчмарки / `benchmark-report` | GLOBAL | 30 с / 22 с | Те же `benchmark.judge-interval-ms` (`BENCHMARK_JUDGE_INTERVAL_MS`) и `benchmark.judge-initial-delay-ms` (`BENCHMARK_JUDGE_INITIAL_DELAY_MS`). Показать, что параметры общие с `benchmark-judge` |
| Сервисы платформы / `catalog-pr-queue` | GLOBAL | 30 с / 20 с | Те же `runtime.pr-queue.interval-ms` (`RUNTIME_PR_QUEUE_INTERVAL_MS`) и `runtime.pr-queue.initial-delay-ms` (`RUNTIME_PR_QUEUE_INITIAL_DELAY_MS`). Показать связь с `pr-queue` |
| Сервисы платформы / `notification-delivery` | GLOBAL | 10 с / сразу | `hgsdlc.notifications.delivery-interval` (`HGSDLC_NOTIFICATIONS_DELIVERY_INTERVAL`), тип duration, например `10s` |
| Сервисы платформы / `assistant-chat-expiry` | GLOBAL | Каждый час в HH:11 | Cron фиксирован. Хранение чатов `assistant.chat.retention-days` (`ASSISTANT_CHAT_RETENTIONDAYS`, Spring Boot binding), по умолчанию 30 дней. `0` отменяет удаление по сроку хранения, истечение сессии по-прежнему проверяется |
| Работа воркеров / `scheduler-worker-sync` | GLOBAL | 10 с / сразу | `hgsdlc.scheduler.worker-sync-interval` (`HGSDLC_SCHEDULER_WORKER_SYNC_INTERVAL`), duration |
| Обслуживание данных / `worker-metric-prune` | GLOBAL | Ежедневно в 04:00 | Cron фиксирован. UI — `server_metric_retention_days`, DB — `runtime.server_metric_retention_days`, по умолчанию 7 дней |
| Обслуживание данных / `idempotency-prune` | GLOBAL | Каждый час в HH:00 | Cron и хранение завершённых квитанций 24 часа фиксированы в коде |
| Обслуживание данных / `scheduler-history-prune` | GLOBAL | 1 ч / 1 мин | `hgsdlc.scheduler.history-prune-interval` (`HGSDLC_SCHEDULER_HISTORY_PRUNE_INTERVAL`, duration), текущий `hgsdlc.scheduler.history-retention-days` (`HGSDLC_SCHEDULER_HISTORY_RETENTION_DAYS`, 7 дней, минимум 1) переносится в UI/БД `scheduler_history_retention_days` (`runtime.scheduler_history_retention_days`) |

Для `pr-queue` / `catalog-pr-queue` существуют fallback-свойства `runtime.pr-state-poll-interval-ms` (`RUNTIME_PR_STATE_POLL_INTERVAL_MS`), `runtime.pr-state-poll-initial-delay-ms` (`RUNTIME_PR_STATE_POLL_INITIAL_DELAY_MS`). Для `run-schedule-dispatch` существуют fallback-свойства `runtime.schedule.dispatch-interval-ms` (`RUNTIME_SCHEDULE_DISPATCH_INTERVAL_MS`), `runtime.schedule.dispatch-initial-delay-ms` (`RUNTIME_SCHEDULE_DISPATCH_INITIAL_DELAY_MS`), при этом основной ключ из общего `application.yml` уже имеет default/env alias. Приоритет основного ключа отразить в технических подробностях без дублирования редакторов.

### Локальные таймеры Worker (5)

| Группа / задача | Период | Как настроить |
| --- | --- | --- |
| Выполнение Run / `worker-run-queue` | 30 с после завершения | БД `runtime.worker.queue-poll-interval`, duration. Публичный runtime API не содержит редактора этого поля |
| Работа воркеров / `worker-heartbeat` | 60 с после завершения | БД `runtime.worker.heartbeat-interval`. Действующий fallback — DB `runtime.worker.settings-poll-interval` или deployment `hgsdlc.worker.settings-poll-interval` (`HGSDLC_WORKER_SETTINGS_POLL_INTERVAL`), ограниченный базовыми 60 с. Показывать отдельно от heartbeat самого Scheduler |
| Работа воркеров / `acp-deferred-cleanup` | 60 с / 60 с | Фиксированные интервалы в `SystemJobs`. Отдельного ENV для периодичности нет |
| Обслуживание данных / `workspace-cleanup-queue` | Cron ежедневно в 03:00 | UI/БД `workspace_cleanup_cron` (`runtime.workspace_cleanup_cron`), порог `disk_min_free_gb`, сроки `workspace_retention_days_terminal`, `workspace_retention_days_active`. Deployment-флаг `hgsdlc.worker.cleanup-enabled` (`HGSDLC_WORKER_CLEANUP_ENABLED`, default `true`) управляет регистрацией локальной очистки на Worker/standalone |
| Обслуживание данных / `server-metric-sample` | Каждые 10 с, первый сразу | UI/БД `server_metric_interval_seconds` (`runtime.server_metric_interval_seconds`). Частота применяется по действующей сверке настроек воркера. Отдельного deployment-флага включения нет в текущей регистрации `WorkerMetricSamplingConfiguration` |

Для прямых Spring Environment properties приведены проверяемые имена ENV (дополнительные преобразования Spring допустимы). Имена `RUN_SCHEDULE_DISPATCH_*` напрямую заданы в `application.yml`, форма `ASSISTANT_CHAT_RETENTIONDAYS` соответствует binding `@ConfigurationProperties`. Проверка на локальных Spring 6.1.8 / Boot 3.3.0 с синтетическим источником ENV подтвердила преобразование для настроек Scheduler, очистки Worker, PR, judge, уведомлений и binding срока хранения чатов. Не показывать секреты, полные содержимые ENV или значение конфигурационной переменной, если API его не возвращает.

## Шаги реализации

Все пути к frontend-файлам ниже относительны корню репозитория, `settings/` означает `frontend/src/domains/platform/settings/`. Backend-шаг 0 завершается целевыми Gradle-проверками. Каждый из шагов 1–7 завершается проходом соответствующих тестов и `npm run typecheck` из `frontend/`.

### Шаг 0 — Обязательная регистрация Scheduler и изоляция тестов (medium)

**Цель** — исключить возможность отключить отдельные обязательные задачи через конфигурацию production и сохранить точные сценарии существующих изолированных тестов.

**Файлы**

- `backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/SchedulerRuntimeConfiguration.java` — исключить чтение `hgsdlc.scheduler.jobs`, заменить выбор из ENV полным enum и оставить проверку наличия глобальных обработчиков.
- `backend/modules/scheduling/src/test/java/ru/hgd/sdlc/scheduler/SchedulerRuntimeConfigurationTest.java` — заменить property-based тесты типизированным выбором, проверить регистрацию всех production-задач, игнорирование прежнего свойства и ENV, отклонение неполной конфигурации обработчиков.
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/TestSchedulerJobSelectionConfiguration.java` (новый) — test-only `@TestConfiguration`, создающая выбранный набор работ для каждого подключившего её тестового контекста.
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/ApiRoleContextTest.java`, `StandaloneCompositionContractTest.java`, `OwnedStandaloneRuntimePostgresTest.java` в том же каталоге — подключить тестовую конфигурацию и сохранить исходные наборы задач.
- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/notifications/NotificationSchedulerPostgresTest.java` — сохранить изоляцию `notification-delivery`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/GateRoleReviewRuntimeIntegrationTest.java`, `RunCreationPostgresTest.java`, `RunScheduleFailoverPostgresTest.java`, `RunScheduleSchedulerPostgresTest.java`, `WorkerObservabilityPostgresTest.java` в том же каталоге — перенести выбор задач в тестовый механизм. У `WorkerObservabilityPostgresTest` подключить тестовый источник в `startApi` через `.sources(TestSchedulerJobSelectionConfiguration.class)` и передавать свойство выбора только в нужных сценариях. Обычные контексты без выбора сохраняют полный набор при включённом Scheduler.
- `docs/spec/architecture/control-plane-execution-plane.md` — актуализировать гарантию полного состава и актуальную инструкцию обновления `idempotency-prune` без production allowlist. Исторические планы и журналы приёмки архивных изменений оставить как свидетельство прежнего поведения.

**Детали реализации**

- [ ] Удалить из production-фабрики `Environment.getProperty("hgsdlc.scheduler.jobs", ...)`, разбор CSV и импорт `Arrays`/`Collectors`, если больше не используются. Обязательное условие — любой новый член `SchedulerJobName` автоматически входит в штатный набор. Сохранить `SchedulerEngine` с существующим параметром `Set<SchedulerJobName>`, чтобы низкоуровневые тесты восстановления по-прежнему могли создавать минимальный движок напрямую.
- [ ] Использовать небольшой типизированный способ передачи состава в фабрику. Например, вложенный открытый record `SchedulerRuntimeConfiguration.SchedulerJobSelection(Set<SchedulerJobName> jobs)` с defensive copy (`Set.copyOf(jobs)`), штатный Spring bean `schedulerJobSelection()` возвращает `EnumSet.allOf(SchedulerJobName.class)`. Engine-фабрика получает `SchedulerJobSelection` отдельным аргументом. Production не читает ENV для этого выбора и не имеет `@Profile`-ветки, позволяющей его переопределять свойствами. Тестовый `@Primary` bean возвращает набор из test-only класса. Не создавать общий публичный API для динамического управления задачами.
- [ ] Сохранить проверку зависимости `scheduler-worker-sync` для произвольного типизированного набора в фабрике и проверку глобальных handlers. Текст ошибки должен описывать переданный набор, без ссылки на удалённое production-свойство. В штатном наборе зависимость всегда удовлетворена автоматически. Для production при отсутствии обязательного глобального handler запуск отклоняется до инициализации Scheduler.
- [ ] Реализовать `TestSchedulerJobSelectionConfiguration` только под `src/test/java`, с `@TestConfiguration(proxyBeanMethods = false)` и `@Primary`. Для компактности существующих тестов принимать `test.scheduler.jobs` (CSV) непосредственно в тестовом классе, разбирать через `SchedulerJobName.of(id.trim())`. При отсутствии тестового свойства возвращать полный enum. Подключать класс явно `@Import` у тестов с `@SpringBootTest` или через `SpringApplicationBuilder.sources` у программно создаваемых контекстов. Не добавлять `test.scheduler.jobs` в production YAML, runtime JAR, документацию конфигурации или UI.
- [ ] Перенести все девять существующих потребителей выбора в standalone tests. Сохранить точные прежние списки: набор одной задачи для календаря, уведомлений, метрик или идемпотентности; `run-schedule-dispatch,assistant-chat-expiry,catalog-pr-queue` для API role; `benchmark-report,run-schedule-dispatch` для owned standalone. Удалить прежнее свойство из тестов за исключением регрессии, которая доказывает его отсутствие в production. Отдельные прямые конструкторы `SchedulerEngine` в модульных тестах менять не требуется.
- [ ] Проверить, что прежние `hgsdlc.scheduler.jobs`/`HGSDLC_SCHEDULER_JOBS` и новое тестовое свойство, случайно переданные штатному контексту без `TestSchedulerJobSelectionConfiguration`, не ограничивают регистрацию. Не проверять это лишь по размеру enum. В модульном тесте использовать текущую миграцию H2/fixture из `SchedulerJournalH2Test`/`SchedulerJournalContracts` и зарегистрировать по экземпляру каждого типа через `ensureScheduled`; в штатном контексте с корректными глобальными обработчиками проверить точное множество 14 типов, включая обязательные `scheduler-worker-sync`, `worker-metric-prune`, `idempotency-prune`, `notification-delivery`. Для адресных экземпляров использовать тестовый READY-worker в `reconcileWorkers`. Валидация должна учитывать число актуальных типов enum, чтобы добавление новой задачи не требовало изменения runtime-фабрики.
- [ ] Переписать текущую инструкцию rolling update для `idempotency-prune`: если обновление начинается с версии, не поддерживающей совместимый протокол квитанций, проводить переход в существующем режиме обслуживания. Остановить старые API и завершить их обработчики, применить необходимые миграции, обновить все API на совместимую версию, затем включить полный Scheduler. При наличии прежнего явного allowlist удалить `hgsdlc.scheduler.jobs`/`HGSDLC_SCHEDULER_JOBS` из deployment-конфигурации перед переходом. Новая версия игнорирует старый ключ и регистрирует все задачи, когда Scheduler включён. Уже сохранённые расписания не сбрасываются, включение всех типов использует существующие `ensureScheduled` и `reconcileWorkers`. Не запускать одновременно новые API с полным набором и старые API с урезанным набором на одной БД: библиотека `db-scheduler` может удалять долго неразрешимые задачи (default 14 дней) у реплик без соответствующего handler. Новый флаг на отдельные задачи не вводить.
- [ ] Сверить все текущие активные ссылки на свойство по репозиторию. Убрать его из актуальной эксплуатационной документации и не показывать его в UI. Установить, что test-only конфигурация отсутствует в production JAR, в том числе при активном Spring profile `test`, без включения тестовых исходников.

**Дополнительная backend-политика — срок хранения истории Scheduler**

- [ ] В `backend/modules/runtime-settings/src/main/java/ru/hgd/sdlc/application/settings/` добавить ключ `runtime.scheduler_history_retention_days` в `SettingsService`, чтение/сохранение в `SystemSettingStore`, валидацию и default в `SettingsNormalizer`, сборку и частичное обновление в `RuntimeSettingsAssembler`, поле в `command/UpdateRuntimeSettingsCommand.java` и `SettingsService.RuntimeSettings`. Число целое, default 7, минимум 1, верхнюю границу пока сохранять как у действующей настройки (положительный Java int). Операционные границы и объём хранения можно уточнить при нагрузочном анализе. Не создавать новую таблицу.
- [ ] В `backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java` и `SettingsRestMapper.java` добавить необязательное входное и выходное поле `scheduler_history_retention_days`, чтобы старые клиенты продолжали сохранять прочие настройки без изменения retention. Использовать текущие права `requireSettingsView`/`requireSettingsEdit` и существующий аудит изменения настроек. Актуализировать прямые создания DTO/command в тестах без изменений unrelated полей.
- [ ] В `SchedulerRuntimeConfiguration.schedulerHistoryPrune` принять выделенный типизированный контракт чтения retention (например, `SchedulerHistoryRetentionPolicy` в модуле Scheduling). Связать его с `SystemSettingStore::getSchedulerHistoryRetentionDays` в `backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiSchedulerDomainConfiguration.java`, применимой в API/standalone. Сохранить границы зависимостей без добавления зависимости scheduling → runtime-settings. Читать настройку при каждом проходе и использовать её для cutoff, оставив текущие 1h/default, транзакционные batch, `advanced_at`/terminal критерии и сам журнал.
- [ ] Переход существующих установок: если в БД уже есть значение, оно авторитетно. При отсутствии ключа и действующем явном ENV сохраните прежнее значение в `system_settings` один раз перед первым prune (атомарное создание, без перезаписи конкурирующего сохранения). Для установки без переопределения default 7. Предусмотреть совместимость rolling update через согласованный переход реплик; при последующей выкладке убрать старый ENV-источник после миграции. Не заменять custom retention на 7 без проверки. Тестировать прежнее значение 30 дней и после сохранения другого срока, отсутствие отката к ENV при рестарте.
- [ ] Добавить/расширить `backend/standalone/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java`, `RuntimeSettingsAssemblerTest.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/rest/settings/SettingsControllerTest.java`, `SettingsRestMapperTest.java`, модульные тесты `backend/modules/scheduling/src/test/java/ru/hgd/sdlc/scheduler/` и PostgreSQL сценарий очистки истории: default, custom, невалидные 0/отрицательные, read-only, старый PUT без поля, один DB source для двух реплик, журнал с новыми, старыми, незавершёнными и непродвинутыми исполнениями. Ручная смена retention влияет на следующие проходы и не изменяет текущий интервал запуска.

**Зависит от** — нет. Backend и миграция тестов завершаются до переключения интерфейса.

**Проверка** — из `backend/`, с Java 21. Команды для модульных сценариев и целевых интеграционных тестов (фильтры применяются только к `:standalone:test`):

```bash
./gradlew :modules:scheduling:test
./gradlew :standalone:test \
  --tests '*ApiRoleContextTest' \
  --tests '*StandaloneCompositionContractTest' \
  --tests '*OwnedStandaloneRuntimePostgresTest' \
  --tests '*NotificationSchedulerPostgresTest' \
  --tests '*GateRoleReviewRuntimeIntegrationTest' \
  --tests '*RunCreationPostgresTest' \
  --tests '*RunScheduleFailoverPostgresTest' \
  --tests '*RunScheduleSchedulerPostgresTest' \
  --tests '*WorkerObservabilityPostgresTest' \
  --tests '*SettingsServiceTest' \
  --tests '*RuntimeSettingsAssemblerTest' \
  --tests '*SettingsControllerTest' \
  --tests '*SettingsRestMapperTest'
```

PostgreSQL-сценарии выполнить при доступном Docker и подтвердить отсутствие пропусков именно затронутых тестов. Затем `./gradlew test` и сборки `:control-plane:bootJar :standalone:bootJar`, проверка содержимого JAR и обратно совместимого расширения существующего runtime API. Проверить, что в `src/main` нет обращения к удалённому свойству и тестовому ключу, а `@TestConfiguration` существует только в test sources.

---

### Шаг 1 — Единый каталог и правила отображения (medium)

**Цель** — заменить два пересекающихся статических списка описаний типизированным каталогом для всех страниц.

**Файлы**

- `settings/model/systemJobs.ts` — сохранение существующих wire types, единый `systemJobCatalog` и типы групп, механизмов и параметров по приведённому инвентарю.
- `settings/model/systemJobs.test.ts` (новый) — точный охват актуальных 19 идентификаторов, уникальность ключей, области исполнения, группировка, семантика источников и совместимость с неизвестным id.
- `frontend/src/shared/i18n/locales/ru.json`, `en.json` — названия и человекочитаемые описания всех задач, групп, параметров и состояний.

**Детали реализации**

- [ ] Определить модель `SystemJobDefinition` со стабильным `id`, `group`, `scope`, `mechanism`, `parameters`. Для параметра использовать типизированные сведения `source: 'ui' | 'deployment' | 'database' | 'fixed'`, ключ свойства, опциональный ENV, дефолт, единицы, ссылка на блок формы и связанные задачи. Существующие `SchedulerSchedule`/`SystemJobSchedule` остаются API-моделями.
- [ ] Поддержать несколько параметров на задачу, например cron и deployment-флаг для workspace, фиксированный cron и редактируемый retention для метрик. Источник и значение периода определяются независимо от других параметров.
- [ ] Описать инвентарь целиком. Временно сохранить существующие списки как производные каталога до замены их потребителя на шаге 3. Устранить расхождения в названиях оценки и публикации отчёта benchmark. У неизвестного id сохранить имя из API, наблюдаемый механизм и область, явно отметить неизвестный способ настройки.
- [ ] Подтвердить актуальность каталога после завершения текущего параллельного изменения ACP/benchmark (в рабочей копии уже удалена прежняя периодическая очистка ACP). Сверить зарегистрированные текущие типы с перечисленными backend-источниками.

**Зависит от** — шаг 0.

**Проверка** — `npm test -- src/domains/platform/settings/model/systemJobs.test.ts`, паритет ключей ru/en, `npm run typecheck`.

### Шаг 2 — Действующие расписания и выбор области (high)

**Цель** — собрать достоверное представление каталога и реально наблюдаемых экземпляров без дополнительных backend-запросов на каждый worker по таймеру.

**Файлы**

- `settings/hooks/useSystemJobSchedules.ts` — явный режим чтения общего снимка или снимка конкретного worker, ключ запроса и lifecycle.
- `settings/model/systemJobs.ts` — представление каталога с экземплярами и состояния наблюдения.
- `settings/model/systemJobs.test.ts`, `settings/hooks/useSystemJobSchedules.test.tsx` (новый) — нормализация и сценарии смены экземпляра.

**Детали реализации**

- [ ] Использовать scope `all | control-plane | worker` с явным worker ID в последнем случае. Список идентификаторов берётся из `useWorkerSelection`/directory, в общем режиме запрос `/settings/jobs` не передаёт `worker_id`. В режиме worker передавать ID только для текущего online экземпляра. Offline worker оставляет общий снимок и доступ к адресным расписаниям из Scheduler, без удалённого probe.
- [ ] Общее представление получает все централизованные экземпляры из `scheduler.entries`. Для локальных worker-задач общий каталог отображает область/дефолт и предложение выбрать worker для действующего расписания. При наличии локального наблюдения текущего процесса показывать его с корректной областью. Полное сравнение живых локальных интервалов всех воркеров через N запросов каждые 15 с не требуется. Один remote probe при открытии выбранного воркера или его экземпляра в подробностях.
- [ ] Сопоставлять действующие экземпляры по механизму, job id, instance id/worker id. Отбрасывать remote-ответ со сменившимся `incarnationId`. В standalone одинаковая локальная регистрация и worker observation не должны давать две строки для одной задачи. Для неизвестных локальных задач указывать источник наблюдения без предположений о роли.
- [ ] Развести состояния загрузки, ошибки чтения, отключённого Scheduler, ошибки БД планировщика, offline/нет remote observation, подтверждённое расписание и отсутствующую регистрацию. Локальный таймер с ненулевым `timing` получает статус «Расписание получено», null — «Расписание недоступно». Статусы `SUCCEEDED`, `RUNNING` и другие показывать только из Scheduler/истории. Не изображать локальный таймер успешным по наличию расписания.
- [ ] Не показывать старый ответ при смене worker или поколения. Период polling 15 с, `AbortSignal` существующего `useRunPolling`, опрос только при открытой панели. Общий снимок при недоступном удалённом worker пригоден для отображения глобальной части.

**Зависит от** — шаг 1.

**Проверка** — тесты общего и адресного scope, устаревшего ответа после смены worker, offline, null timing, незнакомого id, standalone-дедупликации, недоступного и отключённого Scheduler. `npm test -- src/domains/platform/settings/model/systemJobs.test.ts src/domains/platform/settings/hooks/useSystemJobSchedules.test.tsx`.

### Шаг 3 — Главный экран фоновых задач и конфигурация (high)

**Цель** — сделать компактную навигацию по задачам с сохранением технических данных в карточке каждой задачи.

**Файлы**

- `settings/ui/SystemJobsSection.tsx` — общая таблица, фильтры, выбор worker scope, сводка Scheduler и переключение на историю.
- `settings/ui/SystemJobDetails.tsx` (новый) — панель подробностей и параметров, перечень экземпляров.
- `settings/ui/SettingsPage.tsx`, `settings/lib/settingsDefaults.ts` — маршрутизация и исходное состояние фильтров, переход к форме обслуживания.
- `frontend/src/styles/styles.css` — ограничить изменения областью настроек, сохранить responsive и dark/light тему.
- `settings/ui/SettingsPage.monitoring.test.tsx`, `settings/ui/SystemJobsSection.test.tsx` (новый) — группировка, фильтры, панель конфигурации, переходы.

**Детали реализации**

- [ ] Добавить короткую сводку Scheduler с состоянием и последним доступом к БД. Подробные общие параметры `hgsdlc.scheduler.enabled` и `hgsdlc.scheduler.zone` открываются из сводки. Состав заданий обязателен, отдельного параметра выбора нет. При проблеме показать, что локальные таймеры могут быть доступны независимо.
- [ ] На странице «Задачи» сгруппировать каталог на пять групп из инвентаря. Компактные колонки «Задача», «Где выполняется», «Расписание», «Последнее состояние», «Настройка». Детали и технический ID доступны по клику на строку/имя. Фильтры по области (все, Control Plane, конкретный worker), группе, проблемному состоянию и возможности настройки. В общем режиме одна строка на тип задачи, с числом наблюдаемых адресных экземпляров и возможностью раскрытия. При различии интервалов у экземпляров показать «Различается» и конкретные значения в деталях.
- [ ] Панель подробностей показывает назначение, механизм, активное расписание, источник параметров, все связанные ключи из инвентаря, значения по умолчанию, единицы, роли, общие параметры Scheduler. Для known job указывать copyable property name и ENV, если указан. Для фиксированных настроек и внутренних DB keys показывать соответствующий текст. Для UI-параметров показывать ссылку `section=cleanup-metrics&focus=workspace|metrics`; название настройки должно объяснять, какая часть задачи меняется.
- [ ] В деталях централизованных заданий сохранить текущие `status`, `nextExecution`, `overdueMillis`, `lastExecution`, `lastSuccess/lastFailure`, `consecutiveFailures`, `pickedBy`, `latestDelivery`, ключи экземпляров, время и длительность. HTTP `ACCEPTED` / 202 объяснять как принятие поручения, результат показывать отдельно. Кнопка истории передаёт job id и worker id конкретного экземпляра, при наличии текущего `invocationId` позволяет открыть существующие попытки доставки. Для локального таймера явно сообщить об отсутствии журнала выполнения в текущем API.
- [ ] Внутренние и видимые названия не должны зависеть от наличия scheduler snapshot. Убрать старые `cleanupAndMetrics` переключатель и две отдельные первичные таблицы локальных и централизованных задач после переноса обслуживания на шаге 5. До шага 5 обеспечить работоспособность старой страницы через временный вызов общей таблицы в сервисной группе или оставить старый вызов совместимым.
- [ ] Использовать существующие Ant Design `Table`, `Select`, `Tabs`, `Drawer`, `Alert`, теги и токены темы, без смены дизайн-системы. Передавать доступные названия для элементов управления и обеспечить локальный горизонтальный scroll таблицы на узком экране. Не добавлять отдельные механизмы polling в компоненты деталей.

**Зависит от** — шаги 1–2.

**Проверка** — рендер всех групп, фильтры, просмотр деталей `benchmark-judge`/`benchmark-report` с общим флагом, `workspace-cleanup-queue` с UI и ENV, `worker-heartbeat` как DB setting. Проверить копируемые имена, отсутствие кнопок редактирования deployment-полей, сохранение режима read-only. `npm test -- src/domains/platform/settings/ui/SystemJobsSection.test.tsx src/domains/platform/settings/ui/SettingsPage.monitoring.test.tsx`.

### Шаг 4 — История Scheduler как часть общего реестра (medium)

**Цель** — связывать историю с выбранной задачей и адресатом и сохранить полную серверную пагинацию.

**Файлы**

- `settings/ui/SchedulerHistorySection.tsx` — управляемые исходные фильтры, отдельная вкладка, сохранение `DeliveryHistory`.
- `settings/hooks/useSchedulerHistory.ts` — условие запуска polling для открытой вкладки, существующая защита от устаревшего ответа.
- `settings/ui/SystemJobsSection.tsx`, `settings/ui/SettingsPage.tsx` — переход из строки/экземпляра и обработка `view=history`.
- `settings/ui/SettingsPage.monitoring.test.tsx` — обновить существующий сценарий истории, добавить фильтр по worker/job и смену страницы.

**Детали реализации**

- [ ] «История планировщика» открывается отдельно от каталога. Из конкретной задачи подставлять `jobName`, из адресной задачи — `jobName` и `workerId`, из глобальной — `jobName`. Из общего режима открывать все задания; из вкладки worker — историю этого worker. При изменении фильтров сбрасывать `offset=0` и закрывать открытые попытки, если контекст сменился.
- [ ] Использовать реальные фильтры `SchedulerHistoryFilter` (`jobName?`, `workerId?`, `state?`, `offset`, `limit`). По `worker_id` API фильтрует адресные выполнения. Общая история по категории или только по всем GLOBAL-задачам одним запросом не поддерживается, поэтому не добавлять такие фильтры в историю. Для всей истории доступен фильтр конкретной глобальной задачи. Не фильтровать на клиенте уже пагинированные результаты.
- [ ] Опции `jobName` строить из каталога централизованных задач и наблюдаемых Scheduler id, чтобы завершившиеся задания оставались доступны после потери активной записи. Опции worker — directory/наблюдаемые цели и выбранный ID, мягко сохранять ранее выбранный worker даже при offline. Новые неизвестные id показывать как есть. Из локальной задачи не отправлять её id в endpoint истории, требующий `SchedulerJobName.of()`.
- [ ] Оставить существующие данные исполнения и панель `DeliveryHistory` с независимой пагинацией. Обработать `enabled=false`, ошибку, пустую историю, загрузку. Исторический результат не зависит от доступности worker сейчас. При переходе между вкладками прекращать неиспользуемый polling.

**Зависит от** — шаг 3.

**Проверка** — `npm test -- src/domains/platform/settings/ui/SettingsPage.monitoring.test.tsx`. В mock `getSchedulerHistory` проверить точный запрос `{ jobName: 'pr-queue', workerId: 'worker-b', offset: 0, limit: 25 }`, запрос следующей страницы, сброс при смене цели, открытие истории `worker-metric-prune` даже при отсутствии в snapshot, отсутствие истории локального timer и корректное отображение `SUCCEEDED`/`HTTP 202`.

### Шаг 5 — Обслуживание данных и ручное удаление (medium)

**Цель** — сделать понятным управление политиками хранения и его связь с фоновыми задачами.

**Файлы**

- `settings/lib/settingsDefaults.ts` — видимое имя «Обслуживание данных» при сохранении `cleanup-metrics`.
- `settings/ui/SettingsPage.tsx` — заменить композицию двух дублирующих таблиц отдельной страницей обслуживания.
- `settings/ui/ServerStateSection.tsx`, `settings/hooks/useWorkspaceCleanup.ts`, `settings/hooks/useWorkspaceCleanupLog.ts` — переиспользовать существующие форму, валидацию и журнал, выделить компонент формы/журнала при необходимости.
- `settings/model/types.ts`, `settings/api/settingsApi.ts` — добавить `scheduler_history_retention_days` в `RuntimeSettingsData`, `ServerStateSettings` и payload `updateServerStateSettings`.
- `settings/ui/ServerStateSection.test.tsx`, `settings/ui/SettingsPage.monitoring.test.tsx` — существующие проверки формы, прав, purge, навигации.
- `frontend/src/shared/i18n/locales/ru.json`, `en.json` — новые названия, назначение автоматической и ручной операций.

**Детали реализации**

- [ ] Блок «Рабочие пространства» — четыре текущих поля (порог, два срока хранения, cron), текущие значения, понятный вывод cron/timezone при наличии наблюдения, ссылка «Расписание и состояние задачи» на `section=background-jobs&job=workspace-cleanup-queue`. Общий журнал очистки через `getWorkspaceCleanupLog(undefined, signal)`, с сохранением полей времени, Run, статуса, причины, размера и worker id. Общий журнал доступен в read-only режиме, без remote probe и без изменения бэкенда.
- [ ] Блок «Метрики» — два текущих поля и ссылки на `server-metric-sample` и `worker-metric-prune`. Политика применяется ко всем воркерам.
- [ ] Блок «История планировщика» — отдельное видимое поле «Срок хранения истории, дней» (`scheduler_history_retention_days`), default 7, минимум 1. Показывать реально сохранённое значение из runtime API, редактировать с текущими правами. Показать период выполнения удаления (по действующему API) и ссылку на `scheduler-history-prune`. Срок относится к истории завершённых и продвинутых исполнений, включая связанные попытки доставки. Активные или непродвинутые записи сохраняются. Ссылка на `idempotency-prune` может оставаться в общем реестре, поскольку 24-часовая политика фиксирована и не имеет редактора.
- [ ] Оставить одну кнопку сохранения семи полей (шесть существующих и новый срок истории), тот же PUT `/settings/runtime` и проверки ограничений. `focus` из ссылки переводит фокус/прокрутку на соответствующий блок и не инициирует изменение данных. Не требовать сохранения для просмотра задач. Не заменять введённые значения очередным фоновым polling.
- [ ] Поместить действие «Удалить запуски по дате» в самостоятельный визуально отделённый блок. Сохранить предупреждение об удалении БД и файлов включая `.hgsdlc`, ограничение дат, текущую опцию бенчмарков, блокировку подтверждения при выполнении и точный API payload. Использовать текущие права `canEditSettings`. Проверка и кнопка подтверждения остаются в существующем диалоге.
- [ ] Удалить из страницы `SystemJobsSection cleanupAndMetrics`. Убрать соответствующий флаг компонента и старые два списка после переключения всех потребителей. Для чтения только журнала не выполнять лишние запросы к runtime settings или локальному диску, если это не нужно для отображаемых полей.

**Зависит от** — шаги 3–4.

**Проверка** — `npm test -- src/domains/platform/settings/ui/ServerStateSection.test.tsx src/domains/platform/settings/ui/SettingsPage.monitoring.test.tsx`. Сохранение отправляет ровно семь полей, включая срок истории планировщика, purge сохраняет правила и подтверждение, read-only не позволяет изменение или удаление, общий журнал запрашивается без worker id, ссылки открывают связанные задачи, устаревшая ссылка `section=cleanup-metrics` открывает новый раздел.

### Шаг 6 — Вкладка фоновых задач воркера (medium)

**Цель** — показать по конкретному воркеру, какие задания ему доставляет Scheduler и какие таймеры работают в процессе воркера.

**Файлы**

- `settings/ui/WorkerDetails.tsx` — вкладка задач, переименование журнала очистки/логов, сохранение других вкладок.
- `settings/ui/SystemJobsSection.tsx`, `settings/hooks/useSystemJobSchedules.ts` — переиспользуемое представление с переданным выбором, компактный режим.
- `settings/ui/SettingsPage.monitoring.test.tsx`, `settings/ui/WorkerTabs.test.tsx` — смена источника данных, сохранение контекста и прав.
- `testing/e2e/tests/settings-worker-monitoring.spec.ts` — обновить селекторы переименованных вкладок, проверить узкий экран и вкладку задач.

**Детали реализации**

- [ ] Передать существующий `WorkerSelection` в общую панель задач. В worker mode исключить дополнительный селектор воркера внутри вкладки. При смене строки из внешней таблицы сразу менять scope, результат предыдущего worker не отображать. Использовать разделы Scheduler/локальные как значения механизма, общий каталог как источник названий. Глобальные поручения Control Plane доступны в главном разделе. Оставить действие перехода к полной странице с `worker`.
- [ ] В worker-detail показывать активные адресные задания, локальные наблюдаемые таймеры и их конфигурацию. При offline сохранить доступные расписания и историю Scheduler и журнал очистки, явно сообщить о недоступности текущего локального расписания. При отсутствующей инкарнации не подтверждать совпадение remote-снимка, полученное ранее поколение не принимать.
- [ ] Сохранить существующий overview, disk/ACP, метрики, recovery, shutdown и права на логи. Вкладку «Очистка» назвать «Журнал очистки», вкладку логов «Логи приложения». Сохранить переключатель «Этот воркер / Все записи» внутри журнала очистки в карточке и существующую смену области при выборе другого worker. Порядок вкладок соответствует целевой структуре.
- [ ] Сохранить локальное состояние выбранной строки/вкладки при обычной навигации. Ссылки из worker в глобальный раздел фоновых задач используют новый параметр worker только в URL фоновых задач. Закрытые вкладки не опрашивают задачи, историю, метрики или логи.

**Зависит от** — шаги 3–5.

**Проверка** — `npm test -- src/domains/platform/settings/ui/SettingsPage.monitoring.test.tsx src/domains/platform/settings/ui/WorkerTabs.test.tsx`, адаптировать существующие проверки browser back/forward и мобильного viewport 390 px, проверить `worker-a`, `worker-b` с offline, Worker Solo и отсутствие лишнего selector/polling.

### Шаг 7 — Регрессионная проверка и пользовательская документация (medium)

**Цель** — подтвердить работу на существующих API, в разных топологиях и режимах доступа.

**Файлы**

- `testing/e2e/tests/settings-worker-monitoring.spec.ts` — дополнить тест текущими фоновой вкладкой, раскрытием задачи и конфигурацией, переходом в историю и обслуживание, используя имеющиеся route fixtures и окружение e2e.
- `docs/user-guide/reference/runtime-settings.md` — обновить разделы воркеров и очистки, описать единый каталог и источники конфигурации.
- `frontend/src/shared/i18n/locales/ru.json`, `en.json` — сверить паритет новых ключей и убрать только строки, больше не используемые после изменения.

**Детали реализации**

- [ ] Проверить маршруты `background-jobs`, `cleanup-metrics`, `workers`, переходы из задач в настройки и обратно через URL, историю из общего режима и конкретного worker. Проверить старые ссылки, браузерные Back/Forward и неизвестный id в URL.
- [ ] Проверить отдельные варианты Scheduler active/disabled/unavailable, отсутствие worker, два worker с разными интервалами, worker offline/переход поколения, standalone Worker Solo, незнакомый id, пустую/пагинированную историю, HTTP delivery accepted при завершении бизнес-операции с ошибкой.
- [ ] Проверить права просмотра и редактирования, ошибку сохранения/удаления, отсутствие отправки команды из read-only UI, текущие защиты Run бенчмарков и настоящий payload удаления. Использовать существующие роли и тестовые данные, не ослаблять утверждения.
- [ ] Проверить локальный и глобальный журналы очистки, графики метрик, логи, восстановление и остановку воркера. Убедиться, что нет горизонтального скролла всей страницы на 390 px, длительные имена воркеров доступны, светлая/тёмная темы читаемы.
- [ ] Актуализировать пользовательское описание с названиями разделов и примерами ENV для уже поддерживаемых свойств; указать, какие интервалы задаются через UI, deployment, внутреннюю БД или фиксированы, и отдельно описать управляемый срок истории Scheduler. Документация должна совпадать с карточками задач.

**Зависит от** — шаги 0–6.

**Проверка**

```bash
cd frontend
npm test
npm run typecheck
npm run lint
npm run build
```

```bash
cd testing/e2e
npm run typecheck
```

Из корня репозитория E2E запускать с Java 21 и настроенным тестовым ключом `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`, используя существующий изолированный runner:

```bash
testing/e2e/scripts/run-local.sh -- tests/settings-worker-monitoring.spec.ts
```

Результат UI-проверки описать текстом. Подтвердить diff области изменения и отсутствие изменений остальных backend API, схемы БД и deploy-манифестов; additive-поле срока хранения проверено. При наличии параллельных изменений сверять собственные изменения с исходным состоянием рабочей копии. Backend suite выполняется на шаге 0 и перед PR после завершения всех изменений.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
| --- | --- | --- | --- |
| Production-контекст случайно получает ограниченный набор задач или прежний ENV | medium | high | Полный enum в штатном bean, test-only `@Primary` конфигурация, регрессия со старым/тестовым ключом, проверка runtime JAR |
| Смешанные API-версии с разными наборами задач | low | high | Переход через существующий режим обслуживания, проверка совместимости всех реплик до включения полного Scheduler, обновление инструкции |
| Множественные worker и одна запись типа дают ошибочные агрегаты | medium | high | Группировка по идентификатору и механизму, реальные Scheduler instances, выбранная инкарнация локального снимка |
| Отсутствие timer выдано за выключение или ошибку выполнения | high | high | Явные состояния источника наблюдения и отсутствие выдуманного результата |
| Каталог конфигурации устаревает при изменениях backend | medium | medium | Единственное место описания, тест инвентаря, ревью соответствующего backend определения при изменении задачи |
| Deployment default показан как фактическое значение | medium | high | Отделить дефолт и наблюдаемый период, не выводить неподтверждённое текущее значение ENV/retention |
| История с неверным worker или отфильтрованная после серверной пагинации | high | medium | Управляемые серверные фильтры, сброс offset, сохранение scope, тесты payload |
| Несколько источников polling вызывают лишнюю загрузку | medium | medium | Один владелец scope, remote probe только выбранного online worker, прекращение опроса скрытых вкладок |
| Регрессия опасной операции удаления Run | low | high | Переиспользование существующего диалога, тестирование неизменных условий и payload |
| Параллельное изменение ACP/benchmark и локалей | medium | medium | Перед реализацией сверить текущие объявления, сохранить чужие изменения и актуальные идентификаторы |

## Критические точки

1. До проектирования отображения выполнить шаг 0 и согласовать каталог с актуальным составом обязательных задач в рабочей версии, включая удалённые sweep-задачи ACP.
2. Ограничения действующих API определяют доступность всех локальных наблюдений и истории. При необходимости фактических ENV, истории локального исполнения или нового управления потребуется отдельное backend-изменение.
3. Перед переключением главных разделов обеспечить корректную работу deep link, read-only, scope и старых URL; задачам с общими ключами назначить одно место редактирования/описания.
4. Опасное ручное удаление и автоматические политики должны иметь самостоятельные элементы интерфейса и соответствующие существующие контракту термины.

## Итоговые критерии готовности

- [ ] Production Scheduler регистрирует все 14 своих типов автоматически. `HGSDLC_SCHEDULER_JOBS` не читается в production, тестовый выбор сохраняется через явную test-only конфигурацию. Проверки полного состава, зависимости worker-sync, отсутствующих обработчиков и изоляции тестов проходят.
- [ ] «Фоновые задачи» содержат все 19 известных типов в пяти группах, неизвестные id доступны при появлении в API. Задачи очистки и метрик входят в общий каталог.
- [ ] Для каждой задачи видны назначение, область исполнения, механизм планирования, действующее расписание при наличии наблюдения и источник настройки.
- [ ] Для каждого доступного deployment-параметра указан точный Spring key, ENV, где он поддерживается, default, применимая роль и единицы. Настройки с общей переменной явно связаны. Выдуманных ENV и фиктивных редакторов нет.
- [ ] Все шесть текущих UI-параметров и добавленный редактируемый срок хранения истории планировщика сохраняются через существующий runtime endpoint. Default 7 дней, минимум 1, старые клиенты совместимы, действующий retention общий для Scheduler-реплик. Ручное удаление Run явно называется удалением запусков, поддерживает подтверждение и параметры существующего API.
- [ ] Переход в историю сохраняет job/worker scope, серверные фильтры и пагинацию, техническая доставка доступна для конкретного invocation. У локальных таймеров не отображается недоступный результат исполнения.
- [ ] Вкладка воркера использует общий каталог с его областью, без дублирующего selector, учитывает поколение и offline. Остальные вкладки и операторские действия работают.
- [ ] В интерфейсе различимы Scheduler disabled/unavailable, offline worker, отсутствие наблюдения, штатная регистрация и фактические ошибки исполнения. Сохранены доступность, локализация ru/en и responsive layout.
- [ ] `npm test`, `npm run typecheck`, `npm run lint`, `npm run build`, E2E typecheck и целевой isolated E2E проходят. Обнаруженные падения классифицированы и разобраны.
- [ ] Production diff ограничен `frontend/` и согласованными backend-изменениями состава Scheduler и срока хранения его истории. Документация и E2E обновлены, REST-контракты обратно совместимы, схема БД и deploy-манифесты сохранены.
