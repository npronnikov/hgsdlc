# План: молотилка задач (batch task runner)

## Context

Сейчас один Run = одна «задача» (`featureRequest` строкой). Нужно уметь
взять пачку задач и прогнать их одним flow подряд в общем рабочем
пространстве — чтобы за один заход агент сожрал десяток мелких тикетов,
переиспользуя клон репозитория и общий audit-таймлайн.

Решение: завести парные служебные ноды `batch_start` / `batch_end` (по
образцу плана [variant-groups](variant-groups-plan.md)) — движок уже умеет
loop-back через произвольный `targetNodeId`, FreeMarker уже рендерит
AI-prompt-ы, workspace и так привязан к `runId`. Это «variant-groups
lite»: один Run, один workspace, без git-ref-машинерии, без pick-гейта.

## Принятые решения

| Вопрос                | Решение v1                                                                                       |
| --------------------- | ------------------------------------------------------------------------------------------------ |
| Источник задач        | FreeMarker-выражение `source: step["..."].tasks` (любая нода-провайдер до `batch_start`)         |
| Workspace             | Общий, накопительный — без reset между задачами                                                  |
| Failure policy        | `abort` — упала задача → Run в FAILED (как сейчас при падении любой ноды)                         |
| AI-сессия             | Fresh per task — между итерациями сессия сбрасывается                                            |
| Параллельность задач  | Только последовательно                                                                            |
| Backlog как entity    | Нет в v1 — источник задач описывается в YAML, без CRUD                                            |

## Дизайн в двух словах

- YAML: новые ноды `batch_start (group_id, source, on_iteration, on_done)`
  и `batch_end (group_id, on_continue, on_finish)`. Тело loop — обычные
  ноды между ними.
- Per-итерация состояние в новой `RunBatchLoopStateEntity (run_id,
  group_id, total, current_index, tasks_json, status)`.
- Между итерациями `currentNodeId` возвращается на ту же `batch_start`
  ноду (через `applyTransition`), AI-сессия для группы сбрасывается.
- В FreeMarker-модели добавляется третий root `task.*` — поля текущей
  задачи (поля произвольные, как они лежат в JSON).
- Прогон каждой задачи — обычная AI/command-нода с `instruction:
  "${task.title}: ${task.description}"`.

## Пример flow

```yaml
- id: load-backlog
  type: ai
  instruction: |
    Прочитай TASKS.md и верни step summary
    с полем "tasks" — JSON-массив {id, title, description, acceptance}.
- id: batch-start
  type: batch_start
  group_id: main-batch
  source: 'step["load-backlog"].tasks'
  on_iteration: do-task
  on_done: finalize
- id: do-task
  type: ai
  instruction: |
    Задача #${task.id}: ${task.title}
    Описание: ${task.description}
    Acceptance: ${task.acceptance}
- id: batch-end
  type: batch_end
  group_id: main-batch
  on_continue: batch-start   # loop-back на ту же batch_start ноду
  on_finish: finalize
- id: finalize
  type: terminal
```

## Изменения backend

### 1. Liquibase

Обязательно зарегистрировать в
[db.changelog-master.yaml](../../backend/src/main/resources/db/changelog/db.changelog-master.yaml).
Текущий максимум — 051; variant-groups забронировал 052-054, batch пойдёт
после (или согласовать с ним).

- `055-run-batch-loop-state.sql` — таблица
  `run_batch_loop_state (id, run_id, group_id, total, current_index,
  tasks_json, status, started_at, completed_at, last_failure_reason)`.
  Status: `RUNNING|COMPLETED|FAILED|CANCELLED`. Unique `(run_id, group_id)`.
- `056-run-batch-task-attempts.sql` — таблица
  `run_batch_task_attempts (id, run_id, group_id, task_index, task_id,
  status, started_at, completed_at, failure_reason)`. Status:
  `IN_PROGRESS|SUCCEEDED|FAILED`. Для UI «прогресс батча» и аудита.

### 2. Domain

В [domain/execution/](../../backend/src/main/java/ru/hgd/sdlc/domain/execution/):

- `RunBatchLoopStateEntity.java` — JPA `run_batch_loop_state`.
- `RunBatchTaskAttemptEntity.java` — JPA `run_batch_task_attempts`.
- Enums: `BatchLoopStatus`, `BatchTaskStatus`.

### 3. Node kinds + executors

В [domain/catalog/workflow/NodeKind.java](../../backend/src/main/java/ru/hgd/sdlc/domain/catalog/workflow/NodeKind.java)
добавить `BATCH_START = "batch_start"`, `BATCH_END = "batch_end"`.

В [adapters/plugin/executor/](../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/executor/):

- `BatchStartNodeExecutor`:
  - первый проход: резолвит `source` через FreeMarker (используя
    `InstructionTemplateRenderer` на строке-выражении вида `${...}`),
    валидирует non-empty, создаёт `RunBatchLoopStateEntity` с
    `current_index=0`, total = N, `tasks_json` = весь массив.
  - все проходы: проверяет `current_index < total`. Если да —
    создаёт `RunBatchTaskAttemptEntity (IN_PROGRESS)`, делает
    `applyTransition` к `on_iteration`. Если нет — `applyTransition` к
    `on_done` и помечает state `COMPLETED`.
- `BatchEndNodeExecutor`:
  - помечает текущий `RunBatchTaskAttemptEntity` как `SUCCEEDED`.
  - инкрементит `current_index` в state.
  - **сбрасывает AI-сессию группы** (см. п.5).
  - `applyTransition` к `on_continue` (это сама `batch_start`).

Зарегистрировать оба бина в [bootstrap/PluginAdaptersConfig.java](../../backend/src/main/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java).

### 4. Расширение FreeMarker-модели

В [application/execution/service/StepContextResolver.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/StepContextResolver.java)
добавить третий root `task` — Map с полями текущей задачи. Источник:
текущая `RunBatchLoopStateEntity` для активной группы (если Run сейчас
внутри batch-loop, найти state с `status=RUNNING`, взять
`tasks_json[current_index]`, разлить ключи в Map).

Если активной batch-группы нет — `task.*` отсутствует в model (попытка
обратиться даст `TEMPLATE_VAR_UNRESOLVED`, что соответствует существующему
strict-mode).

Обновить [docs/spec/execution/runtime_variables/spec.md](../spec/execution/runtime_variables/spec.md)
— добавить раздел про `task.*` root.

### 5. Сброс AI-сессии между задачами

Цель: каждая задача начинается с чистого контекста коддинг-агента, даже
если flow в целом использует `SHARED_RUN_SESSION`.

Сейчас сессии живут в инфраструктуре стратегий
([adapters/plugin/agent/](../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/)).
Нужен порт: `AiSessionLifecyclePort.resetSessionForRun(runId, scope)`,
который убивает текущую живую сессию для Run (без падения Run-а).
Реализации в каждой стратегии — закрыть процесс/handle, удалить кэш-файл,
если есть.

`BatchEndNodeExecutor` вызывает порт перед `applyTransition`.

Альтернатива (если порта пока нет): ввести node-level флаг
`reset_ai_session: true` на `batch_end` и реализовать ровно эту операцию;
расширение порта — отдельный мини-PR.

### 6. Failure handling

Семантика `abort`:

- Внутри тела батча работает обычный `retry_policy`. Если задача честно
  упала после всех ретраев — `RunBatchTaskAttemptEntity` помечается
  `FAILED`, `RunBatchLoopStateEntity` помечается `FAILED`, Run уходит в
  `FAILED` через стандартный `applyImplicitFailureTransition` /
  `flowModel.getFailureNodeId()`. Никакого спец-кода — поведение
  идентично падению любой другой ноды.

Это означает: pre-batch ноды и завершившиеся успешно ранние задачи
**остаются в workspace** (накопительно), что и нужно для дебага.

### 7. YAML schema

В [backend/src/main/resources/schemas/](../../backend/src/main/resources/schemas/):

- `node-batch-start.schema.json` — поля: `id, type=batch_start, group_id,
  source` (строка-FreeMarker-выражение), `on_iteration`, `on_done`.
- `node-batch-end.schema.json` — поля: `id, type=batch_end, group_id,
  on_continue, on_finish`.

В [application/catalog/workflow/FlowYamlParser.java](../../backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowYamlParser.java):

- Валидация: на каждый `group_id` ровно одна пара `batch_start`/`batch_end`.
- Запретить **вложенные** batch-группы в v1 (как variant-groups).

### 8. REST / UI (минимум для v1)

- Расширить existing `RuntimeController` GET-эндпоинт для деталей Run-а:
  отдавать активный `RunBatchLoopStateEntity` (если есть) и список
  `RunBatchTaskAttemptEntity` — UI покажет прогресс «3/10 задач».
- Отдельный «выбор бэклога при старте Run» не нужен — пользователь
  выбирает flow, который сам читает задачи (через `load-backlog` AI-ноду
  или command `gh issue list`).
- Карточка задачи в UI Run-а (опционально v1.1): таб «Batch» с
  таблицей задач и их статусом.

## Verification

```bash
# 1. Backend стартует с миграциями
cd backend && SPRING_PROFILES_ACTIVE=postgres ./gradlew bootRun

# 2. Тесты
cd backend && ./gradlew test
# Новые:
# - BatchStartNodeExecutorTest — source резолвится, state создаётся, on_iteration срабатывает
# - BatchEndNodeExecutorTest — current_index++, AI session reset, on_continue срабатывает
# - BatchLoopE2ETest — full cycle на mock-flow с 3 задачами + 2 AI-нодами в теле
# - StepContextResolverTest — task.* root присутствует когда batch RUNNING, отсутствует когда нет
# - FlowYamlParserTest — валидация пары batch_start/batch_end + запрет вложенности
# - ArchitectureTest — не падает

./gradlew test -Druntime.snapshot.update=true

# 3. E2E вручную
# - Создать TASKS.md в репо с 3 простыми задачами
# - Создать flow YAML по примеру выше
# - Запустить Run, дождаться завершения
# - Проверить: в workspace 3 коммита подряд, в БД RunBatchLoopStateEntity
#   status=COMPLETED, current_index=3, три RunBatchTaskAttemptEntity все
#   SUCCEEDED.
# - Сломать 2-ю задачу (например, заведомо невыполнимое acceptance) —
#   убедиться, что Run уходит в FAILED после 1 успешной + 1 неуспешной,
#   3-я не запущена, workspace содержит коммит 1-й задачи.
```

## Что НЕ делаем в v1 (намеренно)

- **Параллельный прогон задач.** Один `currentNodeId`, последовательно.
- **`continue` / `gate_on_failure` policies.** Только `abort`. Добавим
  опцией `on_task_failure` в v2 если будет реальный сценарий.
- **Reset workspace между задачами.** Если понадобится — добавим
  `workspace_mode: shared|isolated` опцией позже (реюз `VariantRefService`
  из variant-groups, когда тот будет готов).
- **Backlog/Task как first-class entity.** Источник задач — обычная нода
  flow, без отдельной таблицы / UI / CRUD.
- **Шаблонизация Command-ноды через `task.*`.** Только AI-ноды (как
  сегодня). Если нужно — пробрасывать через env-переменные позже.
- **Вложенные batch-группы.** Запрещены валидацией.

## Критические файлы для модификации

Backend:
- [backend/src/main/resources/db/changelog/db.changelog-master.yaml](../../backend/src/main/resources/db/changelog/db.changelog-master.yaml) — register 055/056
- [domain/catalog/workflow/NodeKind.java](../../backend/src/main/java/ru/hgd/sdlc/domain/catalog/workflow/NodeKind.java) — add BATCH_START/END
- [application/execution/service/StepContextResolver.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/StepContextResolver.java) — `task.*` root
- [application/execution/service/RunStepService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java) — без изменений по коду, но проверить что `maxTickIterations` (=128) не бьёт при больших батчах
- [application/catalog/workflow/FlowYamlParser.java](../../backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowYamlParser.java) — валидация пары
- [bootstrap/PluginAdaptersConfig.java](../../backend/src/main/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java) — регистрация executor-ов
- [docs/spec/execution/runtime_variables/spec.md](../spec/execution/runtime_variables/spec.md) — раздел про `task.*`
- [adapters/plugin/agent/](../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/) — реализации `AiSessionLifecyclePort.resetSessionForRun`

Новые файлы:
- `domain/execution/RunBatchLoopStateEntity.java`, `RunBatchTaskAttemptEntity.java` + enums
- `application/execution/service/BatchLoopOrchestrationService.java`
- `application/execution/port/out/AiSessionLifecyclePort.java`
- `adapters/plugin/executor/BatchStartNodeExecutor.java`, `BatchEndNodeExecutor.java`
- `adapters/persistence/...` — JPA-репозитории для двух новых сущностей
- `backend/src/main/resources/schemas/node-batch-start.schema.json`, `node-batch-end.schema.json`
- Тесты по списку из Verification

Frontend (минимум):
- Расширить страницу Run-а в [frontend/src/components/run/](../../frontend/src/components/run/) — показывать прогресс батча, если он есть.

## Открытые точки на этапе имплементации

1. **`maxTickIterations` = 128.** При батче из 50 задач × 3 ноды тело + 2 batch-ноды = 250 шагов. Поднять дефолт до 1024 или сделать `tickBudget` не глобальным, а per-iteration (текущая семантика непонятна без чтения).
2. **Соседство с variant-groups planом.** Если variant-groups делается раньше — заберёт миграции 052-054, batch займёт 055-056. Если позже — порядок инвертируется. Не блокер.
3. **Reset AI-сессии — отдельный мини-PR.** Если `AiSessionLifecyclePort` сложно реализовать в каждой стратегии — на v1 можно: сессию не сбрасывать, но в `do-task` AI-ноде писать `instruction: "Забудь предыдущие задачи. Новая задача: ${task.title}..."`. Это компромисс, не блокер.
