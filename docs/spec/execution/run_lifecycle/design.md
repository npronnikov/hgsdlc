---
version: "1.0"
last_updated: 2026-11-03
---

# Дизайн: Run Lifecycle (Жизненный цикл запуска)

Проверки поставки Worker Execution v2 описаны в [ведомости приёмки backend-модулей](../../../releases/backend-module-release-acceptance.md) и [отчёте о проверках в Kubernetes](../../../releases/worker-execution-v2-kubernetes-baseline.md).

## Обзор

Жизненный цикл запуска реализован на трёх сервисных уровнях: `RunLifecycleService` (публичный фасад), `RunStepService` (движок tick-цикла) и `RunStateTxService` (атомарные мутации состояния). Разделение гарантирует, что изменения состояния всегда коммитятся в собственных транзакциях, независимо от окружающей логики выполнения.

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `RunLifecycleService` | Публичный API: create, start, cancel, retry, recoverActiveRuns |
| `RunStepService` | Tick-цикл: итерирует граф до паузы или завершения |
| `NodeExecutionRouter` | Диспетчеризует выполнение в правильный `NodeExecutor` по типу ноды |
| `RunStateTxService` | Атомарные мутации состояния (транзакции `REQUIRES_NEW`) |
| `NodeExecutor` (интерфейс) | Выполняется для каждой ноды; возвращает `NodeTransition` |
| `AiNodeExecutor` | Обрабатывает ноды типа `ai` |
| `CommandNodeExecutor` | Обрабатывает ноды типа `command` |
| `HumanApprovalNodeExecutor` | Открывает гейт согласования |
| `HumanInputNodeExecutor` | Открывает гейт ввода |
| `TerminalNodeExecutor` | Завершает или проваливает запуск |

---

## Tick-цикл — `RunStepService.processRunStep(UUID runId)`

```
1. Загрузить RunEntity (статус должен быть RUNNING)
2. Распарсить flow_snapshot_json → FlowModel
3. Разрешить NodeModel по current_node_id
4. Создать NodeExecutionEntity (attemptNo++)
5. takePreAttemptCheckpoint() — скрытый git-коммит
6. NodeExecutionRouter.execute(run, node, execution) → NodeTransition
   ├── успех → определить следующую ноду, applyTransition()
   └── NodeFailureException →
       ├── AI / COMMAND нода:
       │   ├── подходит для autoRetry? → scheduleRevisit(RESUME_PREVIOUS_SESSION)
       │   ├── failure_node_id в flow? → applyTransition(IMPLICIT_FAILURE)
       │   └── иначе → failRun(errorCode)
       └── GATE / TERMINAL нода → failRun(errorCode)
7. Если следующая нода не гейт и не терминал → tick() снова (асинхронно)
```

**Защита от переполнения**: если счётчик итераций превышает `MAX_TICK_ITERATIONS = 128`, `failRun(RUNTIME_TICK_OVERFLOW)`.

---

## Разрешение политики Auto-Retry

YAML ноды:
```yaml
retry_policy:
  attempts: 3
  on_errors: ["AGENT_TIMEOUT", "PROCESS_EXIT_NONZERO"]
```

Алгоритм:
1. Подсчитать `usedRetries` = последовательные сбои, совпадающие с `on_errors`, в истории `NodeExecution` для этого `nodeId`.
2. Если `usedRetries < attempts` → `RevisitDecision` с `rework_session_policy = RESUME_PREVIOUS_SESSION`.
3. Если `usedRetries >= attempts` → `NODE_AUTO_RETRY_EXHAUSTED`; переход к неявному сбою / failRun.
4. Аудит: `NODE_AUTO_RETRY_SCHEDULED` / `NODE_AUTO_RETRY_EXHAUSTED`.

---

## RunLifecycleService — ключевые операции

### `createRun()`
1. Валидация: проект ACTIVE, flow PUBLISHED (DRAFT если debugMode), flow не DEPRECATED.
2. Защита от параллельных запусков: если `allowParallelRuns = false` и активный запуск существует → отклонить.
3. Собрать обязательные env-переменные от AI-нод; сравнить с предоставленными переменными.
4. Создать директорию рабочего пространства.
5. `RunStateTxService.createRun()` — сохранить со `status=CREATED`.
Исходящие вебхуки не требуют регистрации при создании запуска: при каждом событии используется актуальный каталог проекта запуска, если отправка включена в настройках этого проекта.

### `startRun()`
1. `status == CREATED` → `markRunStarted(status=RUNNING)`.
2. Инициализировать рабочее пространство: `git checkout target_branch`.
3. Вызвать `processRunStep(runId)` — первый tick.

### `retryRun()`
Только для `status=FAILED`:

| Код ошибки | Действие |
|-----------|---------|
| `NODE_VALIDATION_FAILED` | `resetRunForValidationRetry()` — сброс к сбойной ноде |
| Повторяемые коды ошибок агента | `resetRunForAgentRetry()` — сброс к агентной ноде |

### `recoverActiveRuns()`
Вызывается при старте приложения:

| Статус запуска | Действие |
|--------------|---------|
| `RUNNING` | `processRunStep(runId)` немедленно |
| `WAITING_PUBLISH` | `RunPublishService.dispatchPublish()` |
| `WAITING_GATE` | Нет действий — гейт ожидает решения человека |

---

## RunStateTxService — атомарные мутации состояния

Каждый метод — `@Transactional(Propagation.REQUIRES_NEW)` — каждая запись статуса коммитится независимо от окружающей транзакции выполнения.

| Метод | Действие |
|-------|---------|
| `createRun()` | Сохранить, аудит `run_created`, синхронизировать расписание |
| `markRunStarted()` | `status=RUNNING`, установить `startedAt` |
| `applyTransition()` | Обновить `currentNodeId`, `status=RUNNING`, аудит `transition_applied` |
| `completeRun()` | `status=COMPLETED/FAILED`, статусы публикации, синхронизировать расписание |
| `failRun()` | `status=FAILED`, установить `errorCode`/`errorMessage`, publish=SKIPPED |
| `cancelRun()` | `status=CANCELLED`, закрыть гейты, отменить выполнения нод |

`applyTransition()` при `IMPLICIT_FAILURE` также устанавливает `errorCode` / `errorMessage` из payload перехода.

Каждый метод, изменяющий статус, вызывает `syncScheduleLastRunStatus()`, когда `run.scheduleId != null`.

---

## RunEntity — ключевые поля

| Поле | Тип | Примечания |
|------|-----|-----------|
| `id` | UUID | Идентификатор запуска |
| `flow_snapshot_json` | TEXT | Неизменяемый снимок flow YAML на момент создания |
| `status` | `RunStatus` | Статус машины состояний |
| `current_node_id` | String | ID активной ноды |
| `feature_request` | TEXT | Ввод оператора — инжектируется как раздел Task в промпт агента |
| `pending_rework_instruction` | TEXT | Последняя инструкция доработки — инжектируется как раздел Clarification |
| `work_branch` | String | Ветка, в которой работает агент |
| `target_branch` | String | Целевая ветка для финального PR |
| `publish_mode` | Enum | `LOCAL` / `PR` |
| `workspace_root` | String | Путь к рабочей директории проекта |
| `resource_version` | long | `@Version` оптимистическая блокировка — предотвращает гонки при параллельных гейтах |

---

## Проектные решения

### Решение: REQUIRES_NEW для мутаций состояния
**Выбор:** Каждая мутация состояния выполняется в собственной транзакции (`REQUIRES_NEW`).  
**Обоснование:** Если логика выполнения вокруг мутации даёт сбой (например, краш агента), запись статуса всё равно коммитится. Без этого краш после выполнения ноды, но до коммита статуса, оставил бы запуск в несогласованном состоянии, которое восстановление не может разрешить.  
**Альтернативы:** Единая транзакция для всего tick'а — отклонено, так как частичный сбой откатил бы обновление статуса.

### Решение: Tick-цикл с защитой от переполнения
**Выбор:** Синхронный цикл с жёстким лимитом 128 итераций.  
**Обоснование:** Flow с циклами (циклы доработки) должны завершаться. 128 охватывает реалистичные глубины flow; превышение этого значения почти наверняка указывает на неправильно настроенный бесконечный цикл в графе flow.  
**Альтернативы:** Асинхронное планирование каждого tick'а — отклонено, так как добавляет задержку и сложность для типичного случая (линейные flow без циклов).

### Решение: Восстановление перезапускает RUNNING-запуски при старте
**Выбор:** При перезапуске любой запуск в состоянии `RUNNING` немедленно получает tick.  
**Обоснование:** Запуск был в процессе выполнения; механизм checkpoint'ов обеспечивает идемпотентный повторный вход в текущую ноду. Без восстановления RUNNING-запусков они остались бы навсегда зависшими.  
**Альтернативы:** Ручной повтор оператором — отклонено, так как нарушает плановые/автоматизированные flow.
