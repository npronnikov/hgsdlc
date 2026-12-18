---
version: "1.0"
last_updated: 2026-12-18
---

# Дизайн: Node Validation (Валидация выходных артефактов ноды)

## Обзор

Валидация выходов ноды реализована как отдельный слой поверх выполнения AI- и command-нод. До запуска попытки система вычисляет policy попытки (`normal`, `rework keep`, `rework discard`, `retry`), при необходимости подготавливает carry-forward baseline для `run`-scoped артефактов, снимает snapshot файлов, а после выполнения делегирует проверку `produced_artifacts` выбранной стратегии валидации.

За orchestration отвечают `AiNodeExecutionService` и `OwnedCommandNodeExecutionService`, за вычисление policy и baseline — `NodeExecutionSupportService` и support-сервисы, а за финальную проверку — `ArtifactMaterializer`.

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `AiNodeExecutionService` | Для AI-ноды вычисляет policy попытки, запускает carry-forward, снимает snapshots, затем валидирует outputs |
| `OwnedCommandNodeExecutionService` | То же для command-ноды |
| `NodeExecutionSupportService` | Фасад над support-слоем: policy, carry-forward, snapshots, validateNodeOutputs |
| `ArtifactMaterializer` | Центральная реализация snapshots и post-run validation |
| `AttemptArtifactPolicyResolver` | Вычисляет режим попытки на основе истории `NodeExecution` и step summary предыдущего шага |
| `RunArtifactCarryForwardService` | Копирует `run`-scoped produced artifacts из последней успешной попытки в новый `attempt-N` |
| `ProducedArtifactValidationStrategySelector` | Выбирает реализацию стратегии валидации для конкретного requirement |
| `StrictChangedGlobValidationStrategy` | Проверяет glob по правилу `new/changed` |
| `ProjectReworkKeepExistsGlobValidationStrategy` | Проверяет `project` glob в `rework keep` только по существованию |
| `RunReworkKeepChangedExplicitValidationStrategy` | Проверяет literal `run` artifact в `rework keep` по checksum against carry-forward baseline |
| `DefaultExplicitExistsValidationStrategy` | Базовая exists-проверка для literal path вне special-case сценариев |
| `StepSummaryService` | Извлекает route и флаги (`keep_changes`, `session_policy`) из `step_summary_json` |

---

## Value Objects и enum'ы

### `AttemptTriggerType`

```java
public enum AttemptTriggerType {
    NORMAL,
    REWORK_KEEP,
    REWORK_DISCARD,
    RETRY
}
```

Нужен, чтобы downstream-логика не гадала режим попытки по косвенным признакам.

### `ProducedArtifactValidationMode`

```java
public enum ProducedArtifactValidationMode {
    STRICT_CHANGED,
    EXISTS_ONLY_FOR_PROJECT_KEEP_REWORK
}
```

Фиксирует семантику проверки output'а: строгая checksum/new-changed или ослабленная exists-only.

### `AttemptArtifactPolicy`

```java
public record AttemptArtifactPolicy(
        AttemptTriggerType attemptTriggerType,
        boolean reworkKeepChanges,
        ProducedArtifactValidationMode projectProducedMode,
        ProducedArtifactValidationMode runProducedMode
) {}
```

Этот policy вычисляется один раз на попытку и передаётся и в carry-forward, и в validation.

---

## Алгоритм выполнения попытки

### Общий pipeline для AI/command ноды

```text
1. resolveAttemptArtifactPolicy(run, node, execution)
2. carryForwardRunScopedProducedArtifacts(..., policy)          // только для rework keep
3. snapshotMutations(...)
4. snapshotGlobProducedArtifacts(...)
5. snapshotExplicitProducedArtifacts(...)
6. execute node logic
7. materialize declared artifacts (только command-нода)
8. validateNodeOutputs(..., beforeSnapshots, policy)
9. record artifact versions for validated outputs
```

Ключевой момент: snapshots всегда делаются **после** carry-forward. Это гарантирует, что baseline для `run`-scoped rework сравнивается с состоянием текущего `attempt-N`, а не с предыдущим attempt.

---

## Вычисление policy попытки

`AttemptArtifactPolicyResolver.resolve(run, node, execution)` использует историю `node_executions` и `flow_snapshot_json`.

### Правила

1. `attemptNo == 1` → `NORMAL`.
2. Если предыдущая execution в линейной истории относится к той же ноде и имеет `FAILED` → `RETRY`.
3. Иначе resolver находит предыдущую выполненную ноду и её route:
   - для human gate route читается из `step_summary_json`;
   - для AI rework route — из handler'а flow и route предыдущей AI execution.
4. Если переход был `on_rework`:
   - `keep_changes=true` → `REWORK_KEEP`;
   - `keep_changes=false` → `REWORK_DISCARD`.
5. Во всех остальных случаях → `NORMAL`.

### Источники флага `keep_changes`

| Источник rework | Откуда берётся `keep_changes` |
|-----------------|-------------------------------|
| `human_approval` / `human_input` | Из `step_summary_json` предыдущей ноды через `StepSummaryService.extractBooleanFromJson()` |
| AI dynamic/custom rework handler | Из `HandlerConfig.keepChanges` |
| Retry | Не используется; policy всегда strict |

---

## Carry-forward baseline для `run` scope

`RunArtifactCarryForwardService` активируется только если `policy.reworkKeepChanges() == true`.

### Алгоритм

```text
1. Найти последнюю SUCCEEDED попытку этой же target-ноды:
   ExecutionNodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(...)

2. Для каждого requirement из node.producedArtifacts:
   - если scope = project → пропустить
   - если scope = run и path literal:
       copy previous attempt file -> current attempt file
   - если scope = run и path glob:
       glob previous attempt base
       copy every matched file preserving relative path

3. Если artifact required и baseline-файл не найден:
   -> NodeFailureException(REWORK_BASELINE_MISSING)
```

### Почему копирование делается до запуска агента

Агент должен видеть реальный редактируемый файл в `attempt-N`, а не логическую ссылку на предыдущую попытку. Это упрощает prompt/runtime mapping и делает поведение одинаковым для AI и command нод.

---

## Snapshot'ы baseline

`ArtifactMaterializer` теперь поддерживает три вида baseline:

| Snapshot | Метод | Что хранится |
|---------|-------|--------------|
| expected mutations | `snapshotMutations()` | `Map<mutationLocator, Map<absPath, checksumOrNull>>` |
| glob produced | `snapshotGlobProducedArtifacts()` | `Map<pattern, Map<relativePath, checksumOrNull>>` |
| explicit produced | `snapshotExplicitProducedArtifacts()` | `Map<absPath, checksumOrNull>` |

### Explicit snapshot зачем нужен

До изменения checksum-based сравнение существовало только для glob produced artifacts. Для `run` literal артефактов в `rework keep` этого недостаточно: carry-forward копия уже существует, и чистая exists-проверка пропустила бы попытку, где агент ничего не изменил.

---

## Стратегии валидации produced_artifacts

### Интерфейс

```java
public interface ProducedArtifactValidationStrategy {
    boolean supports(AttemptArtifactPolicy policy, PathRequirement requirement, boolean glob);
    void validate(ProducedArtifactValidationContext context);
}
```

`ProducedArtifactValidationContext` инкапсулирует:
- `RunEntity`, `NodeExecutionEntity`, `PathRequirement`
- explicit path или glob base
- snapshots до выполнения
- доступ к checksum/exists/glob
- callback для `recordArtifactVersion()`

### Selector

`ProducedArtifactValidationStrategySelector.select(policy, requirement, glob)` перебирает Spring-managed стратегии и выбирает первую подходящую.

Используется `@Order`, чтобы более специальные правила (`rework keep`) перехватывались раньше default-стратегий.

### Реализованные стратегии

#### `StrictChangedGlobValidationStrategy`

Применяется к glob path, когда для соответствующего scope mode = `STRICT_CHANGED`.

Алгоритм:
1. Вычислить matches через `workspacePort.glob(base, pattern)`.
2. Для каждого match сравнить checksum с baseline.
3. Сформировать список `newOrChanged`.
4. Если artifact required и список пуст — `NODE_VALIDATION_FAILED`.
5. Для каждого `newOrChanged` вызвать `recordArtifactVersion()`.

#### `ProjectReworkKeepExistsGlobValidationStrategy`

Спец-случай для `scope=project`, `glob=true`, `policy.projectProducedMode == EXISTS_ONLY_FOR_PROJECT_KEEP_REWORK`.

Алгоритм:
1. Найти все matches по glob.
2. Если required и matches пуст — fail.
3. Иначе записать все matches как валидный результат текущей попытки.

#### `RunReworkKeepChangedExplicitValidationStrategy`

Спец-случай для `scope=run`, `glob=false`, `rework keep`.

Алгоритм:
1. Взять checksum literal path из `beforeExplicitProduced`.
2. Если baseline отсутствует — fail (`REWORK_BASELINE_MISSING` должен был быть предотвращён раньше, но strategy тоже защищает контракт).
3. Считать post-run checksum.
4. Если checksum не изменился и artifact required — `NODE_VALIDATION_FAILED`.
5. Если checksum изменился — записать artifact version с путём текущего `attempt-N`.

#### `DefaultExplicitExistsValidationStrategy`

Fallback для literal path вне special-case логики `run rework keep`.

Алгоритм:
1. Проверить `workspacePort.exists(path)`.
2. Если required и файла нет — fail.
3. Если файл есть — записать artifact version.

---

## Проверка expected_mutations

Логика expected mutations осталась в `ArtifactMaterializer.validateNodeOutputs()` и не вынесена в strategy, потому что её поведение не зависит от `scope`/`rework keep` матрицы:

Теперь `expected_mutations` работает через candidate-set snapshot:

1. `ArtifactPathResolver.resolveExpectedMutationCandidatePaths(...)` возвращает список кандидатов.
2. Literal path даёт singleton candidate.
3. Glob + `node_id` резолвится через `ArtifactVersion(kind=PRODUCED)` указанной ноды.
4. Glob без `node_id` резолвится через filesystem glob от project root.
5. `snapshotMutations()` хранит checksum по каждому candidate path только на время текущей попытки.
6. После выполнения runtime строит post-run candidate-set и сравнивает union before/after.
7. Для glob применяется `changed_any` semantics: успех, если любой candidate changed / appeared / disappeared.

Если `required=true`, `fail_on_missing_expected_mutation=true` и `changed=false`, выбрасывается `NODE_VALIDATION_FAILED`.
Для glob runtime пишет audit payload с `pattern`, `node_id`, `resolution_mode`, `matched_count_before`, `matched_count_after`, `changed_count`.

---

## Запись artifact versions

Запись выполняется через `AuditTxService.recordArtifactVersion(...)`, вызываемый из `ArtifactMaterializer.recordArtifactVersion(...)`.

### Что важно после изменений

1. Для `run`-scoped `rework keep` версия должна ссылаться на файл в текущем `attempt-N`, а не на предыдущий attempt.
2. Для `project`-scoped `rework keep` запись может быть обновлена даже без изменения checksum, потому что exists-based semantics считает этот artifact валидным результатом текущей попытки.
3. Для glob strict записываются только `newOrChanged` matches.
4. Для `expected_mutations` записывается `ArtifactKind.MUTATION` с post-change checksum; для glob используется concrete matched path как artifact key.

---

## Интеграция с prompt/runtime mapping

Отдельного prompt-level aliasing для carry-forward не добавлялось. Текущее решение опирается на то, что:

1. `run`-scoped produced artifacts реально копируются в `attempt-N`;
2. `AgentPromptBuilder` уже формирует run-scope пути как `.hgsdlc/nodes/<nodeId>/attempt-<N>/...`;
3. агент работает с текущим файлом в текущем attempt-каталоге.

Это минимизирует расхождение между тем, что видит агент, и тем, что затем валидирует runtime.

---

## Тестовое покрытие

### Интеграционные тесты

`ReworkKeepProducedArtifactsTest`

Покрывает e2e-сценарий:
- первая попытка создаёт `project` и `run` artifacts;
- gate request rework с `keep_changes=true`;
- вторая попытка получает carry-forward baseline для `run` artifact;
- `project` artifact не меняется и всё равно проходит;
- `run` artifact должен быть реально обновлён;
- записанная версия указывает на `attempt-2`.

### Unit-level тесты

`ArtifactMaterializerReworkKeepTest`

Покрывает checksum semantics для literal `run` artifact:
- unchanged checksum → validation failure;
- changed checksum → validation success.

Сохраняются и существующие regression-тесты на:
- literal produced artifact existence semantics;
- glob strict changed semantics;
- gate/rework orchestration.

---

## Проектные решения

### Решение: Policy-объект вместо ветвления по месту
**Выбор:** Ввести `AttemptArtifactPolicy` и вычислять его один раз на попытку.  
**Обоснование:** Логика `normal/rework/retry`, `keep_changes`, `scope`, `glob/literal` быстро становится нечитабельной, если размазывать её по `if` в `ArtifactMaterializer`. Policy делает downstream-код детерминированным и тестируемым.  
**Альтернативы:** Определять режим локально внутри validate-метода — отклонено из-за разрастания условий и дублирования.

### Решение: Strategy selector для produced_artifacts
**Выбор:** Делегировать проверку produced artifacts специализированным стратегиям.  
**Обоснование:** Матрица правил уже содержит асимметрию по `scope`, `glob/literal` и `rework keep`; она будет только усложняться. Strategy selector локализует правила и позволяет писать точечные unit-тесты.  
**Альтернативы:** Один большой `switch/if` в `ArtifactMaterializer` — отклонено как трудно сопровождаемое решение.

### Решение: Carry-forward на уровне runtime, а не prompt
**Выбор:** Копировать baseline-файлы в новый `attempt-N` до запуска агента.  
**Обоснование:** Агент и command execution должны видеть реальные файлы в текущем workspace. Prompt-only ссылка на предыдущую попытку не решает проблему filesystem-contract и делает поведение AI и command нод разным.  
**Альтернативы:** Инструктировать агента читать из старого attempt и писать в новый — отклонено как хрупкое и зависящее от дисциплины агента.

### Решение: project keep rework ослабляется, run keep rework ужесточается
**Выбор:** Для `project` scope в `rework keep` использовать exists semantics, для `run` scope — strict changed semantics относительно carry-forward baseline.  
**Обоснование:** `project`-артефакты часто выступают как общий результат предыдущей итерации, который не обязательно менять при адресной доработке. `run`-артефакты внутри attempt-каталога, наоборот, должны доказывать, что новая попытка действительно отработала и произвела новый локальный результат.  
**Альтернативы:** Ослабить оба scope — отклонено, потому что `run`-artifact тогда можно было бы «успешно» не трогать после carry-forward.
