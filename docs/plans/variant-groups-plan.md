# План: варианты (subgraph) + pick-гейт

## Context

В текущем runtime `RunStepService` исполняет flow линейно: один node за раз, один результат, один git-чекпоинт перед каждой AI/command-нодой. Failure-retry внутри одной ноды уже есть (`retry_policy.attempts` + `RevisitOrchestrationService`), но нет понятия «попробуй параллельно N вариантов и дай мне выбрать лучший».

Задача: разрешить помечать **подграф** flow как variant-group (`count: N`) — движок прогоняет подграф N раз, изолируя результаты через git-refs, каждый прогон с тем же промптом (источник вариативности — недетерминизм агента). После N прогонов открывается `variant_pick`-гейт; пользователь выбирает один вариант, его tree накатывается в working dir, runtime идёт дальше. Падения внутри варианта прозрачно обрабатываются существующим `retry_policy` — в гейт попадают только успешные варианты.

## Дизайн в двух словах

- YAML описывает группу через две новые служебные ноды: `variant_start` (count, group_id, on_pick) и `variant_end` (group_id). Содержимое группы — обычные ноды между ними. Линейность графа сохраняется.
- Между итерациями working tree сбрасывается к base-ref'у группы (`refs/hgdlc/variant-base/<runId>/<groupId>`).
- В конце итерации фиксируем tree варианта в `refs/hgdlc/variants/<runId>/<groupId>/<K>`.
- Per-вариант логи: `<runId>/.hgsdlc/variants/<groupId>/<K>/nodes/<nodeId>/attempt-<N>/...` (расширяет существующий layout, тот же `attempt-N` для retry внутри ноды сохраняется).
- Состояние итерации хранится в новой `RunVariantGroupStateEntity` (current_iteration, started_at).
- Выбор пользователя хранится в `RunVariantSelectionEntity` (одна запись на (runId, groupId)).
- Downstream-ноды читают выбор через `VariantSelectionPort`.

## Изменения backend

### 1. Миграции Liquibase

Обязательно зарегистрировать в [db.changelog-master.yaml](../../backend/src/main/resources/db/changelog/db.changelog-master.yaml).

- `052-run-variant-group-state.sql` — таблица `run_variant_group_state(id, run_id, group_id, count, current_iteration, status, started_at, completed_at, base_ref_name)`. Status: `RUNNING|AWAITING_PICK|PICKED|CANCELLED`. Unique `(run_id, group_id)`.
- `053-run-variant-selections.sql` — таблица `run_variant_selections(id, run_id, group_id, selected_variant_index, variant_ref_name, gate_id, decided_by_user_id, decided_at)`. Unique `(run_id, group_id)`.
- `054-run-variant-attempts.sql` — таблица `run_variant_attempts(id, run_id, group_id, variant_index, status, started_at, completed_at, ref_name, failure_reason)`. Status: `IN_PROGRESS|SUCCEEDED|FAILED`. Для аудита и UI (показать упавшие варианты).

### 2. Domain (новые сущности)

В [domain/execution/](../../backend/src/main/java/ru/hgd/sdlc/domain/execution/):

- `RunVariantGroupStateEntity.java` — JPA `run_variant_group_state`.
- `RunVariantSelectionEntity.java` — JPA `run_variant_selections`.
- `RunVariantAttemptEntity.java` — JPA `run_variant_attempts`.
- Enums: `VariantGroupStatus`, `VariantAttemptStatus`.

### 3. Node kinds + executors

В [domain/catalog/workflow/NodeKind.java](../../backend/src/main/java/ru/hgd/sdlc/domain/catalog/workflow/NodeKind.java) добавить константы `VARIANT_START = "variant_start"`, `VARIANT_END = "variant_end"`.

В [adapters/plugin/executor/](../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/executor/):

- `VariantStartNodeExecutor` — при первом проходе инициализирует `RunVariantGroupStateEntity` (current_iteration=1), создаёт base-ref от текущего HEAD'а (через новый `VariantRefService`, аналог `CheckpointService.takePreAttemptCheckpoint`), затем продолжает в первую ноду тела. При повторных проходах (current_iteration > 1) — сбрасывает working tree к base-ref'у и инкрементит счётчик.
- `VariantEndNodeExecutor` — фиксирует tree итерации в `refs/hgdlc/variants/<runId>/<groupId>/<K>`, апдейтит `RunVariantAttemptEntity` в `SUCCEEDED`. Если `current_iteration < count` — возвращает `currentNodeId` на тело группы (loop back). Если `current_iteration == count` — открывает `variant_pick`-гейт.

Зарегистрировать оба бина в [bootstrap/PluginAdaptersConfig.java](../../backend/src/main/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java) (NodeExecutionRouter подхватит через `nodeKind()`).

### 4. Gate kind

В [domain/execution/GateKind.java](../../backend/src/main/java/ru/hgd/sdlc/domain/execution/GateKind.java) добавить `VARIANT_PICK`.

В [application/execution/service/GatePayloadBuilder.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/GatePayloadBuilder.java) — новый метод `buildVariantPickPayload(runId, groupId, attempts)`. Кладёт в payload:

```json
{
  "mode": "pick_variant",
  "group_id": "impl-options",
  "variants": [
    { "index": 0, "ref": "refs/hgdlc/variants/...", "status": "SUCCEEDED", "summary_changes_count": 12 },
    ...
  ]
}
```

### 5. Сервисы

В [application/execution/service/](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/):

- `VariantGroupOrchestrationService` — публичные операции: `enterGroup`, `completeIteration`, `loopOrFinish`. Использует `VariantRefService` для git-операций.
- `VariantRefService` (`application/execution/support/`) — клон логики из [CheckpointService.java:51-93](../../backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java#L51) для создания variant-ref'ов и сброса working tree (через `git read-tree --reset -u <ref>` или `git checkout-index`). Использует тот же `RunGitCommandRunner`.
- `VariantPromotionService` — на pick'е: `git read-tree` выбранного ref'а в working tree → take checkpoint (вызов `GateApproveCommitService` или его внутренней логики) → запись `RunVariantSelectionEntity`.
- Расширить `GateDecisionService` методом `pickVariant(gateId, PickVariantCommand, user)` (рядом с существующими [submitInput / approveGate / requestRework](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java#L94)). Вызывает `VariantPromotionService`, затем `gateTransitionService.applyTransition(ON_APPROVE)`.

### 6. Failure handling

Авто-докрутка упавшего варианта = существующий механизм `retry_policy` на нодах внутри группы. Никакого специального кода: если AI-нода фейлится, `scheduleAutoRetryIfEligible` сделает retry в пределах своего `retry_policy.attempts`. Если retry-бюджет исчерпан — текущая итерация падает; `VariantEndNodeExecutor` помечает `RunVariantAttemptEntity` как `FAILED` и идёт к следующей итерации. В гейт попадают только варианты со статусом `SUCCEEDED` (но упавшие отображаются в payload с пометкой, чтобы юзер понимал контекст).

Edge case: если **все** варианты упали — `variant_pick`-гейт открывается с пустым `variants[]` и флагом `all_failed=true`. На фронте — кнопка «перезапустить группу» (rework через `RevisitOrchestrationService`). Альтернатива (для v1): если все упали → run в FAILED. Уточнить, но безопасный дефолт — FAILED + ручной revisit.

### 7. REST API

В [adapters/rest/runtime/RuntimeController.java](../../backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java):

- `POST /api/gates/{gateId}/pick-variant` — body `{ variant_index: int }`. Делегирует `GateDecisionService.pickVariant`. После успеха — `dispatchProcessRunStep` (как остальные decision endpoints).
- `GET /api/gates/{gateId}/variants/{variantIndex}/changes` — список изменённых файлов для конкретного варианта. Расширить [GitReviewService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java) методом `resolveVariantChanges(gate, variantIndex)` — сравнивает variant-ref с base-ref группы.
- `GET /api/gates/{gateId}/variants/{variantIndex}/diff?path=` — unified diff файла внутри варианта.

### 8. YAML schema

Обновить [schemas/](../../backend/src/main/resources/schemas/):

- `node-variant-start.schema.json` — поля: `id, type=variant_start, group_id, count, on_iteration_next, on_failure`.
- `node-variant-end.schema.json` — поля: `id, type=variant_end, group_id, on_pick, on_all_failed`.
- В [FlowYamlParser.java](../../backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowYamlParser.java) добавить ветки валидации (по образцу `node-ai.schema.json` validation на line 119).
- Валидатор уровня flow: на каждый `group_id` должна быть ровно одна пара start/end, и в `count >= 2`.

## Изменения frontend

В [frontend/src/components/run/HumanGatePanel.jsx](../../frontend/src/components/run/HumanGatePanel.jsx):

- Ветка на `gate?.payload?.mode === 'pick_variant'` — рендерит карусель/табы из N вариантов. Для каждого варианта: счётчик файлов, summary, кнопка «Выбрать».
- Внутри варианта — `<DiffEditor>` (Monaco), как сейчас в основном flow, но через новые эндпоинты `/variants/{K}/diff?path=`.
- Кнопка «Выбрать вариант K» → `apiRequest('/gates/{id}/pick-variant', { method: 'POST', body: { variant_index: K } })`.
- Если `payload.all_failed` — спец-вью с кнопкой rework (вызывает существующий `request-rework`).

## Verification

```bash
# 1. Backend стартует с новыми миграциями (Hibernate validate не падает)
cd backend && SPRING_PROFILES_ACTIVE=postgres ./gradlew bootRun

# 2. Тесты
cd backend && ./gradlew test
# Новые:
# - VariantGroupOrchestrationServiceTest — full cycle N=3 на mock-flow с двумя AI-нодами в теле
# - VariantPromotionServiceTest — pick → restore working tree → checkpoint
# - VariantRefServiceTest — base-ref, variant-ref, reset working tree (на временном git repo)
# - FlowYamlParserTest — валидация variant_start/variant_end pair
# - GateDecisionServiceTest.pickVariant — happy path + неверный variant_index
# - ArchitectureTest — должен пройти (domain не зависит от Spring)
# Обновить snapshot:
./gradlew test -Druntime.snapshot.update=true

# 3. E2E вручную
# - Создать flow YAML с variant_start (count=3) → ai (instruction "напиши hello world на python") → variant_end → terminal
# - Запустить run, дождаться variant_pick гейта
# - Открыть UI: убедиться, что показаны 3 варианта, выбрать один
# - Проверить: working tree содержит файлы из выбранного варианта; run завершился
# - В БД: row в run_variant_selections с правильным variant_index
```

## Открытые вопросы (можно решить при имплементации)

1. **Параллельный или последовательный прогон вариантов?** План написан под **последовательный** (проще: один working tree, сбрасываем между итерациями, реюз существующего `RunStepService`-цикла). Параллельный потребовал бы `git worktree add` × N + многопоточного step-сервиса — большой refactor. Рекомендую последовательный для v1.
2. **Поведение при «все упали»**: v1 = run в FAILED, ручной revisit. v2 = автоматический revisit группы.
3. **Группы во вложенных flow**: nested variant groups в v1 запрещены (валидация в parser'е).

## Критические файлы для модификации

Backend:
- [backend/src/main/resources/db/changelog/db.changelog-master.yaml](../../backend/src/main/resources/db/changelog/db.changelog-master.yaml) — register migrations 052/053/054
- [domain/execution/GateKind.java](../../backend/src/main/java/ru/hgd/sdlc/domain/execution/GateKind.java) — add VARIANT_PICK
- [domain/catalog/workflow/NodeKind.java](../../backend/src/main/java/ru/hgd/sdlc/domain/catalog/workflow/NodeKind.java) — add VARIANT_START/END
- [application/execution/service/RunStepService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java) — поддержка loop-back currentNodeId
- [application/execution/service/GateDecisionService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java) — pickVariant
- [application/execution/service/GatePayloadBuilder.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/GatePayloadBuilder.java) — buildVariantPickPayload
- [application/execution/service/GitReviewService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/GitReviewService.java) — resolveVariantChanges
- [application/execution/support/CheckpointService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java) — образец для VariantRefService
- [application/catalog/workflow/FlowYamlParser.java](../../backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowYamlParser.java) — валидация новых node types
- [adapters/rest/runtime/RuntimeController.java](../../backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java) — новые endpoints
- [bootstrap/PluginAdaptersConfig.java](../../backend/src/main/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java) — регистрация VariantStart/End executors

Новые файлы:
- `domain/execution/RunVariantGroupStateEntity.java`, `RunVariantSelectionEntity.java`, `RunVariantAttemptEntity.java`
- `application/execution/service/VariantGroupOrchestrationService.java`, `VariantPromotionService.java`
- `application/execution/support/VariantRefService.java`
- `adapters/plugin/executor/VariantStartNodeExecutor.java`, `VariantEndNodeExecutor.java`
- `adapters/persistence/...` — JPA-репозитории для трёх новых сущностей
- `backend/src/main/resources/schemas/node-variant-start.schema.json`, `node-variant-end.schema.json`

Frontend:
- [frontend/src/components/run/HumanGatePanel.jsx](../../frontend/src/components/run/HumanGatePanel.jsx) — pick_variant mode
- (опционально) новый компонент `VariantPicker.jsx` для side-by-side вариантов
