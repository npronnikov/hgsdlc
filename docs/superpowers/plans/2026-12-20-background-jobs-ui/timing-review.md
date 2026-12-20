# Ревизия периодичности системных задач

Дата проверки — 20 декабря 2026 года. Документ описывает текущую рабочую копию, историю изменений и предлагаемую целевую конфигурацию. Это предложение к [плану интерфейса](plan.md). Согласованные решения: отказ от production-параметра выбора задач, редактируемый срок хранения истории Scheduler и сохранение действующей схемы обработки очереди workspace. Первые два отражены в основном плане. Остальные предложения по унификации периодов ниже требуют решения о расширении его backend-части.

**Срок хранения истории планировщика — обязательная отдельная настройка обслуживания.** Сейчас `HGSDLC_SCHEDULER_HISTORY_RETENTION_DAYS` (`hgsdlc.scheduler.history-retention-days`) задаёт срок в днях, default 7, минимум 1. Предлагается перенести её в `system_settings` и редактировать через UI. Интервал запуска самого удаления (`1h` по умолчанию) задаётся независимо.

## 1. Предлагаемый принцип

Разделить три уровня настройки.

| Уровень | Где задаётся | Что относится |
| --- | --- | --- |
| Бизнес- и эксплуатационные политики | Общая БД, интерфейс настроек | Хранение рабочих пространств, метрик, истории, чатов, расписание автоматической очистки и частота замеров метрик |
| Ритм служебных проверок | Типизированные константы в коде | Подбор Run и бенчмарков, PR, External Gate, доставки уведомлений, синхронизация воркеров, heartbeat и фоновые повторные проверки |
| Инфраструктурные ресурсы Scheduler | Ограниченный набор deployment properties | Число исполнительных потоков, глобальная частота чтения очереди задач из БД, режим обслуживания, часовая зона фиксированных cron |

У каждого типа задачи есть один источник её расписания. Для штатного выполнения технические интервалы централизованных задач не должны зависеть от неизвестных оператору ENV или произвольно отличаться у API-реплик. Согласованные свойства движка применяются ко всем соответствующим репликам. Выбор типов задач и переопределение их внутренних периодов для тестовых сценариев доступны через явную test-only конфигурацию, отсутствующую в прикладном JAR.

Сохранить текущие численные интервалы на первом этапе. Изменения частоты влияют на задержку бизнес-процессов, число запросов к БД и SCM, объём истории. Для изменения чисел нужны нагрузочные измерения и критерии задержки, а не только возможность удалить свойства.

## 2. Что хранится сейчас

- **DB Scheduler** управляет 14 типами задач. `scheduled_tasks.execution_time` хранит момент ближайшего запуска каждой глобальной или адресной записи. Период берётся из `SchedulerJobCatalog`, который читает ENV/Spring property либо константу. После терминального выполнения следующий срок вычисляется от завершения (`fixed delay`) или по выражению cron. В таблицах `scheduler_job_executions` и `scheduler_delivery_attempts` хранится журнал. Смена источника периода на константу не требует изменения формата или удаления расписаний.
- **Локальный Worker** управляет 5 системными таймерами. Heartbeat и подбор Run выполняются по `lastCompletion + interval`, метрики с фиксированной частотой, очистка workspace по cron, ACP retry с фиксированной задержкой. Их интервалы не хранятся в `scheduled_tasks`. Отдельные настройки читаются из общей `system_settings`.
- **Календарь Run** хранит пользовательский `cron_expr`, `timezone`, сроки и overlap policy в `run_schedules`. Внутренняя проверка календаря использует собственный 30-секундный интервал. Он задаёт частоту подбора наступивших запусков и не меняет созданное пользователем расписание.
- **Внешние Gate и уведомления** имеют сохранённые сроки конкретных операций (`next_poll_at`, `next_attempt_at` и другие). Интервал системного подбора задаёт период поиска наступивших сроков. Deadline, backoff и прикладные ограничения повторов остаются самостоятельными правилами.

Проверка репозитория не выявила заданных значений индивидуальных интервалов в текущих `deploy/` манифестах. `application.yml` содержит явные ENV aliases для календарного dispatcher, остальные свойства в основном читаются непосредственно из Spring Environment. В интеграционных тестах переопределения есть, прежде всего для календаря, уведомлений и локальных воркеров. Эта проверка не инвентаризирует пользовательские внешние overlay, переменные реально развёрнутых экземпляров и строки их БД.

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

По своему происхождению большая часть свойств была добавлена для управления внутренними Spring-таймерами или изоляции тестов, а затем сохранена при переносе на DB Scheduler. История не показывает отдельной эксплуатационной потребности для каждого из этих интервалов. Ключи и значения проверены по текущим определениям, прежним коммитам и тестовым переопределениям, без предположений о текущих значениях чужих installations.

## 4. Все централизованные задачи (14)

В таблице для fixed delay приведены период и отдельно первоначальная задержка новой регистрации. По умолчанию сохранить оба значения. Исключить их из внешней production-конфигурации. В историях и UI показывать действующее значение `timing` API, даже если на сервере предыдущая версия ещё позволяет переопределение.

| Задача | Сейчас, период / первый запуск | Источник сейчас | Предлагаемый источник |
| --- | --- | --- | --- |
| `run-schedule-dispatch` | 30 с / 10 с | `runtime.scheduler.run-schedules.dispatch-interval-ms`, `dispatch-initial-delay-ms` и legacy fallback | Код 30/10, удалить две пары ключей и явные ENV aliases. Календарь Run остаётся пользовательским |
| `pr-queue` | 30 с / 20 с | `runtime.pr-queue.interval-ms`, `initial-delay-ms` и старые `runtime.pr-state-poll-*` | Код 30/20 |
| `catalog-pr-queue` | 30 с / 20 с | Общие с `pr-queue` свойства | Самостоятельная константа 30/20, без внешнего связанного параметра |
| `worker-external-gate-poll` | 30 с / 0 | `ExternalGateProperties.POLL_INTERVAL` | Сохранить фиксированное значение. Не менять срок конкретного polling/dispatch в БД и бизнес-повторы |
| `benchmark-dispatch` | 60 с / 15 с | `benchmark.dispatch-interval-ms`, `benchmark.dispatch-initial-delay-ms` | Код 60/15 |
| `benchmark-evidence` | 30 с / 18 с | `benchmark.evidence-interval-ms`, `benchmark.evidence-initial-delay-ms` | Код 30/18 |
| `benchmark-judge` | 30 с / 22 с | `benchmark.judge-interval-ms`, `benchmark.judge-initial-delay-ms` | Код 30/22 |
| `benchmark-report` | 30 с / 22 с | Те же два свойства judge | Собственная константа 30/22. Фактическое время Judge и публикации остаются разными процессами |
| `notification-delivery` | 10 с / 0 | `hgsdlc.notifications.delivery-interval` | Код 10/0. Сохранить durable outbox и правила повторных попыток |
| `scheduler-worker-sync` | 10 с / 0 | `hgsdlc.scheduler.worker-sync-interval` | Код 10/0, обязательная задача, связана с READY-target/heartbeat |
| `scheduler-history-prune` | 1 ч / 1 мин | `hgsdlc.scheduler.history-prune-interval` | Техническая константа при подтверждении пропускной способности очистки. Отдельно обсуждается ниже |
| `assistant-chat-expiry` | Каждый час в HH:11 | Фиксированный cron `0 11 * * * *` | Сохранить cron. Возраст чатов — отдельная политика хранения |
| `worker-metric-prune` | Ежедневно 04:00 | Фиксированный cron `0 0 4 * * *` | Сохранить cron. Срок хранения редактируется через UI |
| `idempotency-prune` | Каждый час в HH:00 | Фиксированный cron `0 0 * * * *` | Сохранить cron и окно идемпотентности 24 ч как часть контракта повторной команды |

### Точные deployment keys для удаления после переноса тестов

| Spring property | ENV |
| --- | --- |
| `runtime.scheduler.run-schedules.dispatch-interval-ms` | `RUN_SCHEDULE_DISPATCH_INTERVAL_MS` |
| `runtime.scheduler.run-schedules.dispatch-initial-delay-ms` | `RUN_SCHEDULE_DISPATCH_INITIAL_DELAY_MS` |
| `runtime.schedule.dispatch-interval-ms` | `RUNTIME_SCHEDULE_DISPATCH_INTERVAL_MS` |
| `runtime.schedule.dispatch-initial-delay-ms` | `RUNTIME_SCHEDULE_DISPATCH_INITIAL_DELAY_MS` |
| `runtime.pr-queue.interval-ms` | `RUNTIME_PR_QUEUE_INTERVAL_MS` |
| `runtime.pr-queue.initial-delay-ms` | `RUNTIME_PR_QUEUE_INITIAL_DELAY_MS` |
| `runtime.pr-state-poll-interval-ms` | `RUNTIME_PR_STATE_POLL_INTERVAL_MS` |
| `runtime.pr-state-poll-initial-delay-ms` | `RUNTIME_PR_STATE_POLL_INITIAL_DELAY_MS` |
| `benchmark.dispatch-interval-ms` | `BENCHMARK_DISPATCH_INTERVAL_MS` |
| `benchmark.dispatch-initial-delay-ms` | `BENCHMARK_DISPATCH_INITIAL_DELAY_MS` |
| `benchmark.evidence-interval-ms` | `BENCHMARK_EVIDENCE_INTERVAL_MS` |
| `benchmark.evidence-initial-delay-ms` | `BENCHMARK_EVIDENCE_INITIAL_DELAY_MS` |
| `benchmark.judge-interval-ms` | `BENCHMARK_JUDGE_INTERVAL_MS` |
| `benchmark.judge-initial-delay-ms` | `BENCHMARK_JUDGE_INITIAL_DELAY_MS` |
| `hgsdlc.notifications.delivery-interval` | `HGSDLC_NOTIFICATIONS_DELIVERY_INTERVAL` |
| `hgsdlc.scheduler.worker-sync-interval` | `HGSDLC_SCHEDULER_WORKER_SYNC_INTERVAL` |
| `hgsdlc.scheduler.history-prune-interval` | `HGSDLC_SCHEDULER_HISTORY_PRUNE_INTERVAL` (после контрольной проверки нагрузки/retention) |

У календарного dispatcher удалить и YAML aliases из общего `application.yml`. Прямое имя Spring property и его другие стандартные представления ENV перестают влиять на приложение, поскольку устраняется чтение property. Для оставшихся параметров использовать единый формат duration в deployment. Переменная `HGSDLC_SCHEDULER_JOBS` уже согласована к удалению в [основном плане](plan.md).

### Интервал очистки истории Scheduler требует проверки масштаба

`SchedulerRuntimeConfiguration` ограничивает один проход удалением 10 порций по 1 000 завершённых продвинутых записей, то есть 10 000 в час и около 240 000 за сутки при нынешнем default. У одного постоянно доступного воркера пять центральных адресных задач: четыре с номинальными 30 с и одна с 60 с. При нулевой длительности обработки это около 12 960 исполнений в сутки на воркер. Глобальные задачи способны добавить ещё около 26 тыс. записей за сутки. Таким образом, при 17+ воркерах теоретический верхний объём новой истории уже превосходит лимит часовой очистки. Реальные числа будут меньше при длительном исполнении и простоях, это оценка верхней границы, не измерение production.

При ревизии разумно сохранить `1h` до проверки целевой нагрузки P3. Если фиксированный часовой проход не успевает поддерживать retention, обеспечить ограниченное по ресурсам продолжение очистки, например более короткий технический период или повтор при полном проходе. Проверить границы fencing, незавершённые и не продвинутые записи должны сохраняться. После решения убрать отдельный ENV периода. Не добавлять кнопку увеличения частоты в UI ради временной компенсации backlog. Срок хранения истории следует вынести в пользовательскую политику, а эффективность очистки проверять по метрике backlog/возрасту старейшей подлежащей удалению записи.

## 5. Все локальные задачи Worker (5)

| Задача | Сейчас | Откуда | Предложение |
| --- | --- | --- | --- |
| `worker-heartbeat` | 60 с fixed delay, сразу первый вызов | БД `runtime.worker.heartbeat-interval`. Fallback: БД `runtime.worker.settings-poll-interval`, ENV `HGSDLC_WORKER_SETTINGS_POLL_INTERVAL` / property `hgsdlc.worker.settings-poll-interval` (не больше default 60 с) | Убрать оба DB key и ENV для ритма, зафиксировать 60 с и сохранение немедленного первого вызова. Сверка settings остаётся асинхронно связанной с heartbeat |
| `worker-run-queue` | 30 с fixed delay, сразу первый вызов | БД `runtime.worker.queue-poll-interval` | Зафиксировать 30 с. Оставить быстрые события/wake, резервный подбор Run, опрос завершения работы и discovery. Для тестов сохранить typed timing override |
| `acp-deferred-cleanup` | 60/60 с | Код `SystemJobs` | Сохранить. Не возвращать старые sweep или параметры для них |
| `workspace-cleanup-queue` | Cron 03:00; плюс сигнал после commit | БД `workspace_cleanup_cron`, ENV `HGSDLC_WORKER_CLEANUP_ENABLED` | Обязательный consumer, удалить deployment-флаг. Сохранить пользовательский cron, политику хранения, сигналы после commit и обработку очереди при плановом проходе |
| `server-metric-sample` | Fixed rate 10 с, сразу первый замер | БД `server_metric_interval_seconds`, UI | Сохранить как управляемый компромисс детализации графиков и объёма данных. Интервал в текущем API 5–3600 с |

`runtime.worker.heartbeat-stale-after` (default 120 с) и `runtime.worker.registry-refresh-interval` (default 60 с) сейчас тоже читаются из `system_settings`. Первое — граница определения доступности, второе — TTL ленивого Worker route cache, который обновляет маршруты при необходимости и ошибке. Они не являются отдельными таймерами каталога. Я бы пересмотрел их вместе с heartbeat и зафиксировал текущие значения как общий технический контракт для API и Worker. Увеличение heartbeat без соответствующего изменения stale threshold может ошибочно переводить работоспособный worker в offline. Текущие 60/120 — запас примерно двух номинальных периодов, проверку поведения при задержках выполнить отдельно. Изменять значения без данных о работе регистрации и восстановления не требуется.

Убирать чтение указанных пяти внутренних DB keys следует после переноса тестовых overrides и проверки существующих установок. В production нет найденного UI-редактора этих ключей. В тестах они активно используются, в частности для паузы резервной очереди до часа и ускорения до 100 мс. Снять зависимость от скрытых строк `system_settings`, использовать тестовый typed override. Исторические записи в реальных БД инвентаризировать перед выкладкой, прекратить чтение, удалять только подтверждённо устаревшие ключи отдельной контролируемой миграцией при необходимости. При откате на старую версию важно сохранить возможность прежнего поведения. Для текущей ревизии достаточно прекращения чтения; рабочие данные и журналы не затрагивать.

Схема обработки очереди очистки согласованно сохраняется: быстрый сигнал после commit и плановый проход по `workspace_cleanup_cron`. Дополнительные резервные проверки и новые типы фоновых задач не входят в ревизию.

## 6. Общие параметры двигателя Scheduler

Это настройки производительности и протокола выполнения, а не периоды отдельных бизнес-задач. Сейчас они читаются из `SchedulerRuntimeConfiguration` и `SchedulerInvocationConfiguration`. Выборочно оставил бы параметры, которые могут зависеть от размера развёртывания, в технической deployment-конфигурации. Остальные сделать согласованными константами протокола. Редакторы этих параметров в общей форме администрирования не добавлять.

| Свойство (`hgsdlc.scheduler.*`) | Сейчас | Предлагаю |
| --- | --- | --- |
| `enabled` | true в entry point | Сохранить общий режим обслуживания Scheduler, одинаковый для соответствующих ролей/реплик. Все 14 задач обязательны при включении |
| `jobs` | Все типы, CSV allowlist | Удалить из production, уже согласовано |
| `threads` | 4 | Оставить как параметр размера пула Control Plane, `HGSDLC_SCHEDULER_THREADS`, подтвердить нагрузкой |
| `receiver-threads` | 4 | Оставить как параметр ёмкости обработчиков поручений, `HGSDLC_SCHEDULER_RECEIVER_THREADS`, подтвердить нагрузкой. Он не меняет число ACP слотов |
| `polling-interval` | 1 с | Оставить как единственный advanced-параметр общей частоты чтения таблицы Scheduler, `HGSDLC_SCHEDULER_POLLING_INTERVAL`. Это компромисс задержки подбора и нагрузки на PostgreSQL на реплику. Нужна валидация положительного значения |
| `heartbeat-interval` | 15 с | Системная константа, согласовать с `missed-heartbeats-limit` |
| `missed-heartbeats-limit` | 4 | Системная константа. Вместе с 15 с определяет порог обнаружения потерянного engine execution, примерно 60 с без учёта периодичности детектора |
| `execution-heartbeat` | 10 с | Системная константа получателя поручения, вместе с lease |
| `execution-lease` | 60 с | Системная константа, сохранять инвариант `lease > 2 × heartbeat` и fencing. Это другой уровень heartbeat, чем Worker registration и db-scheduler engine |
| `retry-delay` | 2 с | Системная константа для повторного подбора нетерминального поручения, существующая семантика восстановления |
| `max-delivery-attempts` | 3 | Системная константа, сохранить действующую политику повторной доставки |
| `shutdown-max-wait` | 20 с | Оставить deployment-параметром жизненного цикла, `HGSDLC_SCHEDULER_SHUTDOWN_MAX_WAIT`, поскольку должен согласовываться с лимитом остановки контейнера. В Compose API указан grace 60 с. В обычном UI только диагностика при необходимости |
| `zone` | JVM zone | Оставить одну явную зону внутренних cron, `HGSDLC_SCHEDULER_ZONE`, одинаковую у всех API-реплик. Не менять автоматически существующую зону развертывания |
| `history-retention-days` | 7, минимум 1 | Перенести в общую политику хранения БД/UI. Решение включено в основной план |

Оставить `hgsdlc.scheduler.internal-port` и `transport-key` как инфраструктурную адресацию и аутентификацию. Они не определяют периодичность. Транспортные SSE heartbeat, watchdog, `LISTEN/NOTIFY`, refresh подписок, продление lease каталога и heartbeat активного соединения принадлежат соответствующим механизмам и не являются 19 системными задачами каталога. Периодичные `hgsdlc.events.postgres.poll-millis` (1 с) и `monitor-interval-seconds` (10 с) также относятся к Event Stream. Их отдельную ревизию можно выполнить в профильной задаче, переносить в раздел планировщика смысла нет.

## 7. Что оставить или добавить в пользовательские настройки

| Политика | Сейчас | Предложение |
| --- | --- | --- |
| Минимальное свободное место workspace | БД/UI, 10 ГБ, 0 отключает проверку | Сохранить |
| Хранение workspace терминальных/остальных Run | БД/UI, 3/10 дней | Сохранить |
| Cron автоматического обслуживания workspace | БД/UI, 03:00 по зоне Worker | Сохранить. Отображать действующую часовую зону из API. Если требуется единая политика для heterogeneous workers, добавить явную зону `workspace_cleanup_timezone` в БД/UI. Выбрать дефолт, сохраняющий существующие сутки/часовой пояс установки, явно проверить DST |
| Частота метрик и срок хранения | БД/UI, 10 с / 7 дней | Сохранить оба, понятная связь детализации и объёма |
| Срок хранения истории Scheduler | ENV `HGSDLC_SCHEDULER_HISTORY_RETENTION_DAYS`, 7 дней | Добавить в Runtime settings поле `scheduler_history_retention_days`, использовать общую DB policy и UI «Обслуживание данных». Минимум 1, верхнюю границу выбрать по требованиям аудита и объёму. Период исполнения prune фиксированный после проверки пропускной способности |
| Срок хранения чатов ассистента | ENV/property `assistant.chat.retention-days`, `ASSISTANT_CHAT_RETENTIONDAYS`, 30 дней | Добавить в общие settings поле `assistant_chat_retention_days`. Сохранить смысл `0` — не удалять по неактивности, чаты истёкших сессий по-прежнему очищаются. Cron служебный, остаётся фиксированным |
| Окно идемпотентности | Код, 24 ч | Сохранить как системное правило HTTP-квитанций. Это влияет на семантику replay команды, поэтому отдельную настройку не вводить |
| Пользовательские расписания Run | БД/UI, собственные cron и timezone | Сохранить календарь Run и текущую возможность pause/resume конкретного пользовательского расписания |

Срок хранения Scheduler включён в основной план как обязательный редактируемый параметр. Срок хранения чатов остаётся предложением. Перенос в БД/UI требует изменения backend runtime settings, REST DTO, валидации, прав и фронтенда. Данные могут храниться в действующей таблице `system_settings`, новая таблица периодичностей не требуется. При миграции уже заданного ENV срока хранения сначала сохранить явно согласованное существующее значение в DB policy, без потери действующего retention, и только после этого убрать старый путь конфигурации. Для workspace timezone сначала определить необходимость единой зоны и миграцию действующих политик; обязательного нового поля без такой потребности нет. Для обоих retention cron остаётся системным, а пользователь управляет возрастом данных.

## 8. Диагностика и тестирование

В UI обычной строки достаточно названия, назначения, области, механизма, действующего расписания и состояния. Для fixed задач показать «Системный интервал», переход к форме доступен только у реальных управляемых политик. Параметры движка остаются в технической диагностике/документации. Если предлагаемые удаления согласованы, удалить из каталога все снятые ENV, оставив реальные API timings. В standalone и split действуют те же правила планирования.

Для централизованных задач стоит типизировать `FixedDelay(Duration interval, Duration initialDelay)` вместо строковых placeholders в `SchedulerTimingDefaults`. Каталог имеет встроенные обязательные production-определения. Для тестов внедрять именно определение периода и первого срока через `@TestConfiguration`, совместно с уже запланированным ограниченным набором Scheduler. Календарные тесты сейчас используют интервалы 200 мс/0 либо первоначальную задержку 1 час, уведомления — 200 мс, тесты восстановления — отдельные значения. Их изоляцию и проверки распределённого восстановления следует сохранить. Не заменять полные тесты Scheduler изменением ожиданий и sleeps.

Для локального Worker аналогично использовать типизированные durations (или существующие тестовые constructors/suppliers), общий production контракт доступности и маршрутизации, test-only источники ускоренных/замедленных значений в сценариях split, H2, PostgreSQL и контекстах ролей. В частности, `StandaloneTestEnvironment` и `WorkerSchemaTestDatabase` сейчас задают queue interval через строки в БД, а `WorkerSettingsPostgresTest`, `OwnedLinuxWorkerFencePostgresTest`, `WorkerSplitOwnerHttpPostgresTest`, worker/runtime composition tests проверяют DB/fallback настройки. Их необходимо мигрировать на явные fixtures, прежде чем из runtime удалится чтение внутренних ключей. Не включать test-only конфигурацию неявно в production Spring profile `test`.

Для полного перехода нужны отдельные проверяемые задачи:

1. Состав Scheduler (уже утверждён в шаге 0 UI-плана). Сохранить полный enum и общий режим обслуживания.
2. Типизированные периоды всех централизованных задач. Удалить 17 external cadence keys из таблицы раздела 4 (16 сразу и 1 после проверки prune throughput), сохранить числа и first due, перенести test overrides. Проверить повторное планирование после завершения, рестарт, failover, существующие записи, отсутствие влияния удалённых properties, одинаковые интервалы на двух API.
3. Фиксированные внутренние тайминги Worker и обязательный workspace consumer. Перенести DB/ENV overrides в test fixtures, проверить heartbeat/stale threshold, смену поколения, wake, резервный poll, reconfiguration пользовательских полей и отсутствие зависимости от прежних шести параметров (пять DB keys и один ENV fallback). Проверить `HGSDLC_WORKER_CLEANUP_ENABLED=false` в штатном контексте — consumer всё равно существует. Сохранить действующий сигнал после commit и плановый проход без нового timer.
4. Согласовать общие параметры движка. Сохранить deployment knobs для ёмкости, polling, shutdown и зоны; зафиксировать heartbeat/lease/retry contract. Проверить ошибочные значения сохранённых параметров и совместимость ролей.
5. Перенести срок хранения истории планировщика в общие runtime settings по основному плану, сохранить действующий custom retention. При утверждении срока хранения чатов перенести его аналогично. Возможное поле workspace timezone — отдельное продуктово-эксплуатационное решение.
6. Переработать интерфейс в соответствии с [основным планом](plan.md) после фиксации состава/параметров. Актуализировать инвентарь (19 типов) и ссылки, описание старых свойств в пользовательских и assistant docs, регрессии. Проверить `backend ./gradlew test`, модульные/фокусные PostgreSQL и role tests, frontend test/typecheck/lint/build и isolated E2E.

Для production rollout сверить внешние deployment overlays и действующие ключи `system_settings` до обновления. Удаляемые параметры действительно перестанут влиять на ритм после обновления. Не заставлять старый и новый узлы с разными правилами периодичности одновременно пересчитывать общий DB schedule. Использовать текущую процедуру согласованного обновления/обслуживания и сохранять существующие `scheduled_tasks`/журнал. Новое правило next due применяется после очередного завершения; не требуется сбрасывать действующие идентификаторы исполнения.

## 9. Вывод

Целевой вариант для пользовательской части — управление тем, **сколько данных хранить, как часто снимать метрики и когда выполнять автоматическую очистку**. Для технических проверок — стабильный период в коде и диагностика фактического расписания. Для самого Scheduler — небольшой набор действительно инфраструктурных параметров, необходимых при масштабировании и обслуживании.

Главный выигрыш — обязательные задачи работают одинаково в любой штатной установке, а оператор видит только имеющие смысл параметры и реальные интервалы. Конфигурация тестов сохраняет возможность целевых ускорений и задержек. На первом этапе убираются источники периодичности, а бизнес-процедуры, моменты уже назначенных исполнений и штатные значения сохраняются.

### Источники для сверки

- [SchedulerTimingDefaults](../../../../backend/modules/scheduling/receiver/src/main/java/ru/hgd/sdlc/application/scheduling/SchedulerTimingDefaults.java), [SchedulerJobCatalog](../../../../backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/SchedulerJobCatalog.java), [SchedulerRuntimeConfiguration](../../../../backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/SchedulerRuntimeConfiguration.java), [SchedulerEngine](../../../../backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/SchedulerEngine.java), [SchedulerInvocationConfiguration](../../../../backend/modules/scheduling/receiver/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SchedulerInvocationConfiguration.java).
- [SystemJobs](../../../../backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobs.java), [WorkerRuntimeSchedule](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeSchedule.java), [WorkerScheduleTimers](../../../../backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerScheduleTimers.java), [WorkerWorkspaceCleanupJob](../../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerWorkspaceCleanupJob.java), [WorkerHttpClient](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/internal/worker/WorkerHttpClient.java), [WorkerWorkspaceCleanupConfiguration](../../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerWorkspaceCleanupConfiguration.java).
- [ApiSchedulerDomainConfiguration](../../../../backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiSchedulerDomainConfiguration.java), [Scheduler journal migration](../../../../backend/database-schema/src/main/resources/db/changelog/153-scheduler-journal.sql), [External Gate polling migration](../../../../backend/database-schema/src/main/resources/db/changelog/148-global-external-gate-polling.sql), [application.yml](../../../../backend/app-resources/application.yml), [Scheduler module plan](../2026-12-17-scheduler-module/plan.md).
