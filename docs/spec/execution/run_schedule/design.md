---
version: "1.1"
last_updated: 2026-11-27
---

# Дизайн: Run Schedule (Расписание запусков)

С 2026-10-30 расписание хранит `external_gate_bindings_json` и
`last_launch_error_code` (Liquibase `115`). При create/update сервис разрешает
каждый external_gate node ID опубликованного Flow в конкретном проекте и
сохраняет полный выбор. Перед cron и `triggerNow` он проверяет текущий набор
узлов и каждую сохранённую привязку через `ExternalGateScheduleBindingService`,
затем передаёт карту в `CreateRunCommand`. Ошибка проверки фиксируется как
`failed_to_create` с кодом в строке расписания; прежний `last_run_id` остаётся
историческим и UI не показывает его как результат неудачной попытки.
При PATCH отсутствие `external_gate_bindings` сохраняет прежнюю карту и проверяет
её в текущем проекте; явная `{}` запускает новый выбор. Если прежний адаптер
неактивен, UI требует явно выбрать замену.

## Обзор

Выполнение расписания управляется методом `@Scheduled`-диспетчера, опрашивающим таблицу `run_schedules`. Стратегии перекрытия вычисляются inline внутри `dispatchDueSchedule()`. Создание запуска делегируется `ExecutionStartUseCase.createRun()` — той же точке входа, что и для ручных запусков. Асинхронный старт после коммита координируется через `TransactionSynchronizationManager.afterCommit`.

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `RunScheduleDispatcher` | `@Scheduled` опрос: находит расписания с наступившим сроком, вызывает `dispatchDueSchedule()` |
| `RunScheduleService` | CRUD: create, pause, resume, triggerNow, delete |
| `ExecutionStartUseCase` | Создаёт запуски (тот же путь, что и для ручного создания) |
| `RunStateTxService` | `syncScheduleLastRunStatus()` — обновляет `last_run_status` при каждом изменении состояния запуска |
| `CronExpression` | Парсит и вычисляет 5-польные cron-выражения с поддержкой часовых поясов |

---

## Схема БД — `run_schedules`

### Конфигурация (зеркало `CreateRunCommand`)

| Поле | Описание |
|------|---------|
| `project_id` | Проект для запуска |
| `flow_canonical_name` | Версия flow для выполнения |
| `target_branch` | Целевая ветка для запуска |
| `feature_request` | Задача агента (обязательна) |
| `env_json` | Переменные окружения для AI-нод |
| `ai_session_mode` | Режим сессии AI |
| `publish_mode` | Режим публикации |
| `gate_mode` | Политика гейтов |
| `work_branch` | Шаблон рабочей ветки |
| `debug_mode` | Флаг отладки |
| `outbound_hooks_json` | Исторический JSON-массив `[{"hookId":"<uuid>"}]`; на доставку не влияет, используются хуки проекта запуска при включённой отправке |

### Конфигурация расписания

| Поле | Описание |
|------|---------|
| `cron_expr` | 5-польный cron (минута час dom месяц dow), например `0 9 * * 1` |
| `timezone` | IANA timezone ID, например `Europe/Moscow` |
| `overlap_strategy` | `SKIP` / `QUEUE_ONE` / `START_ANYWAY` |

### Состояние

| Поле | Описание |
|------|---------|
| `status` | `ACTIVE` / `PAUSED` |
| `pending_fire_at` | Самый ранний исходный срок QUEUE_ONE в режиме worker v2 |
| `queue_one_pending` | Признак ожидания в API. В worker v2 вычисляется из сохранённого срока при изменении состояния |
| `next_fire_at` | Следующий запланированный момент |
| `last_fire_at` | Последнее обработанное cron-окно |
| `last_run_id` | UUID последнего созданного запуска |
| `last_run_status` | Денормализованный статус `last_run_id` |
| `resource_version` | Оптимистическая блокировка |

### Поля, добавленные в `runs`

| Поле | Описание |
|------|---------|
| `schedule_id` | UUID расписания, создавшего этот запуск (NULL для ручных запусков) |
| `scheduled_for` | Cron-окно, которое представляет запуск (может отличаться от `started_at` в QUEUE_ONE) |

---

## Диспетчер

В режиме worker v2 только избранный READY-воркер выбирает активные расписания с наступившим `next_fire_at` или сохранённым `pending_fire_at`. Срок определяется по часам PostgreSQL. После подготовки Run диспетчер блокирует проект, транзакционную роль лидера, регистрации воркеров в порядке `worker_id` и расписание, затем повторно сверяет версию, право лидера и ограничения запуска.

Календарное окно использует ключ из UUID расписания и исходного срока UTC с точностью PostgreSQL. Run, квитанция и новый курсор сохраняются одним коммитом. Ручная команда имеет собственную область ключей с UUID оператора и расписания.

---

## Какие запуски считаются перекрытием

«Активный запуск» в алгоритмах ниже — запуск в статусе из
`RunStatus.scheduleOverlapBlockingStatuses()`: `CREATED`, `RUNNING`, `QUEUED`,
`WAITING_GATE`, `HUMAN_TAKEOVER`, `WAITING_PUBLISH`, `AWAITING_MERGE`,
`WAITING_EXTERNAL_GATE`. `PUBLISH_FAILED` в это множество не входит: работа запуска
завершена, публикация ждёт повтора, поэтому такой запуск не удерживает следующее окно.

Та же таблица статусов применяется к проверке занятости целевой ветки для запусков с
источником `SCHEDULE` (`RunStatus.parallelBlockingStatuses(launchSource)`). Запуски
остальных источников по-прежнему считают `PUBLISH_FAILED` блокирующим: для них
подсказка «повторите публикацию или отмените блокирующий запуск» сохраняется.

---

## Алгоритмы стратегий перекрытия

### SKIP
```
если есть активный запуск:
  lastFireAt = window
  nextFireAt = computeNext(window, cron, timezone)
  возврат  // запуск не создаётся
```

### QUEUE_ONE в режиме worker v2

Если запуск блокируется, диспетчер сохраняет минимум из текущего окна и уже записанного срока. Обработанное окно двигает `lastFireAt` и `nextFireAt`. После освобождения запуска диспетчер передаёт исходный срок в `scheduled_for` и очищает `pending_fire_at` в одной транзакции с созданием Run.

### START_ANYWAY
```
launchAndMark(window)
lastFireAt = window
nextFireAt = computeNext(window, cron, timezone)
```

---

## launchAndMark

```java
launchAndMark(RunScheduleEntity schedule, Instant now, Instant scheduledFor):
  1. command = CreateRunCommand {
       scheduleId = schedule.id,
       scheduledFor = scheduledFor,
       outboundHooks = deserialize(schedule.outboundHooksJson),
       // ... все остальные поля из расписания
     }
  2. run = ExecutionStartUseCase.createRun(command)
  3. schedule.lastRunId = run.id
  4. schedule.lastRunStatus = run.status.name()
  5. HookDispatchService.registerRunHooks(runId, hooks)
  6. runWorkers.wakeAfterCommit(runId)
     // Пропущенный wake компенсирует опрос очереди назначенным воркером
```

---

## Денормализованный last_run_status

`RunStateTxService.syncScheduleLastRunStatus()` вызывается в конце каждого метода, изменяющего состояние, когда `run.scheduleId != null`:

```java
schedule.lastRunStatus = run.status.name()
schedule.lastRunId = run.id
```

Вызывается из: `createRun()`, `markRunStarted()`, `applyTransition()`, `completeRun()`, `failRun()`, `cancelRun()`.

Избегает JOIN к `runs` при рендеринге списка расписаний в UI.

---

## Операции жизненного цикла расписания

### create
1. Валидировать `cron_expr` через `CronExpression.parse()`.
2. Валидировать `timezone` через `ZoneId.of()`.
3. Запустить `CreateRunValidator` (те же проверки, что и при ручном создании запуска).
4. `nextFireAt = cron.next(now, timezone)` — строго в будущем.
5. `status = ACTIVE`, `queueOnePending = false`.

### pause
`status = PAUSED`. Диспетчер пропускает это расписание до возобновления.

### resume
`status = ACTIVE`, `nextFireAt = cron.next(now, timezone)`. Часы перезапускаются от текущего момента — без ретроспективного заполнения.

### triggerNow
`launchAndMark(schedule, now, scheduledFor=now)`.

### delete
Жёсткое удаление из `run_schedules`. Связанные запуски сохраняют FK `schedule_id` (допускается висячая ссылка для исторической справки).

---

## Проектные решения

### Решение: Денормализованный last_run_status в строке расписания
**Выбор:** Копировать статус запуска в `run_schedules.last_run_status` при каждом изменении состояния.  
**Обоснование:** Представление списка расписаний должно отображать статус последнего запуска. JOIN к `runs` при каждой загрузке страницы добавляет задержку и сложность. Поскольку `syncScheduleLastRunStatus()` выполняется в той же транзакции `REQUIRES_NEW`, что и изменение состояния, значение всегда согласовано.  
**Альтернативы:** JOIN-запрос при чтении — отклонено из-за производительности и сложности кода в endpoint'е списка.

### Решение: Асинхронный старт после коммита транзакции
**Выбор:** `TransactionSynchronizationManager.afterCommit(() -> startRun(runId))`.  
**Обоснование:** Если запуск стартует синхронно внутри транзакции создания, запись запуска может быть ещё не видна другим сессиям БД (например, tick-цикл читает её). `afterCommit` гарантирует, что строка зафиксирована перед началом выполнения.  
**Альтернативы:** Синхронный старт внутри транзакции — отклонено, так как создаёт гонку, при которой агент мог бы запросить запуск до завершения коммита.

### Время календарного окна и время создания

В worker v2 `scheduled_for` хранит исходный срок, в том числе после ожидания или смены лидера. `created_at` и `started_at` показывают фактическое создание и начало работы. Старый объединённый режим хранит время диспетчеризации отложенного запуска.
