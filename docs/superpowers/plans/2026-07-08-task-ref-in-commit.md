# Task-ref в коммите / PR / имени ветки — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Проставлять номер выбранной агентом задачи (Jira-ключ) и настраиваемый префикс типа (feature/bugfix) в тело коммита публикации, заголовок/тело PR и имя work-ветки — как для шедьюлерных, так и для ручных прогонов.

**Architecture:** Агент декларирует ключ через существующий `step_summary` (поле `task_ref`); runtime сохраняет первый непустой ключ на `RunEntity`. Префикс задаётся при запуске (поле `branch_prefix` на Run, источник — Schedule или форма RUN). Единая утилита `RunPublishNaming` детерминированно строит имя ветки и текстовую метку задачи. При публикации метка попадает в шаблоны коммита/PR, а work-ветка пушится под remote-ref с ключом (локальное имя `run/<uuid>` не меняется).

**Tech Stack:** Spring Boot 3.3 / Java 21, JPA (Hibernate) + Liquibase, JUnit 5 + MockMvc + H2, React + Vite (Ant Design).

## Global Constraints

- Каждый новый SQL-файл миграции регистрируется в `backend/src/main/resources/db/changelog/db.changelog-master.yaml`. Формат: `--liquibase formatted sql` + `--changeset hgd:NNN-description`. Фактический максимум номера на 2026-07-08 — `069`; сверить актуальный максимум перед созданием файла и взять следующий.
- Hibernate работает в режиме `validate`: любое новое поле JPA-сущности обязано иметь колонку в БД (иначе приложение не стартует).
- `domain` не зависит от Spring/Jackson/application/adapters; `application` не зависит от adapters/jakarta.persistence/spring.web (проверяется `ArchitectureTest`).
- Тесты: `@SpringBootTest` + H2 в режиме PostgreSQL, тестовый пользователь `test / test`.
- Обратная совместимость: при пустом `task_ref` поведение публикации не меняется (строка `Task:` и метка в PR/ветке опускаются, ветка = текущий `workBranch`).
- Ответы пользователю — на русском (памятка проекта).

## File Structure

**Создаются:**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunPublishNaming.java` — чистая утилита формирования имён (ветка + метка задачи).
- `backend/src/test/java/ru/hgd/sdlc/application/execution/support/RunPublishNamingTest.java` — unit-тесты утилиты.
- `backend/src/main/resources/db/changelog/NNN-run-task-ref-and-branch-prefix.sql` — миграция (2 колонки на `runs`, 1 на `run_schedules`).

**Модифицируются (backend):**
- `resources/schemas/step-summary-ai.schema.json` — опциональное `task_ref`.
- `domain/execution/RunEntity.java` — поля `task_ref`, `branch_prefix`.
- `domain/execution/RunScheduleEntity.java` — поле `branch_prefix`.
- `application/execution/RunStateTxService.java` — `recordTaskRef`, `recordBranchPrefix`.
- `application/execution/service/AiNodeExecutionService.java` — извлечение и сохранение `task_ref`.
- `application/execution/service/NodeExecutionSupportService.java` — passthrough `extractStepSummaryTaskRef`.
- `application/execution/command/CreateRunCommand.java` / `CreateRunScheduleCommand.java` — поле `branchPrefix`.
- `application/execution/service/RunScheduleService.java` — проброс `branchPrefix` (create/update/dispatch).
- `application/execution/service/RunLifecycleService.java` — вызов `recordBranchPrefix` после создания Run.
- `application/execution/support/RunBranchSyncService.java` — push под effective-именем.
- `application/execution/service/RunPublishService.java` — токены шаблонов + effective-имя в push/PR.
- `resources/runtime/publish-commit-message-template.txt`, `publish-pr-body-template.md` — токен `{{TASK_LABEL}}`.
- `resources/runtime/prompt-texts.ru.yaml`, `prompt-texts.en.yaml` — инструкция агенту.
- `adapters/rest/runtime/RuntimeController.java`, `RuntimeRestMapper.java` — поле `branch_prefix` в RUN-запросе.
- `adapters/rest/runtime/RunScheduleController.java`, `RunScheduleRestMapper.java` — поле `branch_prefix` в Schedule-запросе/ответе.

**Модифицируются (frontend):**
- `frontend/src/pages/RunLaunch.jsx`, `frontend/src/pages/Schedule.jsx` — поле ввода префикса.

---

## Task 1: Утилита `RunPublishNaming`

Leaf-компонент без зависимостей; строит имя ветки и метку задачи. Пишется по TDD.

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunPublishNaming.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/RunPublishNamingTest.java`

**Interfaces:**
- Produces:
  - `static String effectiveBranchName(String workBranch, java.util.UUID runId, String branchPrefix, String taskRef)` — имя ветки для push/PR head.
  - `static String taskLabel(String branchPrefix, String taskRef)` — метка для коммита/PR; `null` если `taskRef` пуст.

- [ ] **Step 1: Написать падающий тест**

Create `backend/src/test/java/ru/hgd/sdlc/application/execution/support/RunPublishNamingTest.java`:

```java
package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RunPublishNamingTest {

    private static final UUID RUN_ID = UUID.fromString("f29dd0a8-8198-438a-9b61-c5710d0d889f");

    @Test
    void branchName_prefixAndTaskRef() {
        assertThat(RunPublishNaming.effectiveBranchName("run/" + RUN_ID, RUN_ID, "feature", "PROCREDIT-1234"))
                .isEqualTo("feature/PROCREDIT-1234-f29dd0a8");
    }

    @Test
    void branchName_taskRefWithoutPrefix() {
        assertThat(RunPublishNaming.effectiveBranchName("run/" + RUN_ID, RUN_ID, "  ", "PROCREDIT-1234"))
                .isEqualTo("PROCREDIT-1234-f29dd0a8");
    }

    @Test
    void branchName_prefixWithoutTaskRef() {
        assertThat(RunPublishNaming.effectiveBranchName("run/" + RUN_ID, RUN_ID, "feature", null))
                .isEqualTo("feature/f29dd0a8");
    }

    @Test
    void branchName_neither_keepsWorkBranch() {
        assertThat(RunPublishNaming.effectiveBranchName("custom/branch", RUN_ID, null, ""))
                .isEqualTo("custom/branch");
    }

    @Test
    void branchName_sanitizesIllegalChars() {
        assertThat(RunPublishNaming.effectiveBranchName("run/" + RUN_ID, RUN_ID, "feature/x", "PRO CRED~it:1"))
                .isEqualTo("feature-x/PRO-CRED-it-1-f29dd0a8");
    }

    @Test
    void taskLabel_variants() {
        assertThat(RunPublishNaming.taskLabel("feature", "PROCREDIT-1234")).isEqualTo("feature/PROCREDIT-1234");
        assertThat(RunPublishNaming.taskLabel(null, "PROCREDIT-1234")).isEqualTo("PROCREDIT-1234");
        assertThat(RunPublishNaming.taskLabel("feature", "  ")).isNull();
        assertThat(RunPublishNaming.taskLabel(null, null)).isNull();
    }
}
```

- [ ] **Step 2: Запустить тест — убедиться, что падает (компиляция)**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.RunPublishNamingTest"`
Expected: FAIL — `RunPublishNaming` не существует (ошибка компиляции).

- [ ] **Step 3: Реализовать утилиту**

Create `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunPublishNaming.java`:

```java
package ru.hgd.sdlc.application.execution.support;

import java.util.UUID;

/**
 * Детерминированное формирование имён публикации: имя remote-ветки и текстовая метка задачи.
 * Значения стабильны при повторных прогонах/retry, т.к. зависят только от полей Run.
 */
public final class RunPublishNaming {

    private RunPublishNaming() {
    }

    /**
     * Effective-имя ветки для push и PR head.
     * <ul>
     *   <li>есть taskRef: {prefix}/{taskRef}-{short} либо {taskRef}-{short} без префикса;</li>
     *   <li>префикс без taskRef: {prefix}/{short};</li>
     *   <li>ни того, ни другого: исходный workBranch (текущее поведение).</li>
     * </ul>
     */
    public static String effectiveBranchName(String workBranch, UUID runId, String branchPrefix, String taskRef) {
        String prefix = sanitizeSegment(branchPrefix);
        String task = sanitizeSegment(taskRef);
        if (prefix == null && task == null) {
            return workBranch;
        }
        String shortRunId = runId.toString().substring(0, 8);
        if (task != null) {
            String tail = task + "-" + shortRunId;
            return prefix == null ? tail : prefix + "/" + tail;
        }
        return prefix + "/" + shortRunId;
    }

    /**
     * Метка задачи для тела коммита и PR. {prefix}/{taskRef} либо {taskRef}; null если taskRef пуст.
     */
    public static String taskLabel(String branchPrefix, String taskRef) {
        String task = trimToNull(taskRef);
        if (task == null) {
            return null;
        }
        String prefix = trimToNull(branchPrefix);
        return prefix == null ? task : prefix + "/" + task;
    }

    private static String sanitizeSegment(String value) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            return null;
        }
        String replaced = trimmed.replaceAll("[^A-Za-z0-9._-]", "-").replaceAll("-{2,}", "-");
        String stripped = replaced.replaceAll("^[-.]+", "").replaceAll("[-.]+$", "");
        return stripped.isEmpty() ? null : stripped;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
```

Note: `taskLabel` НЕ санитизирует (метка чисто текстовая); имя ветки санитизируется. В тесте `taskLabel` значения без спецсимволов, поэтому trim достаточно.

- [ ] **Step 4: Запустить тест — убедиться, что проходит**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.RunPublishNamingTest"`
Expected: PASS (6 тестов).

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunPublishNaming.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/support/RunPublishNamingTest.java
git commit -m "feat: RunPublishNaming — формирование имени ветки и метки задачи"
```

---

## Task 2: Модель данных и миграция

Добавляем колонки и JPA-поля. Без них Hibernate `validate` не даст стартовать другим задачам.

**Files:**
- Create: `backend/src/main/resources/db/changelog/NNN-run-task-ref-and-branch-prefix.sql` (NNN = текущий максимум + 1)
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java`

**Interfaces:**
- Produces (Lombok-геттеры/сеттеры):
  - `RunEntity.getTaskRef()/setTaskRef(String)`, `RunEntity.getBranchPrefix()/setBranchPrefix(String)`
  - `RunScheduleEntity.getBranchPrefix()/setBranchPrefix(String)`

- [ ] **Step 1: Определить номер миграции**

Run: `ls backend/src/main/resources/db/changelog/*.sql | grep -oE '/[0-9]{3}-' | tr -d '/-' | sort -n | tail -1`
Возьми результат + 1 как `NNN` (напр. `069` → `070`).

- [ ] **Step 2: Создать SQL-миграцию**

Create `backend/src/main/resources/db/changelog/NNN-run-task-ref-and-branch-prefix.sql` (подставь NNN):

```sql
--liquibase formatted sql
--changeset hgd:NNN-run-task-ref-and-branch-prefix
ALTER TABLE runs ADD COLUMN task_ref VARCHAR(64);
ALTER TABLE runs ADD COLUMN branch_prefix VARCHAR(64);
ALTER TABLE run_schedules ADD COLUMN branch_prefix VARCHAR(64);
```

- [ ] **Step 3: Зарегистрировать миграцию в master-changelog**

Modify `backend/src/main/resources/db/changelog/db.changelog-master.yaml`: добавь в конец списка `include` (следом за последним зарегистрированным файлом) запись, повторяя формат соседних строк:

```yaml
  - include:
      file: db/changelog/NNN-run-task-ref-and-branch-prefix.sql
```

(Открой файл, скопируй точный формат последней записи `include`, подставь имя нового файла.)

- [ ] **Step 4: Добавить поля в `RunEntity`**

Modify `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java` — после поля `scheduledFor` (строка ~112) добавь:

```java
    @Column(name = "task_ref", length = 64)
    private String taskRef;

    @Column(name = "branch_prefix", length = 64)
    private String branchPrefix;
```

- [ ] **Step 5: Добавить поле в `RunScheduleEntity`**

Modify `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java` — рядом с `workBranch` (строка ~45) добавь:

```java
    @Column(name = "branch_prefix", length = 64)
    private String branchPrefix;
```

- [ ] **Step 6: Проверить старт контекста (валидирует схему)**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.SdlcApplicationTests" 2>&1 | tail -20`
(Если такого класса нет — запусти любой `@SpringBootTest`, напр. `ru.hgd.sdlc.auth.AuthControllerTest`.)
Expected: PASS — контекст поднимается, schema-validation проходит (колонки есть).

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/resources/db/changelog/ \
        backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java \
        backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java
git commit -m "feat: колонки task_ref/branch_prefix на runs и run_schedules"
```

---

## Task 3: Извлечение и сохранение `task_ref`

Агент декларирует ключ в `step_summary`; сохраняем первый непустой на Run.

**Files:**
- Modify: `backend/src/main/resources/schemas/step-summary-ai.schema.json`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/StepSummaryTaskRefTest.java`

**Interfaces:**
- Consumes: `StepSummaryService.extractStringFromJson(String json, String field)` (существует, `StepSummaryService.java:110`).
- Produces:
  - `NodeExecutionSupportService.extractStepSummaryTaskRef(String stepSummaryJson): String`
  - `RunStateTxService.recordTaskRef(UUID runId, String taskRef): void` (идемпотентно, первый непустой выигрывает).

- [ ] **Step 1: Написать падающий тест извлечения**

Create `backend/src/test/java/ru/hgd/sdlc/application/execution/support/StepSummaryTaskRefTest.java`:

```java
package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StepSummaryTaskRefTest {

    private final StepSummaryService service = new StepSummaryService(new ObjectMapper());

    @Test
    void extractsTaskRef() {
        String json = "{\"step_id\":\"s1\",\"attempt\":1,\"status\":\"ok\",\"actions\":[],\"task_ref\":\"PROCREDIT-1234\"}";
        assertThat(service.extractStringFromJson(json, "task_ref")).isEqualTo("PROCREDIT-1234");
    }

    @Test
    void returnsNullWhenAbsent() {
        String json = "{\"step_id\":\"s1\",\"attempt\":1,\"status\":\"ok\",\"actions\":[]}";
        assertThat(service.extractStringFromJson(json, "task_ref")).isNull();
    }
}
```

Note: перед написанием сверь конструктор `StepSummaryService` (`StepSummaryService.java`) — если он принимает не только `ObjectMapper`, поправь инстанцирование в тесте под реальную сигнатуру.

- [ ] **Step 2: Запустить — убедиться в результате**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.StepSummaryTaskRefTest"`
Expected: PASS, если `extractStringFromJson` уже корректно достаёт произвольное поле. Если FAIL — доработай `extractStringFromJson` в `StepSummaryService`, чтобы он читал строковое поле по имени и возвращал `trimToNull`.

- [ ] **Step 3: Добавить `task_ref` в JSON-схему step-summary**

Modify `backend/src/main/resources/schemas/step-summary-ai.schema.json` — в блок `properties` добавь поле (после `actions`):

```json
    "actions": { "type": "array", "items": { "type": "string" } },
    "task_ref": { "type": "string" }
```

`task_ref` НЕ добавляем в `required` (обратная совместимость).

- [ ] **Step 4: Добавить passthrough в `NodeExecutionSupportService`**

Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java` — рядом с `extractStepSummaryRoute` (строка ~248):

```java
    public String extractStepSummaryTaskRef(String stepSummaryJson) {
        return stepSummaryService.extractStringFromJson(stepSummaryJson, "task_ref");
    }
```

- [ ] **Step 5: Добавить `recordTaskRef` в `RunStateTxService`**

Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java` — рядом с `recordBaseHeadSha` (строка ~301) добавь по тому же образцу:

```java
    /**
     * Сохраняет выбранный агентом номер задачи. Идемпотентно: первый непустой выигрывает,
     * повторные вызовы (в т.ч. следующие AI-ноды) не перезаписывают значение.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordTaskRef(UUID runId, String taskRef) {
        String value = taskRef == null ? null : taskRef.trim();
        if (value == null || value.isEmpty()) {
            return;
        }
        RunEntity run = getRun(runId);
        if (run.getTaskRef() != null && !run.getTaskRef().isBlank()) {
            return;
        }
        run.setTaskRef(value);
        runRepository.save(run);
    }
```

- [ ] **Step 6: Вызвать извлечение в `AiNodeExecutionService`**

Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java` — сразу после блока валидации step-summary (после строки ~346, перед `String route = ...`):

```java
        String taskRef = nodeExecutionSupportService.extractStepSummaryTaskRef(stepSummaryJson);
        if (taskRef != null && !taskRef.isBlank()) {
            runStateTxService.recordTaskRef(run.getId(), taskRef);
        }
```

Note: проверь, что в `AiNodeExecutionService` доступны поля `runStateTxService` и `nodeExecutionSupportService`. `nodeExecutionSupportService` используется рядом (строка ~336). Если `runStateTxService` не инжектится в этот класс — добавь его в конструктор (следуй существующему стилю инъекции) либо вызови через уже доступный сервис, делегирующий в `RunStateTxService`.

- [ ] **Step 7: Тест сохранения (интеграционный, MockMvc-контекст не нужен — прямой вызов tx-сервиса)**

Добавь в существующий интеграционный тест-класс для runtime (найди пример: `grep -rl "recordBaseHeadSha\|RunStateTxService" backend/src/test`) кейс: создать Run, вызвать `recordTaskRef(runId, "PROCREDIT-1")`, затем `recordTaskRef(runId, "OTHER-2")`, перечитать Run — `getTaskRef()` == `"PROCREDIT-1"` (первый выигрывает). Если подходящего класса нет — создай `RunStateTxServiceTaskRefTest` в стиле соседних `@SpringBootTest`-тестов execution.

- [ ] **Step 8: Запустить тесты**

Run: `cd backend && ./gradlew test --tests "*TaskRef*"`
Expected: PASS.

- [ ] **Step 9: Commit**

```bash
git add backend/src/main/resources/schemas/step-summary-ai.schema.json \
        backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeExecutionSupportService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/support/StepSummaryTaskRefTest.java
git commit -m "feat: извлечение task_ref из step_summary и сохранение на Run"
```

---

## Task 4: Проброс `branch_prefix` через команды, REST и шедьюлер

Префикс задаётся при запуске и сохраняется на Run в обоих путях (ручной RUN и Schedule).

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunScheduleCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java`

**Interfaces:**
- Consumes: `RunEntity.setBranchPrefix`, `RunScheduleEntity.get/setBranchPrefix` (Task 2).
- Produces:
  - `CreateRunCommand.branchPrefix()`, `CreateRunScheduleCommand.branchPrefix()`
  - `RunStateTxService.recordBranchPrefix(UUID runId, String branchPrefix): void`

- [ ] **Step 1: Добавить `branchPrefix` последним компонентом `CreateRunCommand`**

Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`:
- В канонический `record (...)` добавь последним параметром `String branchPrefix` (после `scheduledFor`).
- В КАЖДОМ из convenience-конструкторов, делегирующих через `this(...)`, добавь `null` последним аргументом (их 4 — со списками аргументов, оканчивающимися на `scheduledFor`/`debugMode`).
- Компактный конструктор `public CreateRunCommand { ... }` не трогай.

Полный ожидаемый вид канонического заголовка:

```java
public record CreateRunCommand(
        UUID projectId,
        String targetBranch,
        String flowCanonicalName,
        String featureRequest,
        String launchSource,
        String aiSessionMode,
        String publishMode,
        String gateMode,
        String workBranch,
        String prCommitStrategy,
        Map<String, Object> env,
        List<RunOutboundHookEntry> outboundHooks,
        Boolean debugMode,
        UUID scheduleId,
        Instant scheduledFor,
        String branchPrefix
) {
```

Каждое `this(...)` в convenience-конструкторах должно оканчиваться на `..., scheduledFor(или null), null` — т.е. добавить `null` в самый конец списка аргументов делегации.

- [ ] **Step 2: Скомпилировать — найти все места вызова конструктора**

Run: `cd backend && ./gradlew compileJava 2>&1 | grep -A2 "CreateRunCommand" | head -40`
Expected: ошибки в `RuntimeRestMapper` и `RunScheduleService` (вызовы канонического конструктора с 15 арг.) — их правим ниже. Convenience-конструкторы должны компилироваться.

- [ ] **Step 3: Добавить `branchPrefix` в `CreateRunScheduleCommand`**

Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunScheduleCommand.java` — добавь `String branchPrefix` последним компонентом record (после `overlapStrategy`). Компактный конструктор не трогай.

- [ ] **Step 4: Добавить `recordBranchPrefix` в `RunStateTxService`**

Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java` — рядом с `recordTaskRef` (Task 3):

```java
    /** Сохраняет префикс типа задачи (feature/bugfix/…), заданный при запуске. Идемпотентно. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordBranchPrefix(UUID runId, String branchPrefix) {
        String value = branchPrefix == null ? null : branchPrefix.trim();
        if (value == null || value.isEmpty()) {
            return;
        }
        RunEntity run = getRun(runId);
        run.setBranchPrefix(value);
        runRepository.save(run);
    }
```

- [ ] **Step 5: Вызвать `recordBranchPrefix` в `RunLifecycleService.createRun`**

Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java` — сразу после `RunEntity run = runStateTxService.createRun(...)` (строка ~226) и до `hookDispatchService.registerRunHooks(...)`:

```java
        runStateTxService.recordBranchPrefix(run.getId(), command.branchPrefix());
```

- [ ] **Step 6: Проброс в `RunScheduleService` (create/update/dispatch)**

Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`:

а) В `create(...)` в `RunScheduleEntity.builder()` (строка ~117, после `.workBranch(workBranch)`) добавь:

```java
                .branchPrefix(normalizeBranchPrefix(command.branchPrefix()))
```

б) В `update(...)` (после `schedule.setWorkBranch(...)`, строка ~167) добавь:

```java
        schedule.setBranchPrefix(normalizeBranchPrefix(command.branchPrefix()));
```

в) В `toCreateRunCommand(...)` (строка ~311) добавь последним аргументом (после `scheduledFor`):

```java
                schedule.getBranchPrefix()
```

г) Добавь приватный помощник в этот класс:

```java
    private String normalizeBranchPrefix(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
```

Note: конструктор `validateCreateCommand` (строка ~347) использует convenience-конструктор `CreateRunCommand` — после Step 1 он компилируется без изменений (branchPrefix там = null, для валидации не нужен).

- [ ] **Step 7: REST — поле `branch_prefix` в RUN-запросе**

Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java` — в record `RunCreateRequest` добавь поле рядом с `workBranch`:

```java
            @JsonProperty("branch_prefix") String branchPrefix,
```

Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java` — в `toCreateRunCommand(...)` (строка ~25) замени хвост `request.debugMode(), null, null)` на:

```java
                request.debugMode(),
                null,
                null,
                request.branchPrefix()
        );
```

- [ ] **Step 8: REST — поле `branch_prefix` в Schedule-запросе/ответе**

Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java` — в record `RunScheduleCreateRequest` (строка ~89) добавь рядом с `work_branch`:

```java
            @JsonProperty("branch_prefix") String branchPrefix,
```

(Если есть отдельный update-request record — добавь и туда.)
В record `RunScheduleResponse` добавь поле `@JsonProperty("branch_prefix") String branchPrefix` в соответствующей позиции.

Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java`:
- в `toCreateCommand(...)` (строка ~12) добавь последним аргументом `request.branchPrefix()`;
- в `toResponse(...)` (строка ~34) добавь `schedule.getBranchPrefix()` в позицию нового поля `RunScheduleResponse`.

- [ ] **Step 9: Скомпилировать всё**

Run: `cd backend && ./gradlew compileJava`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 10: Интеграционный тест проброса schedule→run**

Найди существующий тест-класс шедьюлера: `grep -rl "dispatchDueSchedule\|RunScheduleService" backend/src/test`.
Добавь кейс: создать Schedule c `branch_prefix="feature"`, продиспатчить (`dispatchDueSchedule`), получить созданный Run и проверить `run.getBranchPrefix()` == `"feature"`. Если удобнее через REST — добавь MockMvc-тест на POST schedule с полем `branch_prefix` и проверь, что оно вернулось в GET-ответе.

- [ ] **Step 11: Запустить тесты шедьюлера и REST**

Run: `cd backend && ./gradlew test --tests "*Schedule*"`
Expected: PASS.

- [ ] **Step 12: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/command/ \
        backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java \
        backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/
git commit -m "feat: проброс branch_prefix через команды, REST и шедьюлер на Run"
```

---

## Task 5: Публикация — метка в коммите/PR и push под effective-именем

Соединяем `RunPublishNaming` с публикацией.

**Files:**
- Modify: `backend/src/main/resources/runtime/publish-commit-message-template.txt`
- Modify: `backend/src/main/resources/runtime/publish-pr-body-template.md`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunPublishTemplateTest.java`

**Interfaces:**
- Consumes: `RunPublishNaming.effectiveBranchName`, `RunPublishNaming.taskLabel` (Task 1); `RunEntity.getTaskRef/getBranchPrefix` (Task 2).

- [ ] **Step 1: Обновить шаблоны**

Modify `backend/src/main/resources/runtime/publish-commit-message-template.txt`:

```
Runtime publish: run {{RUN_ID}}

Flow: {{FLOW_CANONICAL_NAME}}
Task: {{TASK_LABEL}}
Work branch: {{WORK_BRANCH}}
Target branch: {{TARGET_BRANCH}}
Initial user request:
{{INITIAL_USER_REQUEST}}
```

Modify `backend/src/main/resources/runtime/publish-pr-body-template.md` — в блок `### Context` добавь строку `- Task: {{TASK_LABEL}}` первой:

```markdown
### Context
- Task: {{TASK_LABEL}}
- Work branch: {{WORK_BRANCH}}
- Target branch: {{TARGET_BRANCH}}
```

- [ ] **Step 2: Написать падающий тест рендера**

Create `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunPublishTemplateTest.java`. Тест проверяет приватную логику рендера через публичный вход — поэтому вынеси рендер в статический хелпер, либо тестируй метод пакетной видимости. Минимальный вариант — сделать `renderTemplate` пакетно-видимым (`String renderTemplate(String template, RunEntity run)`), и тест в том же пакете:

```java
package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RunPublishTemplateTest {

    private String render(String template, RunEntity run) {
        // Вызов статического рендера, вынесенного из RunPublishService (см. Step 3).
        return RunPublishService.renderTemplateStatic(template, run);
    }

    private RunEntity run(String taskRef, String branchPrefix) {
        RunEntity r = new RunEntity();
        r.setId(UUID.fromString("f29dd0a8-8198-438a-9b61-c5710d0d889f"));
        r.setFlowCanonicalName("flow@1.0");
        r.setWorkBranch("run/f29dd0a8-8198-438a-9b61-c5710d0d889f");
        r.setTargetBranch("release/18.002.00");
        r.setFeatureRequest("do stuff");
        r.setTaskRef(taskRef);
        r.setBranchPrefix(branchPrefix);
        return r;
    }

    private static final String TEMPLATE =
            "Runtime publish: run {{RUN_ID}}\n\nFlow: {{FLOW_CANONICAL_NAME}}\nTask: {{TASK_LABEL}}\n"
                    + "Work branch: {{WORK_BRANCH}}\nTarget branch: {{TARGET_BRANCH}}\n"
                    + "Initial user request:\n{{INITIAL_USER_REQUEST}}";

    @Test
    void includesTaskLineWhenTaskRefPresent() {
        String out = render(TEMPLATE, run("PROCREDIT-1234", "feature"));
        assertThat(out).contains("Task: feature/PROCREDIT-1234");
    }

    @Test
    void dropsTaskLineWhenTaskRefAbsent() {
        String out = render(TEMPLATE, run(null, null));
        assertThat(out).doesNotContain("Task:");
        assertThat(out).contains("Flow: flow@1.0");
    }
}
```

- [ ] **Step 3: Реализовать рендер токенов и удаление пустой `Task:`-строки**

Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`:

а) Добавь константы токенов рядом с существующими (строка ~47):

```java
    private static final String TASK_LABEL_TOKEN = "{{TASK_LABEL}}";
```

б) Замени `renderTemplate` (строка ~521) на версию с меткой и вынеси статический метод (для тестируемости):

```java
    String renderTemplate(String template, RunEntity run) {
        return renderTemplateStatic(template, run);
    }

    static String renderTemplateStatic(String template, RunEntity run) {
        String taskLabel = RunPublishNaming.taskLabel(run.getBranchPrefix(), run.getTaskRef());
        String rendered = template
                .replace(RUN_ID_TOKEN, run.getId() == null ? "" : run.getId().toString())
                .replace(FLOW_CANONICAL_NAME_TOKEN, nullToEmptyStatic(run.getFlowCanonicalName()))
                .replace(WORK_BRANCH_TOKEN, nullToEmptyStatic(run.getWorkBranch()))
                .replace(TARGET_BRANCH_TOKEN, nullToEmptyStatic(run.getTargetBranch()))
                .replace(INITIAL_USER_REQUEST_TOKEN, nullToEmptyStatic(run.getFeatureRequest()))
                .replace(TASK_LABEL_TOKEN, taskLabel == null ? "" : taskLabel);
        if (taskLabel == null) {
            // убрать строку-остаток "Task: " (в теле коммита и PR)
            rendered = rendered.replaceAll("(?m)^-?\\s*Task:\\s*$\\R?", "");
        }
        return rendered.replace("\r\n", "\n").trim();
    }

    private static String nullToEmptyStatic(String value) {
        return value == null ? "" : value;
    }
```

Существующий приватный `nullToEmpty` (строка ~531) можно оставить или заменить вызовы на `nullToEmptyStatic`; если оставляешь оба — убедись, что нет неиспользуемого кода (проверит `simplify`/ревью).

Note: `RUN_ID_TOKEN` и др. — существующие приватные `static final`; т.к. `renderTemplateStatic` статический, они должны быть доступны (они `static`). ОК.

- [ ] **Step 4: Запустить тест рендера**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunPublishTemplateTest"`
Expected: PASS.

- [ ] **Step 5: Effective-имя в PR title/head**

Modify `RunPublishService.createOrFindPullRequest` (строка ~360). Вычисли effective-имя и метку и передай в PR:

```java
        String effectiveBranch = RunPublishNaming.effectiveBranchName(
                run.getWorkBranch(), run.getId(), run.getBranchPrefix(), run.getTaskRef());
        String taskLabel = RunPublishNaming.taskLabel(run.getBranchPrefix(), run.getTaskRef());
        String baseTitle = "Runtime run " + run.getId() + ": " + run.getFlowCanonicalName();
        String prTitle = taskLabel == null ? baseTitle : taskLabel + ": " + baseTitle;
```

и в вызове `scmPrService.createOrFindPullRequest(...)` замени аргумент head-ветки `run.getWorkBranch()` на `effectiveBranch`, а title-аргумент — на `prTitle`.

- [ ] **Step 6: Push под effective-именем**

Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java`, метод `pushWorkBranch` (строка ~94). Сейчас пушит `run.getWorkBranch()`. Замени refspec на push из локальной ветки в remote-ref с effective-именем:

```java
    public void pushWorkBranch(RunEntity run, String remoteName) {
        String effective = RunPublishNaming.effectiveBranchName(
                run.getWorkBranch(), run.getId(), run.getBranchPrefix(), run.getTaskRef());
        runGitOrThrow(
                run,
                "push_work_branch",
                buildRemoteCommand(run, List.of(
                        "push", "--set-upstream", remoteName,
                        run.getWorkBranch() + ":refs/heads/" + effective))
        );
    }
```

Note: сверь реальную сигнатуру `runGitOrThrow`/имена методов в этом классе (строки 94-99) и подставь фактические — логика: заменить последний аргумент refspec на `<workBranch>:refs/heads/<effective>`. При пустых taskRef и branchPrefix `effective == workBranch`, поэтому refspec станет `run/uuid:refs/heads/run/uuid` — эквивалент текущего поведения.

- [ ] **Step 7: Полный прогон тестов backend**

Run: `cd backend && ./gradlew test`
Expected: BUILD SUCCESSFUL. Особое внимание — snapshot/regression-тесты публикации не должны сломаться (при пустом task_ref сообщение идентично прежнему, т.к. строка `Task:` удаляется и результат `trim()`-ится). Если snapshot ожидаемо изменился только осмысленно — обнови: `./gradlew test -Druntime.snapshot.update=true`, затем проверь diff вручную.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/resources/runtime/publish-commit-message-template.txt \
        backend/src/main/resources/runtime/publish-pr-body-template.md \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java \
        backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunPublishTemplateTest.java
git commit -m "feat: task-метка в коммите/PR и push work-ветки под именем с ключом"
```

---

## Task 6: Инструкция агенту в промпте

Просим агента писать выбранный ключ в `task_ref`.

**Files:**
- Modify: `backend/src/main/resources/runtime/prompt-texts.ru.yaml`
- Modify: `backend/src/main/resources/runtime/prompt-texts.en.yaml`

- [ ] **Step 1: Найти секцию про step-summary в промпте**

Run: `grep -n "step_summary\|step-summary\|route\|actions" backend/src/main/resources/runtime/prompt-texts.ru.yaml`
Найди фрагмент, где агенту описывается структура step-summary (поля step_id/attempt/status/route/actions).

- [ ] **Step 2: Дополнить инструкцию (RU)**

Modify `backend/src/main/resources/runtime/prompt-texts.ru.yaml` — в описание полей step-summary добавь строку про `task_ref` в том же стиле/отступе, что и соседние поля, например:

```yaml
      # (в описании step-summary, рядом с route/actions)
      - "task_ref: если в ходе шага была выбрана/определена конкретная задача трекера
         (например, Jira-ключ вида PROCREDIT-1234) — укажи её здесь. Если задача не выбиралась — опусти поле."
```

(Точную YAML-структуру подстрой под существующий формат файла — это может быть многострочный текст промпта, а не список; вставь предложение про `task_ref` в соответствующий абзац.)

- [ ] **Step 3: Дополнить инструкцию (EN)**

Modify `backend/src/main/resources/runtime/prompt-texts.en.yaml` — аналогично, английский вариант:

```yaml
      - "task_ref: if this step selected/identified a concrete tracker task
         (e.g. a Jira key like PROCREDIT-1234), put it here. Omit the field if no task was chosen."
```

- [ ] **Step 4: Проверка загрузки промптов**

Run: `cd backend && ./gradlew test --tests "*Prompt*"` (если есть тесты промптов) или запусти контекст-тест из Task 2 Step 6.
Expected: PASS — YAML валиден, контекст стартует.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/resources/runtime/prompt-texts.ru.yaml \
        backend/src/main/resources/runtime/prompt-texts.en.yaml
git commit -m "feat: инструкция агенту заполнять task_ref в step-summary"
```

---

## Task 7: Frontend — поле префикса в формах RUN и Schedule

**Files:**
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/pages/Schedule.jsx`

**Interfaces:**
- Consumes: REST-поле `branch_prefix` (Task 4).

- [ ] **Step 1: Поле `branch_prefix` в форме RUN**

Modify `frontend/src/pages/RunLaunch.jsx`:
- Рядом с `Form.Item label="Work branch" name="work_branch"` (строка ~385) добавь по тому же образцу:

```jsx
                      <Form.Item
                        label="Branch prefix"
                        name="branch_prefix"
                        tooltip="Префикс типа задачи для имени ветки/PR/коммита, напр. feature или bugfix"
                      >
                        <Input placeholder="feature" allowClear />
                      </Form.Item>
```

- В сборке payload (рядом с `work_branch: values.work_branch?.trim() || undefined`, строка ~211) добавь:

```jsx
          branch_prefix: values.branch_prefix?.trim() || undefined,
```

- [ ] **Step 2: Поле `branch_prefix` в форме Schedule**

Modify `frontend/src/pages/Schedule.jsx`:
- Найди форму создания/редактирования расписания (поле work branch / target branch — по скриншоту `Work branch` присутствует).
- Добавь аналогичный `Form.Item name="branch_prefix"` рядом с полем work branch.
- В payload при отправке (POST/PUT schedule) добавь `branch_prefix: values.branch_prefix?.trim() || undefined`.
- При загрузке существующего расписания для редактирования — прокинь `branch_prefix` из ответа в initial values формы (следуй тому, как это сделано для `work_branch`).

- [ ] **Step 3: Прогнать фронтовые тесты**

Run: `cd frontend && npm test -- Schedule` (и `RunLaunch`, если есть тест).
Expected: PASS. Если тесты снапшотят форму — обнови снапшот согласно принятому в проекте способу и проверь diff.

- [ ] **Step 4: Ручная проверка сборки**

Run: `cd frontend && npm run build`
Expected: сборка без ошибок.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/pages/RunLaunch.jsx frontend/src/pages/Schedule.jsx
git commit -m "feat: поле branch_prefix в формах RUN и Schedule"
```

---

## Финальная проверка

- [ ] **Step 1: Полный backend-прогон**

Run: `cd backend && ./gradlew test`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 2: ArchitectureTest**

Run: `cd backend && ./gradlew test --tests "*ArchitectureTest*"`
Expected: PASS (новый `RunPublishNaming` в `application.support` — слой application, зависимостей от adapters/persistence нет).

- [ ] **Step 3: Верификация e2e (по возможности)**

Подними приложение (H2), создай Run с `branch_prefix`, доведи до публикации (LOCAL) с step-summary, содержащим `task_ref`; проверь, что в теле коммита появилась строка `Task: <prefix>/<key>`. Для PR/push-режимов — проверь имя ветки при наличии тестового remote.

---

## Заметки по крайним случаям (из спеки)

- Нет `task_ref` → строка `Task:` и метка в PR/ветке опускаются; имя ветки = текущий `workBranch`; поведение идентично прежнему.
- Retry идемпотентен: effective-имя и метка детерминированы от сохранённых полей Run.
- Известное ограничение: если work-ветку уже пушнули под `run/<uuid>` через human-takeover (`HumanTakeoverService.java:107`) до появления `task_ref`, при финальной публикации создастся второй remote-ref с ключом (старый останется). Для автономных шедьюлерных прогонов не воспроизводится. Отдельной доработкой не покрываем.
