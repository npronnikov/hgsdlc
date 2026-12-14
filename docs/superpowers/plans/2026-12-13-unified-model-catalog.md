# Unified Coding Agent Model Catalog Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Настроить один каталог моделей в БД на кодинг-агента для standalone и split и добавить проверку сохранённой команды запуска из Runtime.

**Architecture:** Сохранённые Runtime-настройки определяют активного агента, а воркеры обновляют каталог через существующую очередь в БД. Изменение конфигурации удаляет прежний снимок транзакционно. Конфигурационная ревизия, ревизия снимка и аренда задания защищают от поздних результатов проверки и ошибок старых Run.

**Tech Stack:** Java 21, Spring Boot, JDBC, PostgreSQL, Liquibase, ACP, React, TypeScript, Vitest, JUnit 5, Testcontainers, Playwright.

---

## Карта изменений

| Участок | Файлы | Ответственность |
|---|---|---|
| Каталог в БД | `WorkerModelCatalogStore.java`, `WorkerModelCatalogStoreImpl.java`, changeset 145 | Ключ агента, ревизии, снимок и аренда задачи |
| Конфигурация Runtime | `RuntimeSettingsAssembler.java`, `RunModelCatalogConfiguration.java`, `SharedWorkerModelCatalog.java` | Выбор агента, очистка при сохранении, общий путь чтения |
| Исполнение | `WorkerModelDiscovery.java`, `AcpCodingAgentModelCatalogAdapter.java`, `AiNodeExecutionService.java` | Свежая ACP-проба, диагностика, обновление после исчезновения модели |
| Настройки и UI | `CodingAgentModelsController.java`, `RuntimeSettingsSection.tsx`, хуки настроек | Запуск проверки, опрос состояния, повторное чтение списка |
| Переход | runtime changelog, Compose, Kubernetes, установщик и руководства | Удаление bootstrap JSON, проверка чистой установки и обновления |

План использует один список моделей на агента в пределах установки. Ключ каталога одинаков для разных профилей исполнения. Профиль исполнения по-прежнему определяет назначение Run. Новая версия API и воркеров переключается согласованно. Холодный каталог возвращает штатный `CODING_AGENT_MODEL_CATALOG_UNAVAILABLE` до первой публикации. Настройки, preflight Run и общий список Assistant читают его из БД. Состояние активной ACP-сессии берётся из самой сессии.

Команды ниже выполняются из корня репозитория. Стадировать только изменения соответствующей задачи. Для PostgreSQL-проверок нужен Docker. Продолжать после фактического прогона, поскольку пропуск Testcontainers без Docker не подтверждает результат.

### Task 1: Ввести единый ключ и конфигурационную ревизию

**Files**

- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/WorkerModelCatalogStore.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerModelCatalogStoreImpl.java`
- Create: `backend/core/src/main/resources/db/changelog/145-unified-agent-model-catalog.sql`
- Modify: `backend/core/src/main/resources/db/changelog/db.changelog-worker-execution-v2-structure.yaml`
- Modify: `backend/standalone/src/test/resources/db/changelog/test-worker-model-catalog-schema.yaml`
- Test: `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogPostgresTest.java`

- [ ] **Step 1: Зафиксировать схему тестом.** В существующем тестовом классе добавить проверку новой колонки на двух ключах. Общий ключ для разных профилей проверяется при подключении чтения в задаче 2.

```java
@Test
void agentCatalogStartsWithAnIndependentConfigurationRevision() {
    jdbcTemplate.update("INSERT INTO agent_model_catalog(profile_key) VALUES (?)", "agent:qwen");
    jdbcTemplate.update("INSERT INTO agent_model_catalog(profile_key) VALUES (?)", "agent:codex");
    assertThat(jdbcTemplate.queryForList("""
            SELECT configuration_revision FROM agent_model_catalog
            WHERE profile_key IN ('agent:qwen', 'agent:codex')
            """, Long.class)).containsExactlyInAnyOrder(0L, 0L);
}
```

- [ ] **Step 2: Увидеть падение.** Выполнить `(cd backend && ./gradlew :standalone:test --tests '*WorkerModelCatalogPostgresTest.agentCatalogStartsWithAnIndependentConfigurationRevision')`. Ожидается ошибка отсутствующей колонки `configuration_revision`.

- [ ] **Step 3: Добавить колонку и типы.** Подключить SQL в конце structure changelog и в конце тестового changelog каталога. Существующие changeset сохранить. В порту ввести форму выбора для нового пути. При переключении в задаче 2 заменить прежний `Selection` и обновить его вызовы одним изменением.

```sql
--liquibase formatted sql

--changeset hgd:145-agent-model-catalog-configuration-revision dbms:postgresql,h2
ALTER TABLE agent_model_catalog
    ADD COLUMN configuration_revision bigint DEFAULT 0 NOT NULL;
```

```java
record AgentSelection(String codingAgent, String executionProfileKey, long settingsRevision) {
    public AgentSelection {
        if (!CodingAgents.isSupported(codingAgent)) {
            throw new IllegalArgumentException("Unsupported coding agent");
        }
    }

    public String catalogKey() {
        return "agent:" + codingAgent;
    }
}
```

Импортировать `CodingAgents` из `application.execution.support`. Читать `configuration_revision` вместе с `catalog_revision` в mapper строки. Оставить имя колонки `profile_key` и поля подтверждения `profile_key` в API. Новое значение `agent:qwen` является непрозрачным ключом для клиента. В `CatalogModels` возвращать профиль из контекста допуска и значение `Long.toString(configurationRevision)` в существующем поле `profileRevision`. Сверка глобальной ревизии допуска использует текущие настройки исполнения. В PostgreSQL-тесте чтения обновить ожидаемую начальную ревизию профиля с `"1"` на `"0"`.

- [ ] **Step 4: Проверить.** Повторить команду шага 2, затем `(cd backend && ./gradlew :standalone:postgresMigrationTest)`. Ожидаются успешная миграция и обе записи с ревизией `0`.
- [ ] **Step 5: Сделать коммит.** Стадировать файлы этой задачи и выполнить `git commit -m "feat(runtime): add agent catalog configuration revision"`.

### Task 2: Читать снимок из БД и удалять его вместе с изменением Runtime

**Files**

- Create: `backend/core/src/main/java/ru/hgd/sdlc/application/settings/RuntimeModelSelection.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/RunModelCatalogConfiguration.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/service/SharedWorkerModelCatalog.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/WorkerModelCatalogStore.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerModelCatalogStoreImpl.java`
- Modify: `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogConfiguration.java`
- Modify: `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerModelDiscovery.java`
- Test: `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogPostgresTest.java`

- [ ] **Step 1: Зафиксировать сценарий смены настроек.** Использовать существующие helpers `readyWorker` и `publishCatalog`, обновив их на `AgentSelection`. Создать снимок, выставить `valid_until` в прошлое и вызвать `readOrRequest` и `claim` для получения `previousClaim`. Сохранить его список как `oldModels` и считать `previousConfigurationRevision` из строки. Добавить тест с изменением только модели по умолчанию. Заменить тест разделения по credential scope тестом общего списка для двух `AgentSelection` одного агента с разными `executionProfileKey`.

```java
mockMvc.perform(put("/api/settings/runtime")
        .header("Authorization", "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON)
        .content("""
                {"coding_agent":"qwen","agent_launch_command":"qwen --acp --new-option"}
                """))
        .andExpect(status().isOk());
assertThat(jdbcTemplate.queryForMap("""
        SELECT snapshot_json, refresh_json, configuration_revision
        FROM agent_model_catalog WHERE profile_key = 'agent:qwen'
        """)).containsEntry("snapshot_json", null)
             .containsEntry("refresh_json", null)
             .containsEntry("configuration_revision", previousConfigurationRevision + 1);
assertThat(store.finish(previousClaim, Outcome.PUBLISH, oldModels, heartbeat)).isFalse();
```

- [ ] **Step 2: Увидеть падение.** Выполнить `(cd backend && ./gradlew :standalone:test --tests '*WorkerModelCatalogPostgresTest')`. Ожидается, что чтение без старого манифеста или очистка при сохранении пока не работают.

- [ ] **Step 3: Переключить чтение и запись.** Получать выбор через `RuntimeModelSelection`. Конструктор принимает `AgentWorkspaceSettings`, `SettingsRepository` и профиль исполнения текущей роли. `current()` делегирует `forAgent(agentSettings.getRuntimeCodingAgent())`. Получение ревизии для выбора защищает существующий `lockCurrentSettings` в store. Убрать обязательное чтение `ExecutionModelProfiles` из общего каталога и discovery.

```java
// RuntimeModelSelection
public AgentSelection forAgent(String codingAgent) {
    long revision = executionSettings.revision().orElseThrow(RunModelException::catalogUnavailable);
    return new AgentSelection(codingAgent, executionProfileKey, revision);
}

public AgentSelection current() {
    return forAgent(agentSettings.getRuntimeCodingAgent());
}

// SharedWorkerModelCatalog
@Override
public Optional<CatalogModels> loadSharedSnapshot(String codingAgent) {
    return Optional.of(store.readOrRequest(selection.forAgent(codingAgent))
            .orElseThrow(RunModelException::catalogUnavailable));
}
```

Читатели создают строку агента при первом запросе. Discovery перебирает известные агенты из `CodingAgents.SUPPORTED` и берёт только заведённые задачи. При чтении и подтверждении свежесть снимка зависит от `configuration_revision` и TTL. При допуске воркера использовать профиль роли, ревизию исполнения и heartbeat. При записи результата под блокировкой строки дополнительно сверять конфигурационную ревизию из claim, ID попытки и аренду. Обмен `CatalogModels` с preflight сохраняет текущую ревизию исполнения независимо от времени публикации снимка.

- [ ] **Step 4: Очистить старый список в транзакции Runtime.** Добавить `void clearConfiguration(String codingAgent)` в порт и реализацию с `Propagation.MANDATORY`. Вызвать после сравнения эффективных параметров через `ModelCatalogFingerprint`, пока транзакция держит блокировку глобальной ревизии. Для смены активного агента обработать оба ID один раз. Сравнение включает JSON только при включённой материализации.

```java
if (modelCatalogChanged) {
    modelCatalogStore.clearConfiguration(before.codingAgent());
    if (!before.codingAgent().equals(updated.codingAgent())) {
        modelCatalogStore.clearConfiguration(updated.codingAgent());
    }
}
```

```sql
UPDATE agent_model_catalog
SET configuration_revision = configuration_revision + 1,
    catalog_revision = catalog_revision + 1,
    snapshot_json = NULL,
    refresh_json = NULL
WHERE profile_key = ?
```

В PostgreSQL оставить вставку `ON CONFLICT DO NOTHING`, блокировку чтения `FOR SHARE` и время `clock_timestamp()`. В H2 использовать `FOR UPDATE` вместо `FOR SHARE` при блокировках настроек, воркера и снимка. После получения блокировки читать свежий `clock_timestamp()` через алиас из changeset 142. В режиме PostgreSQL у H2 значение `CURRENT_TIMESTAMP` фиксируется на всю транзакцию. Для проверки heartbeat передавать `observedAt.minus(heartbeatTimeout)` значением вместо SQL-интервала. Под блокировкой строки общей ревизии H2 вставлять отсутствующий ключ так.

```sql
INSERT INTO agent_model_catalog(profile_key)
SELECT CAST(? AS VARCHAR(255))
WHERE NOT EXISTS (SELECT 1 FROM agent_model_catalog WHERE profile_key = ?)
```

- [ ] **Step 5: Проверить.** Повторить `(cd backend && ./gradlew :standalone:test --tests '*WorkerModelCatalogPostgresTest')`. Ожидаются успешные тесты на общий ключ, удаление при смене конфигурации, сохранение списка при смене модели по умолчанию и отклонение поздней публикации.
- [ ] **Step 6: Сделать коммит.** Стадировать файлы задачи и выполнить `git commit -m "feat(runtime): use database model catalogs by agent"`.

### Task 3: Сделать одну очередь для ручного и планового обновления

**Files**

- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/WorkerModelCatalogStore.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerModelCatalogStoreImpl.java`
- Modify: `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerModelDiscovery.java`
- Test: `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogPostgresTest.java`

- [ ] **Step 1: Зафиксировать дедупликацию.** Опубликовать свежий список на зарегистрированном воркере. Два ручных запроса должны получить один ID, а снимок остаётся доступен, пока идёт проверка.

```java
var first = store.requestCheck(selection, RefreshReason.MANUAL).orElseThrow();
var second = store.requestCheck(selection, RefreshReason.MANUAL).orElseThrow();
assertThat(second.checkId()).isEqualTo(first.checkId());
assertThat(store.readOrRequest(selection)).contains(published);
var claim = store.claim(selection, worker, heartbeat).orElseThrow();
assertThat(store.claim(selection, worker, heartbeat)).isEmpty();
assertThat(store.finish(claim, Outcome.PUBLISH, refreshedModels, heartbeat)).isTrue();
assertThat(store.checkStatus(selection, first.checkId()).state()).isEqualTo(CheckState.SUCCEEDED);
```

Для проверки планового запуска задать `valid_until` снимка на четыре минуты вперёд SQL-обновлением JSON в тесте. Вызвать `requestCheck(selection, DUE)` дважды и сравнить ID. Поставить `valid_until` на шесть минут вперёд в отдельном тесте и ожидать пустой результат. Считать срок в БД, без ожидания по таймеру.

- [ ] **Step 2: Увидеть падение.** Выполнить `(cd backend && ./gradlew :standalone:test --tests '*WorkerModelCatalogPostgresTest')`. Ожидается ошибка компиляции по отсутствующим типам и методам постановки проверки.

- [ ] **Step 3: Выделить запись и опрос проверки.** Добавить в порт сигнатуры ниже. В `refresh_json` добавить постоянный `checkId`. ID попытки и lease обновлять при смене владельца. Результат `SUCCEEDED` хранить в той же строке до следующего запроса обновления. Очистка конфигурации снимает старое задание, а опрос прежнего ID возвращает `SUPERSEDED`.

```java
enum RefreshReason { MANUAL, DUE, MISSING_SNAPSHOT }
enum CheckState { WAITING_FOR_WORKER, WAITING_FOR_SETTINGS, QUEUED, RUNNING, SUCCEEDED, FAILED, SUPERSEDED }
record CheckStatus(UUID checkId, CheckState state, String workerId, int modelCount, String errorCode) {}

Optional<CheckStatus> requestCheck(AgentSelection selection, RefreshReason reason);
CheckStatus checkStatus(AgentSelection selection, UUID checkId);
```

В транзакции постановки сначала заблокировать актуальные настройки, затем строку агента. Если уже есть `PENDING` или `RUNNING` с действующим сроком и текущей конфигурационной ревизией, вернуть её ID. При просрочке записать `DEADLINE_EXPIRED`. `MANUAL` создаёт пробу для свежего снимка. `DUE` создаёт её для опубликованного снимка, который истечёт в ближайшие пять минут. `MISSING_SNAPSHOT` создаёт пробу по запросу чтения при отсутствии свежего снимка. После `FAILED` сохранять существующую задержку повтора в десять секунд для автоматических причин.

```java
private boolean needsRefresh(RefreshReason reason, Row row) {
    return switch (reason) {
        case MANUAL -> true;
        case DUE -> row.snapshot() != null
                && !row.snapshot().validUntil().isAfter(row.now().plus(Duration.ofMinutes(5)));
        case MISSING_SNAPSHOT -> !isFresh(row);
    };
}
```

При публикации сохранить команду `UPDATE` с новой ревизией снимка и записать терминальный статус с тем же check ID в одной транзакции. `BUSY` возвращает задачу в `PENDING` с прежним ID. Для внешнего статуса ожидающей задачи использовать heartbeat и `settings_applied_revision` подходящих воркеров из реестра. Внутреннее состояние задания остаётся `PENDING`.

- [ ] **Step 4: Подключить плановый триггер.** В существующем цикле worker discovery перед claim добавить `store.requestCheck(selections.current(), RefreshReason.DUE)`. На пути `DUE` читать свежесть без записи и блокировать строку только при наступлении срока. Переиспользовать повторную проверку под блокировкой. Снимки для других поддерживаемых агентов обновляются по запросу чтения.
- [ ] **Step 5: Проверить.** Повторить `(cd backend && ./gradlew :standalone:test --tests '*WorkerModelCatalogPostgresTest')`. Ожидаются одна задача при конкурентном запросе, готовый результат для опроса после публикации, новый claim после истечения аренды и отказ поздней попытке.
- [ ] **Step 6: Сделать коммит.** Стадировать файлы задачи и выполнить `git commit -m "feat(runtime): schedule shared model catalog checks"`.

### Task 4: Сохранить причину сбоя ACP и сбрасывать каталог при исчезновении модели

**Files**

- Modify: `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessLauncher.java`

- Modify: `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java`
- Create: `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/exception/AcpModelProbeException.java`
- Modify: `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerModelDiscovery.java`
- Modify: `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/service/SharedWorkerModelCatalog.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/WorkerModelCatalogStore.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/WorkerModelCatalogStoreImpl.java`
- Test: `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java`
- Test: `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- Test: `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogPostgresTest.java`

- [ ] **Step 1: Зафиксировать причины и ревизии в тестах.** В тесте пробы использовать существующие неуспешный запуск и пустую сессию. Для сбоя создания процесса ожидать `ACP_START_FAILED`, для сбоя рукопожатия `ACP_INITIALIZE_FAILED`, для пустой сессии `NO_MODELS`. В PostgreSQL сначала опубликовать снимок с `model-a`, затем проверить повторный отчёт об исчезновении и запоздавший отчёт после новой публикации.

```java
assertThat(store.invalidateMissingModel(catalog.profileKey(), catalog.catalogRevision(), "absent")).isFalse();
assertThat(store.invalidateMissingModel(catalog.profileKey(), catalog.catalogRevision(), "model-a")).isTrue();
assertThat(store.readOrRequest(selection)).isEmpty();
assertThat(store.invalidateMissingModel(catalog.profileKey(), catalog.catalogRevision(), "model-a")).isFalse();
var claim = store.claim(selection, worker, heartbeat).orElseThrow();
assertThat(store.finish(claim, Outcome.PUBLISH, List.of(new AcpModelInfo("model-b", "Model B", null)), heartbeat))
        .isTrue();
assertThat(store.invalidateMissingModel(catalog.profileKey(), catalog.catalogRevision(), "model-a")).isFalse();
assertThat(store.readOrRequest(selection)).isPresent();
```

- [ ] **Step 2: Увидеть падение.** Выполнить `(cd backend && ./gradlew :standalone:test --tests '*WorkerModelCatalogPostgresTest' --tests '*AcpCodingAgentModelCatalogAdapterTest' --tests '*AiNodeExecutionServiceTest')`. Ожидается отсутствие метода сброса и типа диагностики.

- [ ] **Step 3: Передать безопасную причину пробы.** Ввести исключение пробы с закрытым набором кодов. Зафиксировать этап внутри `AcpProcessLauncher` перед вызовом `initialize`. Для пробы передать этап структурированно и сохранить исходные коды обычного запуска Run. В адаптере различать запуск, инициализацию и `session/new`. Таймаут любого этапа передавать как `ACP_TIMEOUT`. Обработку занятого слота и очистку процесса оставить в действующих ветках.

```java
public final class AcpModelProbeException extends RuntimeException {
    public enum Reason { ACP_START_FAILED, ACP_INITIALIZE_FAILED, ACP_SESSION_FAILED, ACP_TIMEOUT, NO_MODELS }

    private final Reason reason;

    public AcpModelProbeException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
```

Для discovery передавать `reason().name()` как `errorCode` в новой сигнатуре. Старую сигнатуру порта оставить делегирующим методом с `null`. В режиме локального адаптера до переключения задачи 8 сопоставлять это исключение с существующим `catalogUnavailable()` на границе прежнего read-through. Диагностика в БД ограничена кодами, этапом и идентификатором воркера.

```java
boolean finish(Claim claim, Outcome outcome, List<AcpModelInfo> models,
        Duration heartbeatTimeout, String errorCode);
```

- [ ] **Step 4: Подключить сброс к ошибке живой сессии.** Добавить `boolean invalidateMissingModel(String catalogKey, long catalogRevision, String modelId)` в store. Под блокировкой строки сверить ревизию и наличие модели. Одной транзакцией очистить снимок, увеличить `catalog_revision` и сохранить новое `PENDING` либо переиспользовать уже выполняющуюся задачу текущей конфигурации.

```java
if ("RUN_MODEL_UNAVAILABLE".equals(error.getErrorCode())
        && error.getDetails().get("requested_model") instanceof String requestedModel) {
    runModelResolutionService.reportUnavailableModel(context.run(), requestedModel);
}
```

Применить этот вызов к обеим веткам обработки ошибки ACP. `reportUnavailableModel` читает `catalog.profile_key` и `catalog.catalog_revision` из `run.getModelResolutionJson()` через существующий `ObjectMapper` и передаёт их в порт. Для исторических Run без этих полей вернуть управление. В общем каталоге делегировать в store. Временный локальный путь сохраняет прежнее поведение до задачи 8. Сбой записи каталога регистрировать отдельно, сохраняя исходный результат попытки Run.

- [ ] **Step 5: Проверить.** Повторить команду шага 2. Ожидаются успешные тесты на отсутствие записи для неверного ID, одно обновление при повторном отказе, сохранение нового каталога после поздней ошибки и точные коды диагностик.
- [ ] **Step 6: Сделать коммит.** Стадировать файлы задачи и выполнить `git commit -m "fix(runtime): refresh catalog after live model rejection"`.

### Task 5: Опубликовать API проверки сохранённой команды

**Files**

- Modify: `backend/api/src/main/java/ru/hgd/sdlc/adapters/rest/settings/CodingAgentModelsController.java`
- Create: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/service/CodingAgentCheckService.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/RunModelCatalogConfiguration.java`
- Test: `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogPostgresTest.java`

- [ ] **Step 1: Зафиксировать HTTP-контракт.** Авторизоваться администратором в существующей фикстуре. Проверить `202`, запросить статус полученного ID и ожидать `WAITING_FOR_WORKER` при пустом реестре. Добавить проверку `403` для POST с пользователем, у которого есть только право просмотра Runtime, и `200` для GET у того же пользователя.

```java
var result = mockMvc.perform(post("/api/settings/coding-agent/check")
        .header("Authorization", "Bearer " + token))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.data.check_id").isNotEmpty())
        .andReturn();
String checkId = objectMapper.readTree(result.getResponse().getContentAsString())
        .at("/data/check_id").asText();
mockMvc.perform(get("/api/settings/coding-agent/check/{checkId}", checkId)
        .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.state").value("WAITING_FOR_WORKER"));
```

- [ ] **Step 2: Увидеть падение.** Выполнить `(cd backend && ./gradlew :standalone:test --tests '*WorkerModelCatalogPostgresTest')`. Новый POST пока возвращает `404`.

- [ ] **Step 3: Подключить сервис и endpoints.** Сервис получает `RuntimeModelSelection` и store. В `start()` вызвать `requestCheck(selections.current(), MANUAL).orElseThrow(RunModelException::catalogUnavailable)`. В `status(UUID checkId)` вызвать `checkStatus(selections.current(), checkId)`. Зарегистрировать сервис рядом с DB-каталогом.

```java
@PostMapping("/coding-agent/check")
public ResponseEntity<CheckResponse> check(@AuthenticationPrincipal User user) {
    authorizationService.requireSettingsEdit(user);
    return ResponseEntity.accepted().body(CheckResponse.from(checks.start()));
}

@GetMapping("/coding-agent/check/{checkId}")
public CheckResponse checkStatus(@AuthenticationPrincipal User user, @PathVariable UUID checkId) {
    authorizationService.requireSettingsView(user);
    return CheckResponse.from(checks.status(checkId));
}
```

DTO `CheckResponse` отображает `CheckStatus` один к одному через поля `check_id`, `state`, `worker_id`, `model_count`, `error_code` с `@JsonProperty`. Действующий `GET /api/settings/coding-agent/models` продолжает отдавать список из БД. Для наследуемых тестовых контекстов без DB-каталога внедрить сервис через `ObjectProvider` до удаления старого режима.

- [ ] **Step 4: Проверить.** Повторить команду шага 2. Ожидаются `202`, доступ к статусу из другой API-реплики и `403` на запуск для read-only. Проверить, что форма использует сохранённого агента при POST без тела.
- [ ] **Step 5: Сделать коммит.** Стадировать файлы задачи и выполнить `git commit -m "feat(runtime): expose saved agent checks"`.

### Task 6: Добавить клиент API и отменяемый опрос

**Files**

- Modify: `frontend/src/domains/platform/settings/api/settingsApi.ts`
- Modify: `frontend/src/domains/platform/settings/api/index.ts`
- Create: `frontend/src/domains/platform/settings/hooks/useCodingAgentCheck.ts`
- Create and test: `frontend/src/domains/platform/settings/hooks/useCodingAgentCheck.test.tsx`

- [ ] **Step 1: Зафиксировать успешный опрос.** В тестовом файле замокать `../api`. При первом ответе вернуть состояние `RUNNING`, при следующем — успешный результат. Для теста смены конфигурации отклонить устаревший ответ через отмену запроса и проверить, что callback успеха не вызван.

```tsx
it('refreshes model options after the worker publishes the result', async () => {
  vi.mocked(startCodingAgentCheck).mockResolvedValue({
    check_id: 'check-1', state: 'RUNNING', model_count: 0,
  });
  vi.mocked(getCodingAgentCheck).mockResolvedValue({
    check_id: 'check-1', state: 'SUCCEEDED', worker_id: 'worker_solo', model_count: 3,
  });
  const reload = vi.fn();
  const { result } = renderHook(() => useCodingAgentCheck('saved-config-a', reload));
  await act(async () => { await result.current.start(); });
  await waitFor(() => expect(reload).toHaveBeenCalledOnce(), { timeout: 2500 });
  expect(result.current.status?.model_count).toBe(3);
});
```

- [ ] **Step 2: Увидеть падение.** Выполнить `(cd frontend && npm test -- src/domains/platform/settings/hooks/useCodingAgentCheck.test.tsx)`. Ожидается ошибка отсутствующего модуля.

- [ ] **Step 3: Добавить API и хук.** Экспортировать функции и тип через `api/index.ts`. Интерфейс ответа соответствует DTO задачи 5.

```ts
export interface CodingAgentCheckStatus {
  check_id: string;
  state: 'WAITING_FOR_WORKER' | 'WAITING_FOR_SETTINGS' | 'QUEUED' | 'RUNNING'
    | 'SUCCEEDED' | 'FAILED' | 'SUPERSEDED';
  worker_id?: string | null;
  model_count: number;
  error_code?: string | null;
}

export function startCodingAgentCheck(signal: AbortSignal): Promise<CodingAgentCheckStatus> {
  return apiRequest('/settings/coding-agent/check', { method: 'POST', signal });
}

export function getCodingAgentCheck(id: string, signal: AbortSignal): Promise<CodingAgentCheckStatus> {
  return apiRequest(`/settings/coding-agent/check/${encodeURIComponent(id)}`, { signal });
}
```

Хук возвращает `{ status, busy, error, start }` и имеет один `AbortController` на проверку. После POST хранит ответ и проверяет состояние. Пока оно ожидающее, ставит один таймер на секунду и запрашивает статус. На всех терминальных состояниях завершает опрос. На успехе вызывает `reloadModels` один раз. Смена `savedConfigurationKey` и размонтирование отменяют запрос и таймер. Применять результат только если его controller актуален.

```ts
const pendingStates = new Set<CodingAgentCheckStatus['state']>([
  'WAITING_FOR_WORKER', 'WAITING_FOR_SETTINGS', 'QUEUED', 'RUNNING',
]);

function isPending(status: CodingAgentCheckStatus): boolean {
  return pendingStates.has(status.state);
}
```

- [ ] **Step 4: Проверить.** Повторить команду шага 2 и выполнить `(cd frontend && npm run typecheck)`. Ожидаются успешные тесты на обновление списка и отмену при смене конфигурации.
- [ ] **Step 5: Сделать коммит.** Стадировать файлы задачи и выполнить `git commit -m "feat(settings): poll saved agent check status"`.

### Task 7: Показать проверку рядом с командой запуска

**Files**

- Modify: `frontend/src/domains/platform/settings/ui/RuntimeSettingsSection.tsx`
- Modify: `frontend/src/domains/platform/settings/ui/SettingsPage.tsx`
- Modify: `frontend/src/domains/platform/settings/hooks/useSettings.tsx`
- Modify: `frontend/src/domains/platform/settings/hooks/useCodingAgentModels.ts`
- Modify: `frontend/src/shared/i18n/locales/ru.json`
- Modify: `frontend/src/shared/i18n/locales/en.json`
- Test: `frontend/src/domains/platform/settings/ui/RuntimeSettingsSection.test.tsx`
- Test: `frontend/src/domains/platform/settings/hooks/useSettings.test.tsx`

- [ ] **Step 1: Зафиксировать UX.** Переиспользовать props из существующего теста Runtime. Отдельно проверить видимость после сохранения и недоступность для read-only или изменённой команды.

```tsx
const check = vi.fn();
const { rerender } = render(<RuntimeSettingsSection {...props}
  agentConfigurationDirty onCheckAgent={check} checkingAgent={false} />);
expect(screen.getByRole('button', { name: 'Check agent' })).toBeDisabled();
rerender(<RuntimeSettingsSection {...props}
  agentConfigurationDirty={false} onCheckAgent={check} checkingAgent={false} />);
fireEvent.click(screen.getByRole('button', { name: 'Check agent' }));
expect(check).toHaveBeenCalledOnce();
```

Проверить перезагрузку опций после успешного результата и очистку опций при сохранении новой команды у того же агента. У старого запроса, который ответит после сохранения, результат должен быть отброшен.

- [ ] **Step 2: Увидеть падение.** Выполнить `(cd frontend && npm test -- src/domains/platform/settings/ui/RuntimeSettingsSection.test.tsx src/domains/platform/settings/hooks/useSettings.test.tsx)`. Ожидается ошибка отсутствия кнопки или новых props.

- [ ] **Step 3: Подключить форму.** В `useSettings` хранить последний подтверждённый ответ сервера после GET и успешного PUT. Сравнивать только агентские поля команды, эффективного JSON и login shell. Формировать `savedConfigurationKey` как JSON-массив этих значений. Передавать флаг несохранённых изменений и свойство `loading` в кнопку.

```tsx
<Button
  htmlType="button"
  disabled={readOnly || agentConfigurationDirty}
  loading={checkingAgent}
  onClick={onCheckAgent}
>
  {t('settingsPage.checkAgent')}
</Button>
```

Расширить `useCodingAgentModels` параметром `savedConfigurationKey` и возвращать `reload()`, который увеличивает локальный счётчик загрузки. Включить ключ, сохранённый ID агента и счётчик в зависимости запроса. При смене сохранённой конфигурации очистить список синхронно с выбором ключа, а устаревший ответ отбросить по текущему ключу. Успех проверки вызывает `reload()`. Код недоступности каталога отображать как «Проверьте агента».

Вывести локализованные строки для ожидания воркера, ожидания применения настроек, выполнения, успеха с числом моделей и причины ошибки. Показывать результаты в live region рядом с командой. При сохранении полей, не влияющих на запуск агента, оставлять ключ и текущий список прежними.

```tsx
<div role="status" data-testid="coding-agent-check-status">{checkStatusText}</div>
```

- [ ] **Step 4: Проверить.** Повторить тесты шага 2 и выполнить `(cd frontend && npm test && npm run typecheck && npm run lint)`. Ожидаются успешные UI-проверки и одинаковый набор ключей в `ru` и `en`.
- [ ] **Step 5: Сделать коммит.** Стадировать только относящиеся к проверке правки и выполнить `git commit -m "ui(settings): check the saved coding agent from runtime"`.

### Task 8: Переключить все штатные роли и убрать bootstrap JSON

**Files**

- Modify: `backend/core/src/main/java/ru/hgd/sdlc/bootstrap/RunModelCatalogConfiguration.java`
- Modify: `backend/api/src/main/java/ru/hgd/sdlc/bootstrap/ApiWorkerModelCatalogConfiguration.java`
- Modify: `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogConfiguration.java`
- Modify: `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java`
- Create: `backend/worker/src/main/java/ru/hgd/sdlc/application/execution/port/out/AcpModelCatalogProbe.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java`
- Delete: `backend/core/src/main/java/ru/hgd/sdlc/application/settings/ExecutionModelProfileBootstrap.java`
- Delete: `backend/core/src/main/java/ru/hgd/sdlc/application/settings/ExecutionModelProfiles.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/settings/ExecutionSettingsRevisions.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/settings/ExecutionSettingsSnapshot.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java`
- Modify: `backend/core/src/main/java/ru/hgd/sdlc/application/settings/WorkerExecutionSettings.java`
- Modify: `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerSettingsApplier.java`
- Modify: `backend/core/src/main/resources/db/changelog/145-unified-agent-model-catalog.sql`
- Modify: `backend/standalone/src/e2e/java/ru/hgd/sdlc/adapters/plugin/agent/acp/StubCodingAgentModelCatalogAdapter.java`
- Modify: `backend/standalone/src/e2e/java/ru/hgd/sdlc/bootstrap/E2eStubCodingAgentSeed.java`
- Test: `backend/api/src/test/java/ru/hgd/sdlc/bootstrap/api/ApiV2ModuleContextPostgresTest.java`
- Test: `backend/api/src/test/java/ru/hgd/sdlc/bootstrap/ApiWorkerModelCatalogConfigurationTest.java`
- Test: `backend/core/src/test/java/ru/hgd/sdlc/application/settings/ExecutionSettingsRevisionsTest.java`
- Test: `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerModelCatalogPostgresTest.java`
- Test: `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/WorkerExecutionV2MigrationPostgresTest.java`

- [ ] **Step 1: Убрать переменные из тестового запуска ролей.** Из `ApiV2ModuleContextPostgresTest` и сценария PostgreSQL для standalone убрать `hgsdlc.worker.model-catalog.enabled` и `hgsdlc.worker.model-catalog.profiles-json`. После boot проверить идентичный ключ каталога на обоих ролях при разных execution profile и чистой БД.

```java
assertThat(context.getBean(RuntimeModelSelection.class).current().catalogKey()).isEqualTo("agent:qwen");
assertThat(context.getBean(CodingAgentModelCatalogPort.class)).isInstanceOf(SharedWorkerModelCatalog.class);
```

Для теста upgrade заполнить профильный список и незавершённое задание до переключения. После миграции проверить удаление этих записей и сохранность Runtime-настроек и истории Run.

- [ ] **Step 2: Увидеть падение.** Выполнить `(cd backend && ./gradlew :api:test --tests '*ApiV2ModuleContextPostgresTest' :standalone:test --tests '*WorkerModelCatalogPostgresTest')`. Ожидается, что роль без флага пока получает старый адаптер или недоступный каталог.

- [ ] **Step 3: Удалить зависимость от манифеста.** Для управляемого runtime убрать условие `@ConditionalOnProperty` с общего каталога и discovery. Результат чтения настроек воркером содержит ревизию и лимиты. Удалить чтение прежнего манифеста и его проверку в `WorkerSettingsApplier`. Сохранить `_internal.execution_profiles` среди закрытых ключей для старых БД до отдельной очистки внутренних настроек.

```java
public record ExecutionSettingsSnapshot(long revision, AcpCapacityLimits capacityLimits) {}

// ExecutionSettingsRevisions.readAfter
return Optional.of(new ExecutionSettingsSnapshot(revision, capacitySnapshot.get()));
```

Удалить роль bootstrap и тесты удалённых классов. Выделить интерфейс получения моделей на воркере. ACP-адаптер реализует этот интерфейс существующим `probeModels`. Удалить из него map локального кеша, вычисление TTL и read-through. Удалить вызовы локального кеша из managed runtime. Для исторических тестовых режимов держать подмену в тестовом коде.

```java
@FunctionalInterface
public interface AcpModelCatalogProbe {
    List<AcpModelInfo> probeModels(String codingAgent);
}
```

У E2E переместить детерминированный список `e2e-default` из читающего порта в реализацию `AcpModelCatalogProbe`. В `WorkerModelCatalogConfiguration` инжектировать probe в `WorkerModelDiscovery`. После сохранения E2E-агента поставить начальную задачу `MISSING_SNAPSHOT` и дождаться публикации в подготовке тестовой среды. Проверка команды запуска в E2E пользуется той же заглушкой. Backend-тесты ACP покрывают реальный запуск процесса.

- [ ] **Step 4: Очистить старые профильные списки при переходе.** В отдельном changeset того же SQL-файла удалить пересоздаваемые записи прежнего формата. Подключать этот changeset при согласованном обновлении ролей. Первое обращение к каталогу автоматически создаёт запись агента из сохранённых настроек.

```sql
--changeset hgd:145-drop-legacy-model-catalog-cache dbms:postgresql,h2
DELETE FROM agent_model_catalog WHERE profile_key LIKE 'v1:%';
```

- [ ] **Step 5: Проверить.** Повторить команду шага 2, затем выполнить `(cd backend && ./gradlew test && ./gradlew :standalone:postgresMigrationTest)`. Ожидаются общий каталог без переменных, штатная готовность воркеров и миграция обеих схем.
- [ ] **Step 6: Сделать коммит.** Стадировать файлы задачи и выполнить `git commit -m "refactor(runtime): enable model catalogs without a profile manifest"`.

### Task 9: Удалить переменные из развёртывания и проверить первый Run

**Files**

- Modify: `deploy/.env.split.example`
- Modify: `deploy/compose.split.yaml`
- Modify: `deploy/install-local.sh`
- Modify: `deploy/k8s/stand-api.yaml`
- Modify: `deploy/k8s/stand-worker.yaml`
- Modify: `deploy/k8s/kustomization.yaml`
- Modify: `deploy/k8s/README.md`
- Modify: `docs/user-guide/getting-started/docker-installation.md`
- Modify: `docs/user-guide/getting-started/coding-agents.md`
- Modify: `docs/user-guide/getting-started/first-run.md`
- Modify: `docs/spec/execution/run_lifecycle/worker-execution-design-v2.html` — оба раздела с якорем `model-discovery-preflight`.
- Create and test: `testing/e2e/tests/runtime-agent-check.spec.ts`

- [ ] **Step 1: Зафиксировать E2E-сценарий.** Использовать обычную авторизацию Playwright. Проверить реальный запрос к изолированному E2E backend и обновление Runtime после успешной проверки.

```ts
import { expect, test } from '@playwright/test';

test('checks the saved coding agent in Runtime', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('hg-i18n-lang', 'en'));
  await page.goto('/#/settings');
  await expect(page.getByText('Runtime Settings', { exact: true }).first()).toBeVisible();
  const accepted = page.waitForResponse(response =>
    response.url().endsWith('/api/settings/coding-agent/check')
    && response.request().method() === 'POST'
    && response.status() === 202);
  await page.getByRole('button', { name: 'Check agent' }).click();
  await accepted;
  await expect(page.getByTestId('coding-agent-check-status')).toContainText('1 model');
});
```

- [ ] **Step 2: Зафиксировать текущий контракт развёртывания.** Выполнить команду ниже. Ожидаются совпадения в Compose, установщике, ConfigMap и руководствах.

```bash
rg --hidden -n 'HGSDLC_WORKER_MODEL_CATALOG_(PROFILES_JSON|ENABLED)|execution-model-profiles' deploy docs/user-guide
```

- [ ] **Step 3: Очистить конфигурацию установки.** Удалить строки обеих переменных из env и Compose, подстановку через `sed` в установщике, env-блоки из Kubernetes и ключ `execution-model-profiles` из ConfigMap. Обновить шаги установки и контракт каталога в действующих руководствах. Порядок в руководстве: установить и авторизовать CLI на воркере, сохранить конфигурацию в Runtime, нажать «Проверить агента», выбрать модель и выполнить тестовый Run. Указать, что старый список удаляется при изменении конфигурации, а плановое обновление выполняется до истечения TTL.

- [ ] **Step 4: Проверить развёртывание и путь оператора.** Повторить поиск из шага 2. Совпадения в целевых путях отсутствуют. Собрать конфигурацию split с заполненным локальным env и существующий Kubernetes overlay. Запустить изолированный E2E из корня.

```bash
docker compose --env-file "${HGSDLC_SPLIT_ENV_FILE:?Укажите путь к заполненному split env}" -f deploy/compose.split.yaml config --quiet
kubectl kustomize deploy/k8s
testing/e2e/scripts/run-local.sh -- tests/runtime-agent-check.spec.ts
```

На подготовленном стенде отдельно проверить standalone и split на чистой и обновлённой БД. Сохранить рабочую команду, проверить агента, выбрать модель, выполнить Flow с AI-нодой и сверить фактическую модель. Затем сохранить нерабочую команду, проверить удаление прежнего списка и отображение причины ошибки. Восстановить команду и получить свежий список.

- [ ] **Step 5: Сделать коммит.** Стадировать файлы задачи и выполнить `git commit -m "chore(deploy): remove model catalog profile configuration"`.

## Критерии приёмки

- [ ] Один список на агента читается из БД в standalone и split на чистой и обновлённой установке.
- [ ] Ручная проверка запускает сохранённую команду и сообщает результат. По успеху селектор моделей обновляется.
- [ ] Смена команды, JSON, login shell или агента удаляет снимок прежней конфигурации. Запоздавшая проверка не возвращает список.
- [ ] Плановая проверка стартует до истечения TTL. Подтверждённое исчезновение модели запускает обновление. Одновременные причины обновления используют одну задачу.
- [ ] Независимая от каталога правка Runtime сохраняет текущий список. Запоздавшая ошибка старого Run сохраняет новую ревизию.
- [ ] Переменная `HGSDLC_WORKER_MODEL_CATALOG_PROFILES_JSON` удалена из активного кода, установки и руководств. Профиль исполнения для назначения Run продолжает работать.
- [ ] Проходят backend, PostgreSQL migration, frontend и изолированные E2E-проверки. Для реального ACP есть текстовый результат прогона в обеих топологиях.
