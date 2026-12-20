# Ревизия периодичности системных задач

Дата проверки — 20 декабря 2026 года. Документ описывает текущую рабочую копию, историю изменений и окончательное предложение по составу конфигурации. Это обоснование целевой конфигурации, включённой в [единый план реализации Background Jobs UI](plan.md). В основном плане выделены backend-ревизия и frontend-шаги. Утверждены обязательная регистрация всех задач Scheduler, изоляция тестового выбора и редактируемый срок хранения истории планировщика; остальные последние предложения перечислены в общем плане. Схема обработки очереди workspace сохраняется по решению пользователя.

Таблицы ниже фиксируют состояние до реализации и целевые решения. В рабочей копии реализованы обязательная регистрация 14 типов Scheduler, удаление legacy и initial-delay deployment-свойств, сохранение действующих восьми recurring-свойств и перевод сроков хранения истории и чатов в общую БД. Настройки тестового набора и первых сроков находятся в test sources. Каталог интерфейса использует реализованные свойства и 19 актуальных типов задач. По решению пользователя значения удалённых настроек не переносятся. При отсутствии актуального ключа применяется согласованный default. Результаты проверок ведутся в основном плане.

## 1. Итоговое предложение

- **Удалить флаги, позволяющие отключать отдельные обязательные задачи** — `HGSDLC_SCHEDULER_JOBS` и `HGSDLC_WORKER_CLEANUP_ENABLED`. Общий режим обслуживания `HGSDLC_SCHEDULER_ENABLED` сохранить.
- **Сохранить действующие параметры интервалов через ENV и БД.** Возможность настройки частоты Run, PR, benchmark, уведомлений и housekeeping полезна для управления задержками, внешней нагрузкой и объёмом истории. Наличие default в коде и обязательность задачи совместимы с эксплуатационным переопределением периода. Текущие числа сохранить.
- **Удалить исторические дубли и настройки первого запуска отдельных системных задач.** Использовать единообразные первичные ключи текущих задач. Первоначальную задержку новой регистрации сохранить как текущую константу. Ускорение/задержка первого запуска для тестов переносится в test-only конфигурацию.
- **Политики хранения данных оставить в БД/UI.** Срок хранения истории планировщика — обязательный отдельный редактируемый параметр, default 7 дней, сейчас ENV. Срок хранения чатов ассистента также предлагается перенести в БД/UI (default 30 дней). Остальные существующие политики сохраняются.
- **Движок Scheduler оставить настраиваемым через deployment.** Параметры размера пулов, глобальной частоты обхода, heartbeat, lease, retry и shutdown — технические настройки, для которых следует сохранять согласованность реплик и действующую валидацию. В общий UI редакторы этих параметров не добавлять.

| Уровень | Где задаётся | Что относится |
| --- | --- | --- |
| Бизнес- и эксплуатационные политики | Общая БД, интерфейс | Хранение рабочих пространств, метрик, истории, чатов, расписание автоматической очистки и частота замеров метрик |
| Ритм служебных проверок | Существующие deployment properties/общая БД или системные константы | Run, PR, benchmark, Gate, уведомления, синхронизация воркеров, heartbeat, очистка |
| Инфраструктурные ресурсы Scheduler | Deployment properties | Пулы, polling, lease, восстановление, общий режим обслуживания, часовая зона фиксированных cron |

## 2. Что хранится сейчас

- **DB Scheduler** управляет 14 типами задач. `scheduled_tasks.execution_time` хранит момент ближайшего запуска каждой глобальной или адресной записи. Период берётся из `SchedulerJobCatalog`, который читает ENV/Spring property либо константу. После терминального выполнения следующий срок вычисляется от завершения (`fixed delay`) или по выражению cron. В таблицах `scheduler_job_executions` и `scheduler_delivery_attempts` хранится журнал. Изменение deployment-периода применяется к следующему расчёту после завершения функции, уже сохранённые времена запуска остаются действительными.
- **Локальный Worker** управляет 5 системными таймерами. Heartbeat и подбор Run выполняются по `lastCompletion + interval`, метрики с фиксированной частотой, очистка workspace по cron, ACP retry с фиксированной задержкой. Их интервалы не хранятся в `scheduled_tasks`. Часть настроек читается из общей `system_settings`.
- **Календарь Run** хранит пользовательский `cron_expr`, `timezone`, сроки и overlap policy в `run_schedules`. Внутренняя 30-секундная проверка календаря задаёт частоту подбора наступивших запусков и не меняет созданное пользователем расписание.
- **Внешние Gate и уведомления** имеют сохранённые сроки конкретных операций (`next_poll_at`, `next_attempt_at` и другие). Интервал системного подбора задаёт период поиска наступивших сроков. Deadline, backoff и прикладные ограничения повторов остаются самостоятельными правилами.

Проверка репозитория не выявила заданных значений индивидуальных интервалов в текущих `deploy/` манифестах. `application.yml` содержит явные ENV aliases для календарного dispatcher, остальные свойства в основном читаются непосредственно из Spring Environment. В интеграционных тестах переопределения есть, прежде всего для календаря, уведомлений и локальных воркеров. Эта проверка не инвентаризирует пользовательские внешние overlay, переменные реально развёрнутых экземпляров и строки их БД. Поэтому отсутствие переопределений в репозитории само по себе не является основанием для удаления действующего параметра интервала.

## 3. Как возникли нынешние настройки

| Период | Изменение по истории Git | Что осталось |
| --- | --- | --- |
| Май – июль | Календарь Run добавлен в `6d48975aa`, настройки dispatcher переименованы в `f5eb05780` | Новые `runtime.scheduler.run-schedules.dispatch-*` и fallback `runtime.schedule.dispatch-*` |
| 5 октября | `fa420cdcd`, появление `awaiting_merge` и проверки PR | `runtime.pr-state-poll-*` |
| 9 ноября | `ad4989eb8`, новая модель бенчмарков. Dispatch 5 с, evidence 10 с, judge 10 с, первые запуски через 15/18/22 с | Семейство `benchmark.*-interval-ms` и `*-initial-delay-ms` |
| 8–9 декабря | `80ae8cbe8`, `bcbfd751a`, общие настройки владельцев; heartbeat, очередь, сверка настроек и маршрутный кеш получили DB-ключи | Позже heartbeat и сверка настроек объединены, отдельные фоновые sweep/route-refresh удалены, срок кеша остался |
| 10 декабря | `238cb4c75`, введена локальная обработка durable-очереди удаления на томе владельца | `hgsdlc.worker.cleanup-enabled` позволял приостановить потребителя с сохранением pending-заданий |
| 16 декабря | `9d49c2ba4`, консолидация задач. Объединены PR-очереди, dispatch бенчмарков увеличен 5 → 60 с, evidence и judge 10 → 30 с | Новые PR-ключи со старыми fallback, ENV бенчмарков сохранились |
| 16–17 декабря | `3e0188558`, `82cba1271`, периодический consumer удаления (30 с) заменён сигналом после commit и суточным проходом. Редактируемый cron сначала убран, затем восстановлен | `workspace_cleanup_cron` в БД, период по умолчанию 03:00. Отдельный `hgsdlc.worker.cleanup-poll-interval` уже отсутствует |
| Декабрь | Миграция `148-global-external-gate-polling.sql` удалила `poll_interval_seconds` из адаптеров, snapshot и исполнения Gate | Общий `POLL_INTERVAL` 30 с вместо пользовательских интервалов |
| 18 декабря | `a53640d7a`, `7eae5fa7f`, перенос глобальных/адресных периодических операций в DB Scheduler | Свойства прежних локальных таймеров перенесены в новый каталог. PR Run/каталога и benchmark judge/report разделены по владельцу, значения периодов пока связаны |
| 18 декабря | `72d494fcd`, введён durable outbox уведомлений с доставкой из Scheduler | `hgsdlc.notifications.delivery-interval` 10 с. Интеграционный тест специально переопределяет до 200 мс |
| 18–20 декабря | Завершение legacy cleanup, задача идемпотентности, проверка обязательного worker-sync. В текущей незавершённой рабочей копии широкие ACP sweep заменены освобождением по событиям и retry отложенной очистки | `hgsdlc.scheduler.legacy-timers` уже удалён. `hgsdlc.scheduler.jobs` остаётся до реализации шага 0, прежние ACP sweep в актуальный каталог не возвращать |

Основной накопившийся долг — совместимость по названиям старых свойств и параметры первой регистрации, сохранившиеся после перехода на единый Scheduler. Управление recurring-интервалами позволяет менять эксплуатационный режим без пересборки JAR.

## 4. Все централизованные задачи (14)

Значения в таблице — defaults, реально действующий интервал берётся из API. В первоначальной задержке новой регистрации сохранить текущие значения, удалить внешние свойства её изменения. Значения recurring-интервалов оставить с действующими способами deployment-настройки.

| Задача | Период / первый запуск | Источник сейчас | Предлагаемый источник периода |
| --- | --- | --- | --- |
| `run-schedule-dispatch` | 30 с / 10 с | `runtime.scheduler.run-schedules.dispatch-interval-ms`, `dispatch-initial-delay-ms` и legacy fallback | Сохранить первичный ENV `RUN_SCHEDULE_DISPATCH_INTERVAL_MS`, убрать старый alias и primary initial-delay. Календарь Run остаётся пользовательским |
| `pr-queue` | 30 с / 20 с | `runtime.pr-queue.interval-ms`, `initial-delay-ms` и старые `runtime.pr-state-poll-*` | Сохранить `RUNTIME_PR_QUEUE_INTERVAL_MS`, убрать старый alias и initial-delay |
| `catalog-pr-queue` | 30 с / 20 с | Общие с `pr-queue` свойства | Сохранить общий `RUNTIME_PR_QUEUE_INTERVAL_MS`, явно указать воздействие на оба задания |
| `worker-external-gate-poll` | 30 с / 0 | `ExternalGateProperties.POLL_INTERVAL` | Сохранить константу. Сроки конкретного polling/dispatch и бизнес-повторы из БД работают по прежним правилам |
| `benchmark-dispatch` | 60 с / 15 с | `benchmark.dispatch-interval-ms`, `benchmark.dispatch-initial-delay-ms` | Сохранить `BENCHMARK_DISPATCH_INTERVAL_MS`, первый срок фиксированный |
| `benchmark-evidence` | 30 с / 18 с | `benchmark.evidence-interval-ms`, `benchmark.evidence-initial-delay-ms` | Сохранить `BENCHMARK_EVIDENCE_INTERVAL_MS`, первый срок фиксированный |
| `benchmark-judge` | 30 с / 22 с | `benchmark.judge-interval-ms`, `benchmark.judge-initial-delay-ms` | Сохранить `BENCHMARK_JUDGE_INTERVAL_MS`, первый срок фиксированный |
| `benchmark-report` | 30 с / 22 с | Те же два свойства judge | Сохранить общий `BENCHMARK_JUDGE_INTERVAL_MS` и явно указать, что влияет на обе независимые задачи. Отдельное свойство report добавлять только при подтверждённой потребности независимой настройки |
| `notification-delivery` | 10 с / 0 | `hgsdlc.notifications.delivery-interval` | Сохранить `HGSDLC_NOTIFICATIONS_DELIVERY_INTERVAL`. Durable outbox и прикладные повторы сохраняются |
| `scheduler-worker-sync` | 10 с / 0 | `hgsdlc.scheduler.worker-sync-interval` | Сохранить `HGSDLC_SCHEDULER_WORKER_SYNC_INTERVAL`, тип задачи обязателен |
| `scheduler-history-prune` | 1 ч / 1 мин | `hgsdlc.scheduler.history-prune-interval` | Сохранить `HGSDLC_SCHEDULER_HISTORY_PRUNE_INTERVAL` как техническую частоту прохода при разном объёме истории. Срок хранения — отдельное поле UI |
| `assistant-chat-expiry` | Каждый час в HH:11 | Фиксированный cron `0 11 * * * *` | Сохранить cron. Возраст чатов — отдельная политика хранения |
| `worker-metric-prune` | Ежедневно 04:00 | Фиксированный cron `0 0 4 * * *` | Сохранить cron. Срок хранения редактируется через UI |
| `idempotency-prune` | Каждый час в HH:00 | Фиксированный cron `0 0 * * * *` | Сохранить cron и окно идемпотентности 24 ч как часть контракта повторной команды |

### ENV для периодов, которые сохраняются

| Spring property | ENV | Default |
| --- | --- | --- |
| `runtime.scheduler.run-schedules.dispatch-interval-ms` | `RUN_SCHEDULE_DISPATCH_INTERVAL_MS` | 30 000 мс |
| `runtime.pr-queue.interval-ms` | `RUNTIME_PR_QUEUE_INTERVAL_MS` | 30 000 мс |
| `benchmark.dispatch-interval-ms` | `BENCHMARK_DISPATCH_INTERVAL_MS` | 60 000 мс |
| `benchmark.evidence-interval-ms` | `BENCHMARK_EVIDENCE_INTERVAL_MS` | 30 000 мс |
| `benchmark.judge-interval-ms` | `BENCHMARK_JUDGE_INTERVAL_MS` | 30 000 мс |
| `hgsdlc.notifications.delivery-interval` | `HGSDLC_NOTIFICATIONS_DELIVERY_INTERVAL` | 10 с |
| `hgsdlc.scheduler.worker-sync-interval` | `HGSDLC_SCHEDULER_WORKER_SYNC_INTERVAL` | 10 с |
| `hgsdlc.scheduler.history-prune-interval` | `HGSDLC_SCHEDULER_HISTORY_PRUNE_INTERVAL` | 1 ч |

Свойство показывает способ настройки в деталях задачи, фактическое значение `timing` API. Сохранять единицы каждого существующего ключа и действующую проверку положительных периодов. Параметры одинаковы на всех API-репликах. При опции обобщить namespace формата duration в будущем сохранить совместимость либо отдельную операционную процедуру миграции; сейчас переименование работающих свойств не требуется.

### Deployment keys, предлагаемые к удалению

| Spring property | ENV | Основание |
| --- | --- | --- |
| `hgsdlc.scheduler.jobs` | `HGSDLC_SCHEDULER_JOBS` | Утверждённое удаление allowlist, все Scheduler jobs обязательны |
| `hgsdlc.worker.cleanup-enabled` | `HGSDLC_WORKER_CLEANUP_ENABLED` | Обязательная функция очереди очистки владельца |
| `runtime.schedule.dispatch-interval-ms` | `RUNTIME_SCHEDULE_DISPATCH_INTERVAL_MS` | Устаревший fallback первичного ключа календаря |
| `runtime.schedule.dispatch-initial-delay-ms` | `RUNTIME_SCHEDULE_DISPATCH_INITIAL_DELAY_MS` | Устаревший fallback |
| `runtime.pr-state-poll-interval-ms` | `RUNTIME_PR_STATE_POLL_INTERVAL_MS` | Устаревший fallback первичного ключа PR |
| `runtime.pr-state-poll-initial-delay-ms` | `RUNTIME_PR_STATE_POLL_INITIAL_DELAY_MS` | Устаревший fallback |
| `runtime.scheduler.run-schedules.dispatch-initial-delay-ms` | `RUN_SCHEDULE_DISPATCH_INITIAL_DELAY_MS` | Первый срок новой записи. Код 10 с |
| `runtime.pr-queue.initial-delay-ms` | `RUNTIME_PR_QUEUE_INITIAL_DELAY_MS` | Первый срок новой записи. Код 20 с |
| `benchmark.dispatch-initial-delay-ms` | `BENCHMARK_DISPATCH_INITIAL_DELAY_MS` | Первый срок. Код 15 с |
| `benchmark.evidence-initial-delay-ms` | `BENCHMARK_EVIDENCE_INITIAL_DELAY_MS` | Первый срок. Код 18 с |
| `benchmark.judge-initial-delay-ms` | `BENCHMARK_JUDGE_INITIAL_DELAY_MS` | Первый срок judge/report. Код 22 с |
| `hgsdlc.worker.settings-poll-interval` | `HGSDLC_WORKER_SETTINGS_POLL_INTERVAL` | Старый механизм сверки settings, объединённый с heartbeat. Перенести реально заданное значение в первичную policy при необходимости |

Итого: 12 deployment keys, из них 2 выключателя, 4 fallback, 5 первоначальных задержек и 1 legacy worker fallback. Первичный ключ календарного интервала и YAML alias `RUN_SCHEDULE_DISPATCH_INTERVAL_MS` сохраняются. Удалять только YAML alias `RUN_SCHEDULE_DISPATCH_INITIAL_DELAY_MS`. Значение initial delay тестам передавать через test-only конфигурацию. Удалённые aliases игнорируются, период определяется актуальным свойством или его default. Для внутренних DB fallback см. раздел 5.

Для `hgsdlc.scheduler.history-retention-days` и `assistant.chat.retention-days` отдельный переход в источник DB/UI рассмотрен в разделе 7. Они являются политиками срока хранения, а не техническими интервалами задач.

### Зачем сохранять интервал очистки истории Scheduler

`SchedulerRuntimeConfiguration` ограничивает один проход удалением 10 порций по 1 000 завершённых продвинутых записей, то есть 10 000 в час и около 240 000 за сутки при нынешнем default. У одного постоянно доступного воркера пять центральных адресных задач: четыре с номинальными 30 с и одна с 60 с. При нулевой длительности обработки это около 12 960 исполнений в сутки на воркер. Глобальные задачи способны добавить ещё около 26 тыс. записей за сутки. Таким образом, при 17+ воркерах теоретический верхний объём новой истории уже превосходит лимит часовой очистки. Реальные числа будут меньше при длительном исполнении и простоях, это оценка верхней границы, не измерение production.

Поэтому разумно сохранить регулируемый 1-часовой default для технологического прохода и проверить объём нагрузки при P3. Параметр остаётся в deployment, поскольку сужение периода влияет на число транзакций и нагрузку БД. UI управляет отдельным сроком хранения истории. Незавершённые и непродвинутые записи должны сохраняться при любом периоде и retention.

## 5. Все локальные задачи Worker (5)

| Задача | Сейчас | Источник сейчас | Предлагаемый источник |
| --- | --- | --- | --- |
| `worker-heartbeat` | 60 с fixed delay, сразу первый вызов | БД `runtime.worker.heartbeat-interval`. Fallback: БД `runtime.worker.settings-poll-interval` или deployment `hgsdlc.worker.settings-poll-interval` (не больше default 60 с) | Сохранить первичный ключ в общей БД. Удалить старые DB/ENV fallback и адаптировать тесты. При отсутствии первичного ключа действует 60 с |
| `worker-run-queue` | 30 с fixed delay, сразу первый вызов | БД `runtime.worker.queue-poll-interval` | Сохранить. Быстрые wake, подбор Run, опрос завершения работы и discovery сохраняются. Редактор этого технического ключа в UI не добавлять |
| `acp-deferred-cleanup` | 60/60 с | Код `SystemJobs` | Сохранить |
| `workspace-cleanup-queue` | Cron 03:00; плюс сигнал после commit | БД `workspace_cleanup_cron`, ENV `HGSDLC_WORKER_CLEANUP_ENABLED` | Обязательный consumer, удалить deployment-флаг. Сохранить пользовательский cron, политику хранения, сигналы после commit и обработку очереди при плановом проходе |
| `server-metric-sample` | Fixed rate 10 с, сразу первый замер | БД `server_metric_interval_seconds`, UI | Сохранить как управляемый компромисс детализации графиков и объёма данных. Интервал в текущем API 5–3600 с |

`runtime.worker.heartbeat-stale-after` (default 120 с) и `runtime.worker.registry-refresh-interval` (default 60 с) пока сохранить в общей БД вместе с heartbeat. Первое — граница определения доступности, второе — TTL ленивого Worker route cache, который обновляет маршруты при необходимости и ошибке. Они не являются отдельными таймерами каталога. Увеличение heartbeat без соответствующего изменения stale threshold может ошибочно переводить работоспособный worker в offline. Текущие 60/120 — запас примерно двух номинальных периодов. Для диагностики полезно показывать связанные значения, если доступны фактически, а не предлагать редактирование технических полей на странице.

Устаревший `runtime.worker.settings-poll-interval` — единственный внутренний DB key, предлагаемый к удалению в этом этапе. При явно установленном основном `runtime.worker.heartbeat-interval` сохранить его приоритет. Если основной отсутствовал, перенести эффективное значение старого fallback с текущим ограничением в 60 с в основной ключ до отключения fallback. Сохранить положительный default 60 с и правила обработки ошибочных значений. Миграция не должна перезаписывать существующее явное значение. В тестах, где старый ENV используется для ускорения heartbeat, перейти на текущий первичный DB-key или test-only fixture. Текущее хранение остальных DB period/TTL ключей сохраняется, обходить UI для них оператору не предлагается.

Схема обработки очереди очистки по решению пользователя сохраняется: быстрый сигнал после commit и плановый проход по `workspace_cleanup_cron`. Инвентарь остаётся из 19 типов задач, без добавления отдельного fallback-таймера.

## 6. Общие параметры двигателя Scheduler

Параметры двигателя определяют производительность и протокол выполнения. Их предлагается сохранить как технические deployment options, без отдельных редакторов внутри UI. Если параметр реально используется в тестах для ускорения, это допустимо для инфраструктурной конфигурации, которая остаётся штатной. Выбор типов задач и переопределение удалённых initial-delay свойств разрешены через явный test-only механизм.

| Свойство (`hgsdlc.scheduler.*`) | Сейчас | Предлагаю |
| --- | --- | --- |
| `enabled` | true в entry point | Сохранить общий режим обслуживания Scheduler, одинаковый для соответствующих ролей/реплик. Все 14 задач обязательны при включении |
| `jobs` | Все типы, CSV allowlist | Удалить из production, уже согласовано |
| `threads` | 4 | Сохранить размер пула Control Plane, `HGSDLC_SCHEDULER_THREADS` |
| `receiver-threads` | 4 | Сохранить ёмкость обработчиков поручений, `HGSDLC_SCHEDULER_RECEIVER_THREADS`. Она не меняет число ACP слотов |
| `polling-interval` | 1 с | Сохранить частоту чтения таблицы Scheduler, `HGSDLC_SCHEDULER_POLLING_INTERVAL` |
| `heartbeat-interval` | 15 с | Сохранить технический параметр, согласованный с `missed-heartbeats-limit` |
| `missed-heartbeats-limit` | 4 | Сохранить. Вместе с 15 с определяет порог обнаружения потерянного engine execution, примерно 60 с без учёта периодичности детектора |
| `execution-heartbeat` | 10 с | Сохранить в составе технической конфигурации получателя поручения, вместе с lease |
| `execution-lease` | 60 с | Сохранить инвариант `lease > 2 × heartbeat` и fencing. Это другой уровень heartbeat, чем Worker registration и db-scheduler engine |
| `retry-delay` | 2 с | Сохранить повторный подбор нетерминального поручения |
| `max-delivery-attempts` | 3 | Сохранить действующую политику повторной доставки |
| `shutdown-max-wait` | 20 с | Сохранить, согласовывать с grace period контейнера. В Compose API указан grace 60 с |
| `zone` | JVM zone | Сохранить одну явную зону внутренних cron, `HGSDLC_SCHEDULER_ZONE`, одинаковую у всех API-реплик. Не менять автоматически существующую зону развертывания |
| `history-retention-days` | 7, минимум 1 | Перенести в общую политику хранения БД/UI. Решение включено в основной план |

Оставить `hgsdlc.scheduler.internal-port` и `transport-key` как инфраструктурную адресацию и аутентификацию. Они не определяют периодичность. Транспортные SSE heartbeat, watchdog, `LISTEN/NOTIFY`, refresh подписок, продление lease каталога и heartbeat активного соединения принадлежат соответствующим механизмам и не являются 19 системными задачами каталога. Периодичные `hgsdlc.events.postgres.poll-millis` (1 с) и `monitor-interval-seconds` (10 с) также относятся к Event Stream. Их отдельную ревизию можно выполнить в профильной задаче, переносить в раздел планировщика смысла нет.

## 7. Политики хранения и новые UI-поля

| Политика | Сейчас | Предложение |
| --- | --- | --- |
| Минимальное свободное место workspace | БД/UI, 10 ГБ, 0 отключает проверку | Сохранить |
| Хранение workspace терминальных/остальных Run | БД/UI, 3/10 дней | Сохранить |
| Cron автоматического обслуживания workspace | БД/UI, 03:00 по зоне Worker | Сохранить. Отображать действующую часовую зону из API. Отдельную новую настройку timezone добавлять только при подтверждённой потребности |
| Частота метрик и срок хранения | БД/UI, 10 с / 7 дней | Сохранить оба, понятная связь детализации и объёма |
| **Срок хранения истории Scheduler** | **ENV `HGSDLC_SCHEDULER_HISTORY_RETENTION_DAYS`, 7 дней** | **Добавить в Runtime settings поле `scheduler_history_retention_days`, использовать общую DB policy и UI «Обслуживание данных»**. Минимум 1. Фактическое сохранённое значение доступно через API. Период прохода отдельно остаётся deployment-параметром |
| Срок хранения чатов ассистента | ENV/property `assistant.chat.retention-days`, `ASSISTANT_CHAT_RETENTIONDAYS`, 30 дней | Предлагаю добавить в общие settings поле `assistant_chat_retention_days`. Сохранить смысл `0` — не удалять по неактивности, чаты истёкших сессий по-прежнему очищаются. Cron служебный, остаётся фиксированным |
| Окно идемпотентности | Код, 24 ч | Сохранить как системное правило HTTP-квитанций. Это влияет на семантику replay команды, поэтому отдельную настройку не вводить |
| Пользовательские расписания Run | БД/UI, собственные cron и timezone | Сохранить календарь Run и текущую возможность pause/resume конкретного пользовательского расписания |

Срок хранения Scheduler включён в основной план как обязательный редактируемый параметр. Срок хранения чатов включён в общий план как дополнительное предложение. Перенос в БД/UI требует изменения backend runtime settings, REST DTO, валидации, прав и фронтенда. Данные могут храниться в действующей таблице `system_settings`, новая таблица периодичностей не требуется. Старые ENV удалены. При отсутствии ключа БД используется default 7/30 дней, уже сохранённые значения действующих ключей БД учитываются. Для обоих retention cron остаётся системным, а пользователь управляет возрастом данных.

## 8. Диагностика, тестирование и порядок реализации

В UI обычной строки достаточно названия, назначения, области, механизма, действующего расписания и состояния. Для существующих deployment period keys показать в подробностях точный property, ENV, default, единицы и применимую роль. Для fixed задач показать системный интервал, для DB policy — собственный источник и переход к форме доступен у редактируемых политик. Два задания, использующие одну переменную, должны явно показывать эту связь. Общие параметры двигателя документировать в технической диагностике.

1. Выполнить уже согласованный [шаг 0 UI-плана](plan.md): production Scheduler регистрирует полный enum, выбор типов остаётся в `@TestConfiguration`. Перенести срок хранения истории Scheduler в общую DB policy и UI.
2. После согласования этой ревизии убрать `hgsdlc.worker.cleanup-enabled`, соответствующие три условные регистрации через property и проверить обязательный consumer в Worker/standalone. Сохранить `workspace_cleanup_cron`, вызов по сигналу и плановый проход. Без добавления нового таймера.
3. Упорядочить свойства расписаний. Убрать старые aliases, соответствующие fallback и `*-initial-delay-ms`, оставив текущие recurring period keys и численные defaults. Первоначальные задержки объявить типизированными Duration, не дублировать default. Перенести ускоренные/замедленные первые запуски отдельных integration tests на test-only timing overrides. Календарные тесты сейчас используют интервалы 200 мс/0 либо первоначальную задержку 1 час, уведомления — 200 мс, тесты восстановления — отдельные значения. Сохранить проверки restart, failover и отсутствие изменения уже существующих записей планировщика. Ревизовать `SchedulerJobCatalogTest` (старый alias, precedence initial-delay), `SchedulerDiagnosticsTest`, role/context integration tests. Действующие ENV recurring-интервалов остаются рабочими, сохранить и проверить эти контракты.
4. Удалить legacy settings-poll fallback Worker. При отсутствии primary key действует default 60 с. Проверить heartbeat/stale threshold, смену поколения, сверку settings и поддержку primary `runtime.worker.heartbeat-interval`. Сохранить DB queue/TTL/stale keys и соответствующую изоляцию существующих тестов split. Перенести использование `hgsdlc.worker.settings-poll-interval` из `OwnedLinuxWorkerFencePostgresTest` и других тестов на primary override. Не добавлять новых инфраструктурных параметров UI.
5. Срок хранения чатов вынести в общие runtime settings с default 30 дней. Обычное отображение текущей зоны workspace реализовать на данных `timing.zone`; добавление редактора отдельной зоны требует самостоятельного решения.
6. Переработать интерфейс в соответствии с [основным планом](plan.md) после фиксации состава/параметров. Актуализировать инвентарь (19 типов), точные действующие ENV/DB keys, ссылки, описание старых свойств в пользовательских и assistant docs, регрессии. Проверить `backend ./gradlew test`, модульные/фокусные PostgreSQL и role tests, frontend test/typecheck/lint/build и isolated E2E.

Действующие recurring parameters продолжают влиять на ритм после обновления. Удаляемые aliases игнорируются; при отсутствии актуального параметра применяется его default. Не заставлять старый и новый узлы с разными правилами периодичности одновременно пересчитывать общий DB schedule. Использовать текущую процедуру согласованного обновления/обслуживания и сохранять существующие `scheduled_tasks`/журнал. Новое правило next due применяется после очередного завершения; не требуется сбрасывать действующие идентификаторы исполнения.

### Источники для сверки

- [SchedulerTimingDefaults](../../../../backend/modules/scheduling/receiver/src/main/java/ru/hgd/sdlc/application/scheduling/SchedulerTimingDefaults.java), [SchedulerJobCatalog](../../../../backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/SchedulerJobCatalog.java), [SchedulerRuntimeConfiguration](../../../../backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/SchedulerRuntimeConfiguration.java), [SchedulerEngine](../../../../backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/SchedulerEngine.java), [SchedulerInvocationConfiguration](../../../../backend/modules/scheduling/receiver/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SchedulerInvocationConfiguration.java).
- [SystemJobs](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobs.java), [WorkerRuntimeSchedule](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeSchedule.java), [WorkerScheduleTimers](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerScheduleTimers.java), [WorkerWorkspaceCleanupJob](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerWorkspaceCleanupJob.java), [WorkerWorkspaceCleanupConfiguration](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWorkspaceCleanupConfiguration.java).
- [ApiSchedulerDomainConfiguration](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiSchedulerDomainConfiguration.java), [Scheduler journal migration](../../../../backend/database-schema/src/main/resources/db/changelog/153-scheduler-journal.sql), [External Gate polling migration](../../../../backend/database-schema/src/main/resources/db/changelog/148-global-external-gate-polling.sql), [application.yml](../../../../backend/app-resources/application.yml), [Scheduler module plan](../2026-12-17-scheduler-module/plan.md).
