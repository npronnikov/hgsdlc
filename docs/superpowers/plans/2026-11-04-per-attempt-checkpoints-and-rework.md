# Per-Attempt Checkpoints and Rework Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Сохранять checkpoint каждого захода в AI/command-ноду; retry откатывает упавшую попытку, rework — последнюю успешную попытку целевой ноды в текущей линии выполнения.

**Architecture:** Новый run получает режим `PER_ATTEMPT`; `NULL` у существующих run означает прежний режим. У каждой новой попытки свой Git ref и неизменяемые `pre_attempt_sha`/`checkpoint_ref`. Отдельный `current_line` показывает, какие попытки участвуют в текущем исполнении; rework исключает суффикс линии, сохраняя строки и Git refs. Runtime читает результаты нод и версии артефактов только из действующих попыток, кроме явно закреплённого источника для `keep_changes=true`.

**Tech Stack:** Java 21, Spring Boot, Spring Data JPA, Liquibase, Git plumbing, JUnit 5, H2.

---

## Контракт

- Только **новые** run получают `PER_ATTEMPT`. Никакого пересчёта, обновления или восстановления данных существующих run. `checkpoint_mode IS NULL` — прежняя реализация во всех путях, включая rework, retry и чтение артефактов.
- Перед каждым заходом в AI/command-ноду новый run фиксирует рабочее дерево каждого выбранного репозитория. Ref уникален по `node_execution.id`: `refs/hgdlc/checkpoints/<run>/<node>/<alias>/attempt-<executionId>`. Основной SHA/ref записываются в существующие поля строки попытки; данные остальных репозиториев фиксируются в checkpoint audit. Повтор вызова для того же execution ID использует уже созданный ref; ref другой попытки никогда не используется.
- `status` описывает исторический результат, `current_line` — принадлежность текущей линии. История API показывает все попытки; runtime-контекст выбирает действующие. В новой линии каждый новый `node_execution` создаётся с `current_line=true`.
- Rework к AI/command выбирает последнюю `SUCCEEDED` попытку целевой ноды с `current_line=true`. Если такой попытки или её checkpoint нет, вернуть конфликт до Git-мутаций. При `keep_changes=false` восстановить точное дерево checkpoint **перед** выбранной попыткой во всех репозиториях; при `true` файлы не менять. В обоих случаях исключить выбранную попытку и все более поздние действующие попытки до источника rework включительно. Строки, SHA/ref и Git refs не удалять.
- Ручной и автоматический retry используют checkpoint **конкретной упавшей попытки**, затем исключают её из текущей линии; новая попытка получает новый snapshot. Существующие лимиты автоматических retry и `max_loop_count` считать по прежним правилам, не обнулять из-за `current_line=false`.
- `artifact_ref` с указанным `node_id` у нового run требует действующего производителя и соответствующей версии артефакта, включая literal project path и project glob. То же правило выбора версии действует для gate input по `artifact_key`: версия исключённой попытки не подставляется. Для project scope выбранная версия определяет происхождение и путь, а содержимое берётся из **текущего файла workspace**. Последующие ноды могут менять этот общий файл; отличие его байтов от сохранённой версии не является ошибкой. `by_ref` передаёт текущий путь, `by_value` читает текущие байты. Отсутствие действующего производителя, версии или физического файла — `MISSING_EXECUTION_CONTEXT`; несовпадение checksum к таким ошибкам не относится. Прямой project path без `node_id` также читает текущий workspace, без требования к производителю. Для `produced_artifacts` сохраняется существующая проверка наличия литерального файла; новую проверку свежести или checksum всех файлов не добавлять, в том числе при `keep_changes=true`.
- Сохранение refs не делает их долговечнее workspace: штатная очистка run удаляет локальные репозитории. Публикация/уведомления вне workspace не откатываются.

## Карта файлов

| Ответственность | Файлы |
| --- | --- |
| Схема и режим | `backend/src/main/resources/db/changelog/123-per-attempt-checkpoints.sql`, `db.changelog-master.yaml`, `RunEntity.java`, `NodeExecutionEntity.java`, `RunStateTxService.java`, `NodeExecutionTxService.java` |
| Поиск действующей попытки | новый `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CurrentRunLineService.java`; `ExecutionNodeExecutionRepository.java`, `NodeExecutionJpaRepository.java`, `NodeExecutionRepositoryImpl.java` |
| Git snapshots и восстановление | `CheckpointService.java`, `RevisitWorkspaceService.java`, `RevisitOrchestrationService.java`, `RunStepService.java`, `RunLifecycleService.java`, `GateDecisionService.java` |
| Runtime-контекст | `StepContextResolver.java`, `ArtifactPathResolver.java`, `AttemptArtifactPolicyResolver.java`, `RunArtifactCarryForwardService.java`, `AiNodeExecutionService.java`, `RunScopeSnapshotService.java` |
| Версии артефактов | новый `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ActiveArtifactVersionResolver.java`; `ArtifactVersionEntity.java`, `ExecutionArtifactVersionRepository.java`, `ArtifactVersionJpaRepository.java`, `ArtifactVersionRepositoryImpl.java`, `AuditTxService.java`, `ArtifactMaterializer.java`, `GateSubmissionValidator.java`, `GatePayloadBuilder.java`, `HumanInputArtifactResolver.java`, `BenchJudgeService.java` |
| Проверки и документация | Новые тесты `PerAttemptCheckpointIntegrationTest.java`, `CurrentRunLineServiceTest.java`, `PerAttemptReworkIntegrationTest.java`, `PerAttemptRetryIntegrationTest.java`, `ActiveArtifactVersionTest.java`; существующие тесты checkpoint/rework/retry; `docs/spec/execution/{node_checkpoint,gate_decision}/spec.md`, `docs/user-guide/flow-authoring/retries-and-rework.md` |

Названия Java-файлов в таблице без каталога относятся к существующим путям `backend/src/main/java/ru/hgd/sdlc/...`, указанным в задачах ниже. UI не требуется: `GET /api/runs/{runId}/nodes` уже отдаёт SHA/ref каждой попытки.

### Task 1: Схема нового режима без миграции существующих run

**Files:** `backend/src/main/resources/db/changelog/123-per-attempt-checkpoints.sql`, `backend/src/main/resources/db/changelog/db.changelog-master.yaml`, `backend/src/main/java/ru/hgd/sdlc/domain/execution/{RunEntity,NodeExecutionEntity}.java`, `backend/src/main/java/ru/hgd/sdlc/application/execution/{RunStateTxService,NodeExecutionTxService}.java`; test `backend/src/test/java/ru/hgd/sdlc/runtime/PerAttemptCheckpointIntegrationTest.java`.

- [x] **Step 1: Написать тест режима.** Создать старый run с `checkpoint_mode=NULL` через SQL, новый через `RunStateTxService.createRun`; проверить `NULL` у старого, `PER_ATTEMPT` у нового и `current_line=true` у первой новой попытки. Проверить, что исторические строки не изменились после Liquibase.
- [x] **Step 2: Запустить тест.** `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.PerAttemptCheckpointIntegrationTest"`; ожидается FAIL до миграции.
- [x] **Step 3: Добавить только nullable-колонки и индекс; не выполнять UPDATE старых строк.**

```sql
--liquibase formatted sql
--changeset runtime:123-per-attempt-checkpoints
ALTER TABLE runs ADD COLUMN checkpoint_mode VARCHAR(32);
ALTER TABLE node_executions ADD COLUMN current_line BOOLEAN;
CREATE INDEX idx_node_executions_run_line_node_attempt
    ON node_executions(run_id, current_line, node_id, attempt_no);
```

  В `RunEntity` добавить `String checkpointMode` и `usesPerAttemptCheckpoints()` как сравнение с `"PER_ATTEMPT"`; в `NodeExecutionEntity` — nullable `Boolean currentLine`. В `createRun` установить `checkpointMode("PER_ATTEMPT")`; в `createNodeExecution` получить режим run и установить `currentLine(true)` только для нового режима. В master добавить include после `122`.
- [x] **Step 4: Повторить тест и компиляцию.** Команды `./gradlew test --tests "ru.hgd.sdlc.runtime.PerAttemptCheckpointIntegrationTest"` и `./gradlew compileJava` из `backend`; ожидается PASS.
- [x] **Step 5: Коммит.** `feat(runtime): mark new runs for per-attempt checkpoints`.

### Task 2: Уникальный снимок каждого захода

**Files:** `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`, `backend/src/test/java/ru/hgd/sdlc/runtime/PerAttemptCheckpointIntegrationTest.java`, `backend/src/test/java/ru/hgd/sdlc/runtime/application/CheckpointServiceMultirepoTest.java`.

- [x] **Step 1: Дописать реальный Git-тест.** В одном run два захода в ту же ноду; между ними изменить tracked файл и создать untracked файл. Проверить разные `pre_attempt_sha`, уникальные refs, дерево каждого commit, неизменность `HEAD`, index и work branch. Повторить для двух репозиториев и повторного вызова того же execution ID.
- [x] **Step 2: Запустить тест.** `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.PerAttemptCheckpointIntegrationTest" --tests "ru.hgd.sdlc.runtime.application.CheckpointServiceMultirepoTest"`; ожидается FAIL на втором заходе.
- [x] **Step 3: В `CheckpointService.takePreAttemptCheckpoint` ветвить ref по режиму.** Для нового режима использовать `attempt-<execution.getId()>`; прежний `/base` оставить только legacy. Существующий `createHiddenCheckpointCommit` уже снимает дерево через отдельный `GIT_INDEX_FILE`, `git add -A`, `write-tree`, `commit-tree`, `update-ref`: переиспользовать его. Проверять существование ref для идемпотентного повтора того же execution ID. Audit `checkpoint_created`/`checkpoint_loaded` записывает по каждому repo фактические SHA/ref.

```java
private String checkpointRef(RunEntity run, NodeExecutionEntity execution, String alias) {
    String prefix = "refs/hgdlc/checkpoints/" + run.getId() + "/"
            + execution.getNodeId() + "/" + alias + "/";
    return prefix + (run.usesPerAttemptCheckpoints()
            ? "attempt-" + execution.getId() : "base");
}
```

- [x] **Step 4: Повторить тесты; проверить `git for-each-ref refs/hgdlc/checkpoints/` в тестовом repo.** Ожидается отдельный ref на каждый заход и ровно прежний `/base` у legacy run.
- [x] **Step 5: Коммит.** `feat(runtime): capture checkpoint for every node attempt`.

### Task 3: Действующая линия и выбор попытки

**Files:** новый `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CurrentRunLineService.java`, `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/ExecutionNodeExecutionRepository.java`, `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/{NodeExecutionJpaRepository,NodeExecutionRepositoryImpl}.java`, test `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CurrentRunLineServiceTest.java`.

- [x] **Step 1: Написать тесты линии.** Сценарий `1/1, 2/1, 3/1, 2/2, 3/2`: выбор rework для 2 даёт `2/2`, суффикс исключения — `2/2, 3/2, источник`. После исключения новая `2/3` становится последней действующей; если 2 в новой линии не посещалась, старая успешная 2 не выбирается. Проверить одинаковые `started_at`: порядок определяется `audit_events.sequence_no` для `node_execution_started`, не timestamp.
- [x] **Step 2: Запустить тест.** `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.CurrentRunLineServiceTest"`; ожидается FAIL до сервиса.
- [x] **Step 3: Добавить методы `latestActiveSucceeded(runId,nodeId)` и `activeSuffixInclusive(runId,anchorExecutionId,sourceExecutionId)`.** Первый выбирает `current_line=true AND status=SUCCEEDED ORDER BY attempt_no DESC`. Второй читает `ExecutionAuditEventRepository.findByRunIdOrderBySequenceNoAsc`, берёт события `node_execution_started` от anchor до source включительно, проверяет принадлежность обоих run и `current_line=true`, возвращает ID в порядке событий. Для manual retry отдельный суффикс из одного failed ID. Отсутствие anchor или source — конфликт до Git.

```java
Optional<NodeExecutionEntity> latestActiveSucceeded(UUID runId, String nodeId);
List<UUID> activeSuffixInclusive(UUID runId, UUID anchorExecutionId, UUID sourceExecutionId);
```

- [x] **Step 4: Повторить тест и `./gradlew compileJava`; ожидать PASS.** Исторические статусы при исключении не менять.
- [x] **Step 5: Коммит.** `feat(runtime): identify active node attempts`.

### Task 4: Сохранить происхождение артефактов и ограничить runtime чтение действующей линией

**Files:** миграция `123-per-attempt-checkpoints.sql` (в отдельном changeset), `ArtifactVersionEntity.java`, `ExecutionArtifactVersionRepository.java`, `ArtifactVersionJpaRepository.java`, `ArtifactVersionRepositoryImpl.java`, новый `ActiveArtifactVersionResolver.java`, `AuditTxService.java`, `ArtifactMaterializer.java`, `GateSubmissionValidator.java`, `GatePayloadBuilder.java`, `HumanInputArtifactResolver.java`, `ArtifactPathResolver.java`, `StepContextResolver.java`, `RunArtifactCarryForwardService.java`, `AttemptArtifactPolicyResolver.java`, `AiNodeExecutionService.java`, `RunScopeSnapshotService.java`, `BenchJudgeService.java`; test `backend/src/test/java/ru/hgd/sdlc/runtime/ActiveArtifactVersionTest.java`.

- [x] **Step 1: Написать тест чтения действующей линии.** Артефакт ноды 2 записан при `2/1`; в тесте пометить `2/1.current_line=false` и создать новый путь, обходящий 2. `step[2]`, run-scoped `artifact_ref`, project glob и literal project `artifact_ref` с `node_id: 2`, а также gate input не должны брать версию `2/1`, даже если project-файл физически остался. Отдельный сценарий: `2/1` остаётся действующей и записала project-файл A; более поздняя исключённая `2/2` или другая downstream-нода изменила тот же файл на B. При `keep_changes=true` source-qualified project ref и gate input, выбравшие версию `2/1`, читают текущие байты B; прямой project path без `node_id` тоже читает B. Для `by_ref` проверить текущий путь, для `by_value` — содержимое B. При `keep_changes=false` проверить чтение того содержимого, которое реально восстановлено из checkpoint; отсутствующий после restore файл даёт ошибку, а отличие содержимого от checksum выбранной версии само по себе ошибки не даёт. Проверить, что литеральный `produced_artifact` валидируется по наличию файла, без проверки его свежести. Старый run сохраняет прежние чтения. Интеграцию переноса файлов из закреплённого rework-источника проверить после Task 5.
- [x] **Step 2: Запустить тест.** `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ActiveArtifactVersionTest"`; ожидается FAIL на чтении устаревшей ветки.
- [x] **Step 3: Добавить происхождение версии без ослабления legacy uniqueness.** Nullable `node_execution_id` связывает новую строку с попыткой. `identity_key='legacy'` у старых строк, у новых — строковый UUID попытки. Перенести уникальность с `(run,node,key)` на `(run,node,key,identity_key)`: для старых run остаётся ровно прежнее ограничение, новые могут хранить версию на каждый заход. Повторная запись того же ключа внутри попытки обновляет её строку; `version_no` увеличивается от максимума по `(run,node,key)`. Не выполнять `UPDATE` старых строк или исторических run.

```sql
--changeset runtime:123-attempt-artifact-provenance
ALTER TABLE artifact_versions ADD COLUMN node_execution_id UUID;
ALTER TABLE artifact_versions ADD COLUMN identity_key VARCHAR(36) NOT NULL DEFAULT 'legacy';
ALTER TABLE artifact_versions DROP CONSTRAINT uq_artifact_versions_run_node_key;
ALTER TABLE artifact_versions ADD CONSTRAINT uq_artifact_versions_run_node_identity_key
    UNIQUE (run_id, node_id, artifact_key, identity_key);
CREATE INDEX idx_artifact_versions_run_execution
    ON artifact_versions(run_id, node_execution_id);
```

- [x] **Step 4: Передать `execution.getId()` во все записи артефактов** из `ArtifactMaterializer`, `GateSubmissionValidator`, `GatePayloadBuilder` в `AuditTxService.recordArtifactVersion`; для legacy оставить старую перегрузку. В `StepContextResolver`, `ArtifactPathResolver`, gate input, `HumanInputArtifactResolver`, `RunScopeSnapshotService` и terminal benchmark reader выбирать только версию с действующим `node_execution_id` у новых run. В `ArtifactPathResolver.resolveArtifactRefPath` для project literal с `sourceNodeId` сначала искать версию от действующего производителя и сверять её путь с запрошенным; отсутствие версии возвращает `null` до чтения файла. Project glob с `sourceNodeId` фильтровать тем же правилом; прямые project paths без `sourceNodeId` оставлять как доступ к текущему workspace. Для выбранной project-версии проверять наличие физического файла, затем отдавать его текущий путь (`by_ref`) или читать текущие байты (`by_value`), без сравнения с сохранённой checksum. Gate input по `artifact_key` использует тот же выбор действующей версии и текущее содержимое project-файла; запись исключённой попытки не подставлять. Отсутствие действующей версии или файла завершать `MISSING_EXECUTION_CONTEXT`. Проверку литерального `produced_artifact` по наличию файла не расширять до проверки свежести. Исторический API может возвращать все версии. Для нового режима централизовать запросы в `ActiveArtifactVersionResolver`, чтобы каждый потребитель использовал одно правило.

```java
Optional<ArtifactVersionEntity> latestActiveByKey(UUID runId, String artifactKey);
Optional<ArtifactVersionEntity> latestActiveByNodeAndKey(UUID runId, String nodeId, String artifactKey);
List<ArtifactVersionEntity> producedByExecution(UUID nodeExecutionId);
```
- [x] **Step 5: Повторить тест и `./gradlew compileJava`; ожидать PASS.** Дополнительно проверить, что nullable legacy строки читаются прежним путём.
- [x] **Step 6: Коммит.** `feat(runtime): scope artifacts to active attempts`.

### Task 5: Rework к последней успешной действующей попытке

**Files:** `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`, `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RevisitOrchestrationService.java`, `backend/src/main/java/ru/hgd/sdlc/application/execution/{RunStateTxService}.java`, `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`; test `backend/src/test/java/ru/hgd/sdlc/runtime/PerAttemptReworkIntegrationTest.java`.

- [x] **Step 1: Написать интеграционные тесты.** `2/1` и `2/2` успешны; rework из gate к 2 с `keep_changes=false` восстанавливает снимок перед `2/2`, сохраняет результат `2/1`, помечает `2/2` и суффикс неактивными; refs всех попыток остаются. Ветка `keep_changes=true` не вызывает Git restore, но исключает тот же суффикс и переносит run-scoped артефакт из выбранной `2/2` в новую попытку. При отсутствии действующей успешной 2 вернуть 409 до Git. Проверить прямой AI/command rework, gate rework и два repo.
- [x] **Step 2: Запустить тест.** `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.PerAttemptReworkIntegrationTest"`; ожидается FAIL на выборе снимка/линии.
- [x] **Step 3: В `apply`, `prepareRevisit`, `freezeRevisit` для нового режима использовать `latestActiveSucceeded`; legacy-запросы не менять.** Для secondary repo выводить ref из `targetExecution.id`, сверять Git SHA/ref при freeze и prepare. Операция должна закрепить `target_execution_id` до Git и повторно проверить `status/current_line/resource_version` в финальной транзакции. Для нового режима не вызывать `deleteDownstreamCheckpointRefs` и не обнулять поля checkpoint.
- [x] **Step 4: Передать `activeSuffixInclusive` в транзакцию перехода.** Для gate обновить `current_line=false` у anchor и суффикса в `commitGateReworkTransition`; для прямого AI/command добавить атомарный `applyRevisitTransition` с тем же обновлением и audit `target_execution_id`. `keep_changes=true` выполняет логическое исключение без Git. Audit фиксирует ID выбранной попытки и исключённых попыток. `AttemptArtifactPolicyResolver` и `AiNodeExecutionService` читают последний переход rework из audit; `RunArtifactCarryForwardService` получает ровно его `target_execution_id` как источник сохранённых файлов, даже когда этот execution уже исключён.

```java
record RevisitSelection(UUID targetExecutionId, List<UUID> excludedExecutionIds) {}
// В revisit_requested для нового режима:
// target_execution_id, excluded_execution_ids, keep_changes, checkpoint_ref
```
- [x] **Step 5: Для нового режима восстанавливать точное дерево.** `git restore --source=<frozenSha> --staged --worktree -- .` и очистка неигнорируемых untracked files, с исключением `.hgsdlc` при repo в корне run; проверить branch/HEAD и дерево после операции. Legacy `git checkout` оставить без изменений. Отдельный тест: tracked файл, появившийся после checkpoint, должен исчезнуть.
- [x] **Step 6: Повторить тест и существующие `RuntimeGateDecisionServiceTest`, `RevisitWorkspaceServiceTest`; ожидать PASS.**
- [x] **Step 7: Коммит.** `feat(runtime): rework from latest active successful attempt`.

### Task 6: Retry от checkpoint упавшей попытки

**Files:** `backend/src/main/java/ru/hgd/sdlc/application/execution/service/{RunStepService,RunLifecycleService,RevisitOrchestrationService}.java`, `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`, `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`; test `backend/src/test/java/ru/hgd/sdlc/runtime/PerAttemptRetryIntegrationTest.java`.

- [x] **Step 1: Написать тест.** После успешного `2/1` упавшая `2/2` имеет другой checkpoint. Автоматический и ручной retry восстанавливают checkpoint именно `2/2`; `2/1` остаётся, `2/2` становится `current_line=false`, `2/3` получает новый ref. Проверить AI auto-retry budget, отмену из-за capacity и legacy retry.
- [x] **Step 2: Запустить тест.** `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.PerAttemptRetryIntegrationTest"`; ожидается FAIL до выделения retry-пути.
- [x] **Step 3: Отделить auto-retry от выбора rework-цели.** Сейчас `RunStepService.scheduleAutoRetryIfEligible` вызывает `revisit(...)`; для нового режима добавить `retryFailedExecution(run, failedExecutionId)`, использующий `rollbackFailedExecution` и checkpoint этой попытки, затем атомарно перевести run к той же ноде и исключить failed ID. В manual `retryRunLocked` использовать уже выбранный `failedExecution.id` и исключить его в `resetRunForManualAiRetry`. Legacy путь оставить прежним. Счётчик consecutive failures читать по всей retry-цепочке независимо от `current_line`.

```java
void retryFailedExecution(RunEntity run, UUID failedExecutionId);
// Выбранный checkpoint: failedExecution.getPreAttemptSha()/getCheckpointRef().
// Исключаем только failedExecutionId; новые refs и историю не удаляем.
```
- [x] **Step 4: Повторить тест и существующие тесты retry; ожидать PASS.**
- [x] **Step 5: Коммит.** `fix(runtime): retry failed attempt from its own checkpoint`.

### Task 7: Контракт, совместимость и итоговая проверка

**Files:** `docs/spec/execution/node_checkpoint/spec.md`, `docs/spec/execution/gate_decision/spec.md`, `docs/user-guide/flow-authoring/retries-and-rework.md`, тесты задач 1–6, существующие runtime tests.

- [x] **Step 1: Добавить сценарий upgrade.** Создать legacy run до миграции, применить Liquibase, проверить `checkpoint_mode=NULL`, старые `/base`, прежний выбор rework/retry и неизменность исторических значений. Новый run после миграции проверять отдельно. Использовать H2 тестовую инфраструктуру; PostgreSQL smoke на реальной схеме обязателен перед выпуском. Пересмотреть `RuntimeGateDecisionServiceTest.discardReworkInvalidatesDownstreamCheckpointAndRecreatesItOnNextPass` и `FailureSnapshotRetryIntegrationTest`: они создают run через API и потому должны ожидать новую семантику; отдельные legacy fixtures обязаны сохранить прежние assertions.
- [x] **Step 2: Добавить сценарий повторного rework и сбоя между Git и БД.** Freeze target по execution ID, повтор той же gate decision не создаёт второй переход; Git ref после частичного сбоя остаётся доступным, не выбирается чужая попытка. Проверить сохранность истории после нескольких циклов и работу `keep_changes` обоих значений.
- [x] **Step 3: Обновить документацию.** Описать per-attempt refs, `current_line`, выбор rework/retry, legacy run и срок жизни refs до cleanup workspace. Пример просмотра: `git for-each-ref refs/hgdlc/checkpoints/<run-id>/` в repo каталоге run. Если позднее реализуется план `2026-11-02-flow-debug-continuation.md`, сначала согласовать его правило «первая активная попытка» с новым режимом; этот файл сейчас не менять.
- [x] **Step 4: Выполнить `cd backend && ./gradlew test`; ожидать PASS.** Затем `./gradlew build`; ожидать PASS. Проверить `git status --short` на случай случайных изменений вне задачи.
- [x] **Step 5: Коммит.** `docs(runtime): describe per-attempt checkpoints and rework`.

## Риски и ограничения

| Риск | Как закрыть в реализации |
| --- | --- |
| Существующий run без снимков повторных заходов | Nullable `checkpoint_mode`; mode `NULL` всегда идёт по legacy ветке. Никакой миграции run/attempt/artifact rows. |
| Старые `SUCCEEDED` строки после rework | `current_line` отдельно от статуса; выбирать только действующие попытки для runtime. Исторические API сохраняют все строки. |
| `artifact_versions` сейчас upsert по `(run,node,key)` | Для новых run привязать версию к `node_execution_id` и не перезаписывать данные другой попытки; составной `identity_key` сохраняет уникальность legacy rows. Каждый runtime reader использует действующую версию. |
| `keep_changes=true` исключает прежнюю попытку, но её файлы нужны новой | Закрепить `target_execution_id` в событии rework и передать его в carry-forward/session context; не брать произвольный последний успех. Прямые project paths без `node_id` продолжают читать сохранённые файлы workspace. |
| Project-файл меняется после записи версии артефакта | Для project scope явно считать workspace общим изменяемым состоянием: действующая версия определяет происхождение и путь, вход читает текущие байты. Отличие от сохранённой checksum не блокирует downstream-правки; отсутствие действующей версии или файла остаётся ошибкой. |
| Git и БД не образуют общую транзакцию; multi-repo может восстановиться частично | Freeze всех repo до мутаций, сохранять operation/gate intent, повторно проверять SHA и branch; тестировать повтор после сбоя и не завершать переход при неполном restore. |
| Дополнительный snapshot каждого захода увеличивает время и локальное Git-хранилище | Измерить на крупном тестовом repo; использовать Git deduplication и существующие правила cleanup workspace. |
| `git checkout <sha> -- .` не удаляет новый tracked файл | Для новых run использовать точный restore дерева; legacy команду не менять. |

## Критерии готовности

- [x] Новые run хранят разные SHA/ref для разных заходов в AI/command-ноду, в каждом repo; старые run продолжают использовать `/base`.
- [x] Rework к ноде с повторными успешными заходами восстанавливает checkpoint последнего успешного **действующего** захода; без такого захода отказ до Git.
- [x] Retry восстанавливает checkpoint собственной упавшей попытки; лимит автоматического retry не сбрасывается.
- [x] После rework старые попытки и Git refs доступны как история, но не участвуют в выборе checkpoint, step context и артефактов текущей линии.
- [x] Project `artifact_ref` и gate input читают текущее содержимое файла после выбора действующей версии; последующие правки файла не вызывают ошибку checksum. Если действующей версии или файла нет, вход отклоняется; литеральный `produced_artifact` проверяется по наличию.
- [x] `keep_changes=true` сохраняет файлы; `false` восстанавливает точное дерево во всех репозиториях без смены HEAD/ветки.
- [x] Существующие run и их строки БД не обновлялись миграцией, сохраняют прежнее поведение.
- [x] Полный backend test и build проходят; upgrade smoke на PostgreSQL выполнен перед выпуском.
