---
version: "1.0"
last_updated: 2026-10-31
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
| `queue_one_pending` | `true` когда QUEUE_ONE имеет ожидающее срабатывание |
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

```sql
-- Индекс: idx_run_schedules_due
SELECT * FROM run_schedules WHERE status = 'ACTIVE' AND next_fire_at <= :now
```

Для каждого найденного расписания: `dispatchDueSchedule(scheduleId, now)`.

---

## Алгоритмы стратегий перекрытия

Перед созданием run диспетчер фиксирует `last_fire_at`, `next_fire_at` и
`queue_one_pending` в отдельной транзакции с optimistic-lock проверкой версии
исходного snapshot. Только успешно зафиксировавший окно обработчик вызывает
`createRun`. Проигравшая фиксация не создаёт run. Диагностика исхода пишется
после создания, с версией зафиксированного snapshot: конкурентное изменение
cron/статуса не перечитывается для перезаписи старыми значениями.

Сбой записи диагностики не возвращает уже обработанное окно в очередь, поэтому
следующий тик не повторяет `createRun` для того же окна. Это at-most-once
обработка окна, не durable launch queue: падение процесса между фиксацией окна
и созданием run может пропустить это окно; автоматического backfill нет.

### SKIP
```
если есть активный запуск:
  lastFireAt = window
  nextFireAt = computeNext(window, cron, timezone)
  возврат  // запуск не создаётся
```

### QUEUE_ONE
```
если есть активный запуск:
  если не queueOnePending:
    queueOnePending = true
  lastFireAt = window
  // nextFireAt НЕ обновляется — ждём завершения активного запуска

если нет активного запуска:
  scheduledFor = queueOnePending ? now : window
  queueOnePending = false
  nextFireAt = computeNext(now, cron, timezone)
  commitWindow()
  launchAndRecordOutcome(scheduledFor)
```

### START_ANYWAY
```
lastFireAt = window
nextFireAt = computeNext(now, cron, timezone)
commitWindow()
launchAndRecordOutcome(window)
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
  6. TransactionSynchronizationManager.afterCommit(() -> startRun(runId))
     // Старт асинхронен — запись запуска коммитится до выдачи старта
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
Одна попытка `createRun` вне транзакции расписания; её исход фиксируется в
собственной транзакции (`RunScheduleOutcomeTxService`, REQUIRES_NEW) и
возвращается как `trigger_result` (O01):

- `{status: "created", run_id}` — run закоммичен (это не завершение исполнения);
- `{status: "failed", error: {code, message, violations?}}` — run не создан,
  `last_run_id` остаётся прежним (старый run не выдаётся за результат).

HTTP 2xx означает доставленный `trigger_result`, не подтверждённый запуск;
frontend считает успехом только `status === "created"` (ответы старых backend
без поля трактуются по-старому). При отказе `last_run_status = failed_to_create`,
а безопасная причина сохраняется в `last_launch_error_code` и
`last_launch_error_json` (safe-проекция: публичный code, redacted/truncated
message, violations; технические детали — только в серверном логе). Успешная
попытка очищает оба поля; `update()` — тоже. Конфликт фиксации диагностик
логируется отдельно, `createRun` не повторяется и ложный success не сообщается.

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

### Решение: QUEUE_ONE использует `now` как `scheduled_for` для отложенных срабатываний
**Выбор:** Когда QUEUE_ONE срабатывает с задержкой, `scheduled_for = now`, а не исходное cron-окно.  
**Обоснование:** Исходное cron-окно может быть в минутах или часах назад. Использование его сделало бы запуск выглядящим созданным в прошлом, что запутало бы операторов. Использование `now` точно отражает, когда запуск был фактически создан.  
**Альтернативы:** Использовать исходное cron-окно — отклонено из соображений ясности.
