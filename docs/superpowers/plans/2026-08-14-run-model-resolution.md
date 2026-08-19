# Run Model Resolution Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use `superpowers:subagent-driven-development` (recommended) or `superpowers:executing-plans` to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Цель:** Получать модели из ACP coding agent при каждом создании run, выбирать первую модель по умолчанию, подставлять её в AI-ноды без модели, заменять недоступные модели и показывать результат пользователю.

**Архитектура:** Новый application-порт получает упорядоченный каталог моделей из краткоживущей ACP-сессии, а единый `RunModelResolutionService` разрешает модели для preflight, обычного run lifecycle и benchmark. Эффективные модели записываются в `flow_snapshot_json`, а объяснение выбора — в новом `model_resolution_json`; frontend Run Launch выполняет preflight и явное подтверждение, Run Console отображает сохранённые замены.

**Стек:** Java 21, Spring Boot, Jackson, Liquibase, JUnit 5, Mockito, React, TypeScript, Ant Design, Vitest, Testing Library.

## Глобальные ограничения

- Список моделей всегда берётся из ответа `session/new` настроенного ACP coding agent.
- Если модель запуска не передана, выбирается первый валидный элемент упорядоченного списка агента.
- Пустое поле `model` AI-ноды получает модель запуска без предупреждения.
- Доступная явно заданная модель AI-ноды сохраняется.
- Недоступная явно заданная модель AI-ноды заменяется моделью запуска.
- Ручной Run Launch обязан показать modal замен до создания run.
- Scheduled, webhook, external API, product UI и benchmark используют неявное согласие.
- Эффективные модели и сведения о заменах неизменяемы после создания run.
- Старые run с `model_resolution_json = NULL` должны продолжить работать.
- Новые зависимости не добавляются.
- Весь production-код пишется только после наблюдаемого падения соответствующего теста.

---

## Карта файлов

Новые backend-файлы:

- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java` — application-граница получения моделей агента.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/model/RunModelResolution.java` — результат разрешения и сохраняемые metadata.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/exception/RunModelException.java` — стабильные коды ошибок моделей.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java` — единственные правила выбора и замены моделей.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/command/RunModelPreflightCommand.java` — вход application-use-case preflight.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunModelPreflightResult.java` — выход preflight.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/RunModelPreflightUseCase.java` — входной порт preflight.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelPreflightService.java` — авторизация и анализ выбранного flow.
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessLauncher.java` — общий запуск ACP-процесса и подготовка окружения.
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java` — краткоживущий ACP model probe.
- `backend/src/main/resources/db/changelog/093-run-model-resolution.sql` — nullable JSON snapshot моделей.

Новые frontend-файлы:

- `frontend/src/domains/runtime/run-launch/hooks/useRunModelPreflight.ts` — состояние каталога моделей и retry.
- `frontend/src/domains/runtime/run-launch/ui/RunModelSection.tsx` — select модели и состояние загрузки/ошибки.
- `frontend/src/domains/runtime/run-console/ui/RunModelResolutionNotice.tsx` — предупреждение и детали разрешения моделей.

Существующие orchestration-файлы изменяются только для подключения этих единиц; правила разрешения не дублируются в controller, lifecycle, benchmark или UI.

---

### Задача 1: Чистое разрешение моделей и стабильные ошибки

**Файлы:**

- Создать: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java`
- Создать: `backend/src/main/java/ru/hgd/sdlc/application/execution/model/RunModelResolution.java`
- Создать: `backend/src/main/java/ru/hgd/sdlc/application/execution/exception/RunModelException.java`
- Создать: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java`
- Создать тест: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionServiceTest.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/GlobalExceptionHandler.java`
- Изменить тест: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/GlobalExceptionHandlerTest.java`

**Интерфейсы:**

- Порт: `List<AcpModelInfo> loadModels(String codingAgent)`.
- Основной метод: `RunModelResolution resolve(FlowModel flow, String codingAgent, String requestedModel, boolean explicitConfirmation)`.
- Повторное использование каталога для benchmark: `RunModelResolution resolve(FlowModel flow, List<AcpModelInfo> availableModels, String requestedModel, boolean explicitConfirmation)`.
- Получение одного каталога для нескольких flow: `List<AcpModelInfo> loadModels(String codingAgent)`.
- Результат содержит `resolvedFlow`, полные `availableModels`, `selectedModel`, `defaultedNodeIds`, `replacements` и `confirmation`.

- [ ] **Шаг 1: написать падающие тесты правил разрешения**

Создать тесты, работающие с реальным `RunModelResolutionService` и мокирующие только внешний порт:

```java
class RunModelResolutionServiceTest {
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final CodingAgentModelCatalogPort catalogPort = Mockito.mock(CodingAgentModelCatalogPort.class);
    private final RunModelResolutionService service = new RunModelResolutionService(catalogPort, objectMapper);

    @Test
    void resolvesBlankAndUnavailableModelsAndPreservesAvailableModel() {
        Mockito.when(catalogPort.loadModels("codex")).thenReturn(List.of(
                new AcpModelInfo("gpt-5.3-codex", "GPT-5.3 Codex", "default"),
                new AcpModelInfo("gpt-5.2-codex", "GPT-5.2 Codex", "stable")
        ));
        FlowModel flow = FlowModel.builder().nodes(List.of(
                NodeModel.builder().id("blank").nodeKind("ai").build(),
                NodeModel.builder().id("available").nodeKind("ai").model("gpt-5.2-codex").build(),
                NodeModel.builder().id("missing").nodeKind("ai").model("old-model").build(),
                NodeModel.builder().id("gate").nodeKind("human_approval").model("do-not-touch").build()
        )).build();

        RunModelResolution result = service.resolve(flow, "codex", null, false);

        Assertions.assertEquals("gpt-5.3-codex", result.selectedModel());
        Assertions.assertEquals("gpt-5.3-codex", result.resolvedFlow().getNodes().get(0).getModel());
        Assertions.assertEquals("gpt-5.2-codex", result.resolvedFlow().getNodes().get(1).getModel());
        Assertions.assertEquals("gpt-5.3-codex", result.resolvedFlow().getNodes().get(2).getModel());
        Assertions.assertEquals("do-not-touch", result.resolvedFlow().getNodes().get(3).getModel());
        Assertions.assertEquals(List.of("blank"), result.defaultedNodeIds());
        Assertions.assertEquals("old-model", result.replacements().getFirst().configuredModel());
        Assertions.assertEquals(RunModelResolution.Confirmation.IMPLICIT, result.confirmation());
        Assertions.assertNull(flow.getNodes().getFirst().getModel(), "source flow must not be mutated");
    }

    @Test
    void recordsExplicitConfirmationOnlyWhenReplacementExists() {
        List<AcpModelInfo> models = List.of(new AcpModelInfo("model-a", "Model A", null));
        FlowModel flow = FlowModel.builder().nodes(List.of(
                NodeModel.builder().id("missing").type("ai").model("model-b").build()
        )).build();

        RunModelResolution result = service.resolve(flow, models, "model-a", true);

        Assertions.assertEquals(RunModelResolution.Confirmation.EXPLICIT, result.confirmation());
    }

    @Test
    void rejectsEmptyCatalogAndUnavailableRequestedModel() {
        FlowModel flow = FlowModel.builder().nodes(List.of()).build();
        RunModelException empty = Assertions.assertThrows(
                RunModelException.class,
                () -> service.resolve(flow, List.of(), null, false)
        );
        Assertions.assertEquals("CODING_AGENT_MODEL_CATALOG_EMPTY", empty.getErrorCode());

        RunModelException unavailable = Assertions.assertThrows(
                RunModelException.class,
                () -> service.resolve(
                        flow,
                        List.of(new AcpModelInfo("model-a", "Model A", null)),
                        "model-b",
                        false
                )
        );
        Assertions.assertEquals("RUN_MODEL_UNAVAILABLE", unavailable.getErrorCode());
    }
}
```

- [ ] **Шаг 2: запустить тесты и подтвердить RED**

Команда:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunModelResolutionServiceTest"
```

Ожидаемый результат: compilation failure, потому что новые типы ещё отсутствуют.

- [ ] **Шаг 3: реализовать минимальные типы и сервис**

Порт:

```java
public interface CodingAgentModelCatalogPort {
    List<AcpModelInfo> loadModels(String codingAgent);
}
```

Результат:

```java
public record RunModelResolution(
        FlowModel resolvedFlow,
        List<AcpModelInfo> availableModels,
        String selectedModel,
        List<String> defaultedNodeIds,
        List<ModelReplacement> replacements,
        Confirmation confirmation
) {
    public enum Confirmation { EXPLICIT, IMPLICIT, NOT_REQUIRED }

    public record ModelReplacement(
            @JsonProperty("node_id") String nodeId,
            @JsonProperty("configured_model") String configuredModel,
            @JsonProperty("effective_model") String effectiveModel
    ) {}

    public List<String> availableModelIds() {
        return availableModels.stream().map(AcpModelInfo::modelId).toList();
    }
}
```

`RunModelResolutionService` должен:

```java
public RunModelResolution resolve(
        FlowModel flow,
        List<AcpModelInfo> availableModels,
        String requestedModel,
        boolean explicitConfirmation
) {
    List<AcpModelInfo> validModels = availableModels == null ? List.of() : availableModels.stream()
            .filter(Objects::nonNull)
            .filter(model -> TextUtil.trimToNull(model.modelId()) != null)
            .toList();
    if (validModels.isEmpty()) {
        throw RunModelException.catalogEmpty();
    }
    String selected = TextUtil.trimToNull(requestedModel);
    if (selected == null) {
        selected = validModels.getFirst().modelId();
    }
    Set<String> availableIds = validModels.stream()
            .map(AcpModelInfo::modelId)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    if (!availableIds.contains(selected)) {
        throw RunModelException.modelUnavailable(selected);
    }
    FlowModel resolved = objectMapper.convertValue(flow, FlowModel.class);
    List<String> defaulted = new ArrayList<>();
    List<RunModelResolution.ModelReplacement> replacements = new ArrayList<>();
    for (NodeModel node : resolved.getNodes() == null ? List.<NodeModel>of() : resolved.getNodes()) {
        if (!isAiNode(node)) {
            continue;
        }
        String configured = TextUtil.trimToNull(node.getModel());
        if (configured == null) {
            node.setModel(selected);
            defaulted.add(node.getId());
        } else if (!availableIds.contains(configured)) {
            node.setModel(selected);
            replacements.add(new RunModelResolution.ModelReplacement(node.getId(), configured, selected));
        }
    }
    RunModelResolution.Confirmation confirmation = replacements.isEmpty()
            ? RunModelResolution.Confirmation.NOT_REQUIRED
            : explicitConfirmation
            ? RunModelResolution.Confirmation.EXPLICIT
            : RunModelResolution.Confirmation.IMPLICIT;
    return new RunModelResolution(resolved, validModels, selected, defaulted, replacements, confirmation);
}
```

`isAiNode` сначала проверяет `node_kind`, затем legacy-поле `type`, с trim и
case-insensitive сравнением с `ai`.

- [ ] **Шаг 4: добавить HTTP mapping стабильных ошибок**

`RunModelException` хранит `errorCode` и safe message. В
`GlobalExceptionHandler` вернуть:

```java
@ExceptionHandler(RunModelException.class)
public ResponseEntity<ApiError> handleRunModel(RunModelException ex) {
    HttpStatus status = "CODING_AGENT_MODEL_CATALOG_UNAVAILABLE".equals(ex.getErrorCode())
            ? HttpStatus.SERVICE_UNAVAILABLE
            : HttpStatus.BAD_REQUEST;
    return ResponseEntity.status(status).body(ApiError.of(ex.getErrorCode(), ex.getMessage()));
}
```

Добавить controller-advice тесты для HTTP 503/400 и точных кодов.

- [ ] **Шаг 5: запустить тесты и подтвердить GREEN**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunModelResolutionServiceTest" --tests "ru.hgd.sdlc.adapters.rest.GlobalExceptionHandlerTest"
```

Ожидаемый результат: PASS.

- [ ] **Шаг 6: commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentModelCatalogPort.java backend/src/main/java/ru/hgd/sdlc/application/execution/model/RunModelResolution.java backend/src/main/java/ru/hgd/sdlc/application/execution/exception/RunModelException.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionService.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/GlobalExceptionHandler.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelResolutionServiceTest.java backend/src/test/java/ru/hgd/sdlc/adapters/rest/GlobalExceptionHandlerTest.java
git commit -m "feat(runtime): resolve run models"
```

---

### Задача 2: Получение каталога из краткоживущей ACP-сессии

**Файлы:**

- Создать: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessLauncher.java`
- Создать: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java`
- Создать тест: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java`
- Создать тест: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessLauncherTest.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java`
- Изменить тест: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManagerTest.java`

**Интерфейсы:**

- `AcpProcessLauncher.start(String codingAgent, Path workspaceRoot, UUID contextId, List<String> additionalCliArgs, Map<String,String> environment)` возвращает `StartedAcpProcess` с command/process/connection.
- `AcpProcessLauncher.stop(StartedAcpProcess)` закрывает JSON-RPC и всё дерево процесса.
- Adapter реализует `CodingAgentModelCatalogPort.loadModels`.
- `AcpProcessManager.acquireTransientSlot()`/`releaseTransientSlot()` учитывают model probe в общем `acp_max_live_processes`.

- [ ] **Шаг 1: написать падающий adapter-тест реального lifecycle ресурсов**

Использовать fake `AcpProcessLauncher`, который возвращает mock connection с полным
`SessionModelState`, и настоящий `@TempDir`:

```java
@Test
void loadsOrderedModelsAndAlwaysStopsProbe(@TempDir Path tempDir) {
    AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
    Mockito.when(connection.newSession(Mockito.any())).thenReturn(new AcpClientSideConnection.SessionResult(
            "session-1",
            new AcpClientSideConnection.SessionModelState(
                    List.of(
                            new AcpClientSideConnection.ModelInfo("model-a", "Model A", "first"),
                            new AcpClientSideConnection.ModelInfo("model-b", "Model B", "second")
                    ),
                    "model-a"
            )
    ));
    AcpProcessLauncher launcher = Mockito.mock(AcpProcessLauncher.class);
    AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
    AcpProcessLauncher.StartedAcpProcess started = new AcpProcessLauncher.StartedAcpProcess(
            "codex-acp", Mockito.mock(Process.class), connection
    );
    Mockito.when(launcher.start(Mockito.eq("codex"), Mockito.any(), Mockito.any(), Mockito.eq(List.of()), Mockito.anyMap()))
            .thenReturn(started);
    AcpCodingAgentModelCatalogAdapter adapter = new AcpCodingAgentModelCatalogAdapter(
            launcher, processManager, tempDir
    );

    List<AcpModelInfo> result = adapter.loadModels("codex");

    Assertions.assertEquals(List.of("model-a", "model-b"), result.stream().map(AcpModelInfo::modelId).toList());
    Mockito.verify(processManager).acquireTransientSlot();
    Mockito.verify(launcher).stop(started);
    Mockito.verify(processManager).releaseTransientSlot();
    try (Stream<Path> remaining = Files.list(tempDir)) {
        Assertions.assertEquals(0, remaining.count());
    }
}
```

Добавить второй тест: `connection.newSession` бросает исключение, `launcher.stop`
всё равно вызывается, наружу выходит `RunModelException` с кодом
`CODING_AGENT_MODEL_CATALOG_UNAVAILABLE` без command/workspace в message.

- [ ] **Шаг 2: запустить тест и подтвердить RED**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapterTest"
```

Ожидаемый результат: compilation failure для отсутствующих adapter/launcher.

- [ ] **Шаг 3: вынести общий запуск процесса**

Перенести из `AcpProcessManager` в `AcpProcessLauncher` без изменения поведения:

- `settingsService.getRuntimeAgentLaunchCommand(codingAgent)`;
- `ProcessShells.bashCommand(command)`;
- добавление существующих `additionalCliArgs` с безопасным shell quoting;
- рабочую директорию workspace;
- `HGSDLC_ACP_RUN_ID` и `HGSDLC_ACP_WORKSPACE_ROOT`;
- копирование Codex `auth.json` в локальный `.codex-home` и установку `CODEX_HOME`;
- `ProcessShells.configureBashEnvironment`;
- создание `AcpClientSideConnection` и `initialize()`;
- завершение всего дерева процесса с текущими TERM/KILL timeout.

`AcpProcessManager.ensureRunProcess` должен вызывать launcher и сохранять тот же
`AcpRunProcess`. Его package-visible `configureProcessEnvironment` заменить
тестами непосредственно `AcpProcessLauncher`; не добавлять test-only API.

Добавить в manager отдельный счётчик transient probes. Синхронизированный
`acquireTransientSlot()` применяет существующую попытку вытеснить idle gate
process, затем либо увеличивает счётчик, либо бросает
`AcpProcessLimitReachedException`. `liveCount()` включает transient-счётчик;
`releaseTransientSlot()` уменьшает его не ниже нуля и публикует освобождение
slot. Adapter получает slot до `launcher.start` и освобождает его в `finally`.

- [ ] **Шаг 4: реализовать catalog adapter**

Основной метод:

```java
@Override
public List<AcpModelInfo> loadModels(String codingAgent) {
    Path workspace = null;
    AcpProcessLauncher.StartedAcpProcess started = null;
    boolean slotAcquired = false;
    try {
        workspace = Files.createTempDirectory(tempRoot, "hgsdlc-model-catalog-");
        UUID probeId = UUID.randomUUID();
        processManager.acquireTransientSlot();
        slotAcquired = true;
        started = launcher.start(codingAgent, workspace, probeId, List.of(), Map.of());
        var session = started.connection().newSession(workspace);
        var state = session.models();
        if (state == null || state.availableModels() == null) {
            return List.of();
        }
        return state.availableModels().stream()
                .map(model -> new AcpModelInfo(model.modelId(), model.name(), model.description()))
                .toList();
    } catch (RunModelException ex) {
        throw ex;
    } catch (Exception ex) {
        throw RunModelException.catalogUnavailable();
    } finally {
        if (started != null) {
            launcher.stop(started);
        }
        if (slotAcquired) {
            processManager.releaseTransientSlot();
        }
        if (workspace != null) {
            try {
                FileSystemUtils.deleteRecursively(workspace);
            } catch (IOException cleanupError) {
                log.warn("model_catalog_workspace_cleanup_failed path={}", workspace, cleanupError);
            }
        }
    }
}
```

- [ ] **Шаг 5: прогнать adapter и regression-тесты manager**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapterTest" --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncherTest" --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManagerTest"
```

Ожидаемый результат: PASS; существующие manager-тесты подтверждают отсутствие
изменений run ACP lifecycle.

- [ ] **Шаг 6: commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessLauncher.java backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapter.java backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpCodingAgentModelCatalogAdapterTest.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessLauncherTest.java backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManagerTest.java
git commit -m "feat(runtime): load coding agent models"
```

---

### Задача 3: Персистентный snapshot разрешения моделей и REST mapping

**Файлы:**

- Создать: `backend/src/main/resources/db/changelog/093-run-model-resolution.sql`
- Изменить: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Изменить тест: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapperTest.java`
- Изменить тест: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java`

**Интерфейсы:**

- `RunEntity.modelResolutionJson` — nullable `TEXT`.
- `RunStateTxService.createRun` принимает `modelResolutionJson` сразу после `flowSnapshotJson`.
- REST возвращает разобранный `model_resolution`, для legacy-run — `null`.

- [ ] **Шаг 1: написать падающие persistence/mapping тесты**

В `RuntimeRestMapperTest`:

```java
@Test
void runResponsesIncludeParsedModelResolution() {
    RunEntity run = baseRun();
    run.setModelResolutionJson("""
            {"version":1,"selected_model":"model-a","available_models":["model-a"],
             "defaulted_node_ids":["draft"],"replacements":[],"confirmation":"not_required"}
            """);

    RuntimeController.RunCreateResponse created = mapper.toRunCreateResponse(run);
    RuntimeController.RunResponse detail = mapper.toRunResponse(run, null, null, null, List.of(), List.of(), false);

    Assertions.assertEquals("model-a", ((Map<?, ?>) created.modelResolution()).get("selected_model"));
    Assertions.assertEquals("model-a", ((Map<?, ?>) detail.modelResolution()).get("selected_model"));
}

@Test
void legacyRunReturnsNullModelResolution() {
    RuntimeController.RunResponse detail = mapper.toRunResponse(baseRun(), null, null, null, List.of(), List.of(), false);
    Assertions.assertNull(detail.modelResolution());
}
```

В migration-тест добавить проверку существования nullable-колонки
`runs.model_resolution_json`.

- [ ] **Шаг 2: запустить тесты и подтвердить RED**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapperTest" --tests "ru.hgd.sdlc.runtime.RuntimeLifecycleMigrationTest"
```

Ожидаемый результат: compilation/assertion failure для отсутствующих полей.

- [ ] **Шаг 3: добавить Liquibase migration и entity field**

`093-run-model-resolution.sql`:

```sql
--liquibase formatted sql

--changeset hgd:093-run-model-resolution
ALTER TABLE runs ADD COLUMN model_resolution_json TEXT;
```

В конец master changelog:

```yaml
  - include:
      file: db/changelog/093-run-model-resolution.sql
```

В `RunEntity`:

```java
@Column(name = "model_resolution_json", columnDefinition = "TEXT")
private String modelResolutionJson;
```

- [ ] **Шаг 4: провести поле через persistence и REST**

Добавить аргумент `String modelResolutionJson` в основной overload
`RunStateTxService.createRun`, вызвать `.modelResolutionJson(modelResolutionJson)`, а
legacy overload передаёт `null`.

Добавить в REST records:

```java
@JsonProperty("model_resolution") Object modelResolution
```

и в mapper использовать существующий `parseJson(run.getModelResolutionJson())`.
Также добавить `@JsonProperty("launch_source") String launchSource` в
`RunResponse`, чтобы Run Console мог дать контекст; значение —
`run.getLaunchSource().apiValue()` или `null`.

- [ ] **Шаг 5: исправить все compile-time call sites новым аргументом `null`**

До подключения resolver каждый вызов `RunStateTxService.createRun` передаёт
`null` сразу после `flowSnapshotJson`; это касается production и test fixtures.
Проверить полноту командой:

```bash
cd backend && ./gradlew compileJava compileTestJava
```

Ожидаемый результат: BUILD SUCCESSFUL.

- [ ] **Шаг 6: прогнать тесты и подтвердить GREEN**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapperTest" --tests "ru.hgd.sdlc.runtime.RuntimeLifecycleMigrationTest"
```

Ожидаемый результат: PASS.

- [ ] **Шаг 7: commit**

```bash
git add backend/src/main/resources/db/changelog/093-run-model-resolution.sql backend/src/main/resources/db/changelog/db.changelog-master.yaml backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java backend/src/test/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapperTest.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java
git commit -m "feat(runtime): persist run model resolution"
```

---

### Задача 4: Авторитетное разрешение моделей во всех путях создания run

**Файлы:**

- Изменить: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`
- Изменить тест: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`
- Изменить тест: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScheduleServiceTest.java`
- Изменить тест: `backend/src/test/java/ru/hgd/sdlc/runtime/ExternalRuntimeControllerTest.java`
- Изменить тест: `backend/src/test/java/ru/hgd/sdlc/benchmark/application/BenchmarkServiceTest.java`

**Интерфейсы:**

- В конец canonical `CreateRunCommand`: `String runModel`, `Boolean confirmModelReplacements`.
- Все compatibility-конструкторы передают `null, false`.
- Интерактивные REST requests принимают `run_model` и `confirm_model_replacements`.
- Scheduled/external/benchmark вызывают resolver с `requestedModel=null`, `explicitConfirmation=false`.

- [ ] **Шаг 1: написать падающий lifecycle-тест snapshot и metadata**

Добавить mock `RunModelResolutionService` в fixture и тест:

```java
@Test
void createRunPersistsEffectiveModelsAndExplicitResolutionMetadata() throws Exception {
    arrangeSuccessfulCreateRun(projectId, List.of(projectRepository(projectId, "main", "https://git/repo", "main")));
    FlowModel resolved = FlowModel.builder()
            .id("my-flow")
            .startNodeId("draft")
            .codingAgent("codex")
            .nodes(List.of(NodeModel.builder().id("draft").nodeKind("ai").model("model-a").build()))
            .build();
    RunModelResolution resolution = new RunModelResolution(
            resolved,
            List.of(new AcpModelInfo("model-a", "Model A", null)),
            "model-a",
            List.of("draft"),
            List.of(),
            RunModelResolution.Confirmation.NOT_REQUIRED
    );
    Mockito.when(runModelResolutionService.resolve(Mockito.any(), Mockito.eq("codex"), Mockito.eq("model-a"), Mockito.eq(true)))
            .thenReturn(resolution);
    CreateRunCommand command = successfulCommandWithModel("model-a", true);

    service.createRun(command, null);

    Mockito.verify(runStateTxService).createRun(
            Mockito.any(), Mockito.eq(projectId), Mockito.any(), Mockito.any(),
            Mockito.argThat(json -> json.contains("\"model\":\"model-a\"")),
            Mockito.argThat(json -> json.contains("\"selected_model\":\"model-a\"")),
            Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
            Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
            Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.anyBoolean(), Mockito.any(), Mockito.any()
    );
}
```

Проверка должна утверждать поведение сохранённых JSON, а не только факт вызова
mock: захватить оба аргумента, десериализовать flow в реальный `FlowModel` и
metadata в `Map`, затем сравнить значения.

- [ ] **Шаг 2: подтвердить RED**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest.createRunPersistsEffectiveModelsAndExplicitResolutionMetadata"
```

Ожидаемый результат: compilation failure для отсутствующих command fields/service dependency.

- [ ] **Шаг 3: подключить resolver к `RunLifecycleService`**

Сразу после `flowModel.setCodingAgent(flowVersion.getCodingAgent())`:

```java
RunModelResolution modelResolution = runModelResolutionService.resolve(
        flowModel,
        flowVersion.getCodingAgent(),
        command.runModel(),
        Boolean.TRUE.equals(command.confirmModelReplacements())
);
flowModel = modelResolution.resolvedFlow();
String modelResolutionJson = jsonPayloads.toJson(Map.of(
        "version", 1,
        "selected_model", modelResolution.selectedModel(),
        "available_models", modelResolution.availableModelIds(),
        "defaulted_node_ids", modelResolution.defaultedNodeIds(),
        "replacements", modelResolution.replacements(),
        "confirmation", modelResolution.confirmation().name().toLowerCase(Locale.ROOT)
));
```

Передать `modelResolutionJson` в `runStateTxService.createRun`. Все дальнейшие
операции — env scan, path normalization, MCP snapshot и flow serialization —
используют `resolvedFlow`.

- [ ] **Шаг 4: расширить transport и автоматические command call sites**

В `RunCreateRequest` и `ProjectRunCreateRequest`:

```java
@JsonProperty("run_model") String runModel,
@JsonProperty("confirm_model_replacements") Boolean confirmModelReplacements
```

`RuntimeRestMapper.toCreateRunCommand` передаёт оба поля. `toRunCreateRequest`
копирует их из project request. `ExternalLaunchRequest` принимает опциональное
`run_model`, но всегда передаёт `false` как explicit flag. Schedule command
передаёт `null, false` при каждом срабатывании.

- [ ] **Шаг 5: подключить benchmark без повторного probe для двух arm**

До сериализации `flowA`/`flowB` один раз получить модели:

```java
List<AcpModelInfo> availableModels = runModelResolutionService.loadModels(effectiveCodingAgent);
RunModelResolution resolutionA = runModelResolutionService.resolve(flowA, availableModels, null, false);
RunModelResolution resolutionB = runModelResolutionService.resolve(flowB, availableModels, null, false);
flowA = resolutionA.resolvedFlow();
flowB = resolutionB.resolvedFlow();
```

Для каждого прямого `runStateTxService.createRun` передать собственный
`modelResolutionJson`. `RunModelResolutionService.loadModels` — простой публичный
делегат порту, возвращающий неизменяемую копию списка.

- [ ] **Шаг 6: добавить regression-тесты автоматических источников**

В `RunScheduleServiceTest` захватить command каждого срабатывания:

```java
ArgumentCaptor<CreateRunCommand> commandCaptor = ArgumentCaptor.forClass(CreateRunCommand.class);
Mockito.verify(executionStartUseCase).createRun(commandCaptor.capture(), Mockito.isNull());
Assertions.assertNull(commandCaptor.getValue().runModel());
Assertions.assertFalse(Boolean.TRUE.equals(commandCaptor.getValue().confirmModelReplacements()));
```

В `ExternalRuntimeControllerTest` отправить прежний request без новых полей и
проверить captured command с `runModel=null` и
`confirmModelReplacements=false`. Второй request с `run_model=model-b` должен
передать `model-b`, но сохранить implicit flag `false`.

В `BenchmarkServiceTest` вернуть один catalog `model-a`, захватить два
`flowSnapshotJson` и два `modelResolutionJson` из `runStateTxService.createRun`,
десериализовать их и проверить:

```java
Mockito.verify(runModelResolutionService, Mockito.times(1)).loadModels("codex");
Assertions.assertEquals("model-a", savedFlowA.getNodes().getFirst().getModel());
Assertions.assertEquals("model-a", savedFlowB.getNodes().getFirst().getModel());
Assertions.assertEquals("not_required", metadataA.get("confirmation"));
Assertions.assertEquals("not_required", metadataB.get("confirmation"));
```

В `RuntimeRestMapperTest` сформировать `RunCreateRequest` с
`run_model=model-a`, `confirm_model_replacements=true` и сравнить оба поля
полученного `CreateRunCommand`.

- [ ] **Шаг 7: прогнать backend-тесты задачи**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest" --tests "ru.hgd.sdlc.runtime.application.RunScheduleServiceTest" --tests "ru.hgd.sdlc.runtime.ExternalRuntimeControllerTest" --tests "ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest" --tests "ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapperTest"
```

Ожидаемый результат: PASS.

- [ ] **Шаг 8: commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScheduleServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/ExternalRuntimeControllerTest.java backend/src/test/java/ru/hgd/sdlc/benchmark/application/BenchmarkServiceTest.java backend/src/test/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapperTest.java
git commit -m "feat(runtime): apply models to every run"
```

---

### Задача 5: Серверный model preflight

**Файлы:**

- Создать: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/RunModelPreflightCommand.java`
- Создать: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunModelPreflightResult.java`
- Создать: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/RunModelPreflightUseCase.java`
- Создать: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelPreflightService.java`
- Создать тест: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelPreflightServiceTest.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Изменить: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Изменить тест: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`

**Интерфейсы:**

- `RunModelPreflightUseCase.preflight(RunModelPreflightCommand, User)`.
- Endpoint: `POST /api/runs/model-preflight`.
- Request: `project_id`, `flow_canonical_name`, optional `selected_model`.
- Response: `available_models`, `selected_model`, `defaulted_node_ids`, `unavailable_model_nodes`.

- [ ] **Шаг 1: написать падающий service-тест**

```java
@Test
void preflightAuthorizesLoadsPublishedFlowAndReturnsResolution() {
    Mockito.when(authorizationService.requireLaunchFromRunConsole(projectId, user)).thenReturn(activeProject);
    Mockito.when(workflowRepository.findFirstByCanonicalName("flow@1.0")).thenReturn(Optional.of(publishedFlow));
    Mockito.when(catalogContentResolver.resolveFlowYaml(publishedFlow)).thenReturn("flow-yaml");
    Mockito.when(flowYamlParser.parse("flow-yaml")).thenReturn(flowModel);
    Mockito.when(runModelResolutionService.resolve(flowModel, "codex", null, false)).thenReturn(resolution);

    RunModelPreflightResult result = service.preflight(
            new RunModelPreflightCommand(projectId, "flow@1.0", null), user
    );

    Assertions.assertEquals("model-a", result.selectedModel());
    Assertions.assertEquals(List.of("draft"), result.defaultedNodeIds());
    Mockito.verify(authorizationService).requireLaunchFromRunConsole(projectId, user);
}
```

Добавить следующие самостоятельные тесты с точными assertions:

```java
@Test
void preflightRejectsArchivedProjectBeforeLoadingAgentModels() {
    Mockito.when(authorizationService.requireLaunchFromRunConsole(projectId, user)).thenReturn(archivedProject);
    Assertions.assertThrows(
            ValidationException.class,
            () -> service.preflight(new RunModelPreflightCommand(projectId, "flow@1.0", null), user)
    );
    Mockito.verifyNoInteractions(runModelResolutionService);
}

@Test
void preflightRejectsDraftOrDeprecatedFlow() {
    Mockito.when(authorizationService.requireLaunchFromRunConsole(projectId, user)).thenReturn(activeProject);
    Mockito.when(workflowRepository.findFirstByCanonicalName("flow@1.0")).thenReturn(Optional.of(draftFlow));
    Assertions.assertThrows(
            ValidationException.class,
            () -> service.preflight(new RunModelPreflightCommand(projectId, "flow@1.0", null), user)
    );
}
```

Для unavailable selected model использовать реальный `RunModelResolutionService`
с портом, возвращающим только `model-a`, передать `selected_model=model-b` и
проверить код `RUN_MODEL_UNAVAILABLE`.

- [ ] **Шаг 2: подтвердить RED**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunModelPreflightServiceTest"
```

Ожидаемый результат: compilation failure новых типов.

- [ ] **Шаг 3: реализовать use case и REST mapping**

Service повторяет только pre-run checks, необходимые до создания workspace:

```java
public RunModelPreflightResult preflight(RunModelPreflightCommand command, User user) {
    Project project = authorizationService.requireLaunchFromRunConsole(command.projectId(), user);
    if (project.getStatus() != ProjectStatus.ACTIVE) {
        throw new ValidationException("Project is archived and cannot be launched: " + command.projectId());
    }
    FlowVersion flow = workflowRepository.findFirstByCanonicalName(command.flowCanonicalName())
            .orElseThrow(() -> new NotFoundException("Flow not found: " + command.flowCanonicalName()));
    requirePublishedActive(flow);
    FlowModel model = flowYamlParser.parse(catalogContentResolver.resolveFlowYaml(flow));
    model.setCodingAgent(flow.getCodingAgent());
    RunModelResolution resolution = runModelResolutionService.resolve(
            model, flow.getCodingAgent(), command.selectedModel(), false
    );
    return RunModelPreflightResult.from(resolution);
}
```

Controller records используют точные snake_case поля из spec. Mapper выдаёт
полные `AcpModelInfo` без внутренних process данных.

- [ ] **Шаг 4: написать и прогнать endpoint-тест**

В `RuntimeControllerTest` выполнить authenticated POST и проверить:

```java
mockMvc.perform(post("/api/runs/model-preflight")
        .with(user(adminPrincipal))
        .contentType(MediaType.APPLICATION_JSON)
        .content("""
                {"project_id":"%s","flow_canonical_name":"flow@1.0"}
                """.formatted(projectId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.available_models[0].model_id").value("model-a"))
        .andExpect(jsonPath("$.selected_model").value("model-a"))
        .andExpect(jsonPath("$.unavailable_model_nodes[0].configured_model").value("old-model"));
```

Команда:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunModelPreflightServiceTest" --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"
```

Ожидаемый результат: PASS.

- [ ] **Шаг 5: commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/command/RunModelPreflightCommand.java backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunModelPreflightResult.java backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/RunModelPreflightUseCase.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunModelPreflightService.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunModelPreflightServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java
git commit -m "feat(runtime): add run model preflight"
```

---

### Задача 6: Run Launch — каталог, default select и явное подтверждение

**Файлы:**

- Изменить: `frontend/src/domains/runtime/run-launch/model/types.ts`
- Изменить: `frontend/src/domains/runtime/run-launch/api/runLaunchApi.ts`
- Изменить: `frontend/src/domains/runtime/run-launch/api/index.ts`
- Создать: `frontend/src/domains/runtime/run-launch/hooks/useRunModelPreflight.ts`
- Создать тест: `frontend/src/domains/runtime/run-launch/hooks/useRunModelPreflight.test.tsx`
- Изменить: `frontend/src/domains/runtime/run-launch/hooks/useRunLaunch.ts`
- Изменить: `frontend/src/domains/runtime/run-launch/hooks/useRunLaunchActions.ts`
- Создать тест: `frontend/src/domains/runtime/run-launch/hooks/useRunLaunchActions.test.tsx`
- Создать: `frontend/src/domains/runtime/run-launch/ui/RunModelSection.tsx`
- Создать тест: `frontend/src/domains/runtime/run-launch/ui/RunModelSection.test.tsx`
- Изменить: `frontend/src/domains/runtime/run-launch/ui/RunLaunchPage.tsx`
- Изменить: `frontend/src/styles/styles.css`

**Интерфейсы:**

- `RunModelPreflightResponse` соответствует backend snake_case contract.
- `RunLaunchFormValues.run_model?: string`.
- `createRun` отправляет `run_model` и `confirm_model_replacements`.
- Hook возвращает `data`, `loading`, `error`, `retry`, `ready`.

- [ ] **Шаг 1: написать падающий hook-тест first-model default**

```tsx
it('selects the first agent model after project and flow are ready', async () => {
  vi.mocked(preflightRunModels).mockResolvedValue({
    available_models: [
      { model_id: 'model-a', name: 'Model A', description: 'first' },
      { model_id: 'model-b', name: 'Model B', description: 'second' },
    ],
    selected_model: 'model-a',
    defaulted_node_ids: ['draft'],
    unavailable_model_nodes: [],
  });
  const { result } = renderHook(() => {
    const [form] = Form.useForm();
    const preflight = useRunModelPreflight({
      form,
      projectId: 'project-1',
      flowCanonicalName: 'flow@1.0',
    });
    return { form, preflight };
  });

  await waitFor(() => expect(result.current.preflight.ready).toBe(true));
  expect(result.current.form.getFieldValue('run_model')).toBe('model-a');
});
```

Добавить тесты с тем же harness:

- сохраняет текущую модель, если она есть в новом каталоге;
- сбрасывает на первую, если текущая исчезла;
- abort/stale response от предыдущего flow не перезаписывает новый;
- error делает `ready=false`, retry повторяет запрос.

- [ ] **Шаг 2: подтвердить RED**

```bash
cd frontend && npm test -- --run src/domains/runtime/run-launch/hooks/useRunModelPreflight.test.tsx
```

Ожидаемый результат: module-not-found/compilation failure.

- [ ] **Шаг 3: добавить API types и hook**

Типы:

```ts
export interface RunModelOption {
  model_id: string;
  name: string;
  description?: string | null;
}

export interface UnavailableRunModelNode {
  node_id: string;
  configured_model: string;
  effective_model: string;
}

export interface RunModelPreflightResponse {
  available_models: RunModelOption[];
  selected_model: string;
  defaulted_node_ids: string[];
  unavailable_model_nodes: UnavailableRunModelNode[];
}
```

API:

```ts
export function preflightRunModels(args: {
  projectId: string;
  flowCanonicalName: string;
  selectedModel?: string;
  signal?: AbortSignal;
}): Promise<RunModelPreflightResponse> {
  return apiRequest('/runs/model-preflight', {
    method: 'POST',
    signal: args.signal,
    body: JSON.stringify({
      project_id: args.projectId,
      flow_canonical_name: args.flowCanonicalName,
      selected_model: args.selectedModel,
    }),
  });
}
```

Hook использует `AbortController` на смену project/flow, очищает stale data,
после успеха вызывает `form.setFieldValue('run_model', preservedOrFirst)`.

- [ ] **Шаг 4: написать падающие component/action тесты**

`RunModelSection.test.tsx` проверяет реальный component:

```tsx
it('renders agent models and explains defaulted nodes', () => {
  render(<RunModelSection vm={buildVm({
    modelPreflight: {
      available_models: [{ model_id: 'model-a', name: 'Model A', description: 'first' }],
      selected_model: 'model-a',
      defaulted_node_ids: ['draft'],
      unavailable_model_nodes: [],
    },
    modelPreflightLoading: false,
  })} />);

  expect(screen.getByRole('combobox', { name: /run model/i })).toBeInTheDocument();
  expect(screen.getByText(/1 AI node without a model/i)).toBeInTheDocument();
});
```

`useRunLaunchActions.test.tsx` mockирует только API/network boundary и проверяет
реальный modal flow: cancel не вызывает `createRun`, confirm вызывает один раз с:

```ts
expect(createRun).toHaveBeenCalledWith(expect.objectContaining({
  values: expect.objectContaining({ run_model: 'model-a' }),
  confirmModelReplacements: true,
}));
```

В modal должны присутствовать `review`, `old-model` и актуальная выбранная
`model-a`, а не stale `effective_model` из первого preflight response.

- [ ] **Шаг 5: реализовать UI и submit**

`RunModelSection` отображает:

- loading skeleton/spinner;
- retry `Alert` при error;
- `Form.Item name="run_model"` с обязательным `Select`;
- helper text для `defaulted_node_ids`;
- warning count для `unavailable_model_nodes`.

В `useRunLaunch` вычислить окончательный:

```ts
const canLaunch = form.canLaunch && modelPreflight.ready;
```

и передать его в action hook/UI. Перед create:

```ts
const replacements = modelPreflight.data?.unavailable_model_nodes || [];
const confirmed = replacements.length === 0
  ? true
  : await confirmRunModelReplacements(replacements, values.run_model as string);
if (!confirmed) return;
await createRun({
  values,
  selectedFlowCanonical,
  launchFlow: launchConfig.flow,
  project,
  aliasMapping,
  confirmModelReplacements: replacements.length > 0,
});
```

В API body:

```ts
run_model: values.run_model,
confirm_model_replacements: args.confirmModelReplacements,
```

Вставить `<RunModelSection vm={vm} />` после `FlowSection` и до `ParamsSection`.

- [ ] **Шаг 6: прогнать frontend-тесты и typecheck**

```bash
cd frontend && npm test -- --run src/domains/runtime/run-launch/hooks/useRunModelPreflight.test.tsx src/domains/runtime/run-launch/hooks/useRunLaunchActions.test.tsx src/domains/runtime/run-launch/ui/RunModelSection.test.tsx
cd frontend && npm run typecheck
```

Ожидаемый результат: PASS.

- [ ] **Шаг 7: commit**

```bash
git add frontend/src/domains/runtime/run-launch/model/types.ts frontend/src/domains/runtime/run-launch/api/runLaunchApi.ts frontend/src/domains/runtime/run-launch/api/index.ts frontend/src/domains/runtime/run-launch/hooks/useRunModelPreflight.ts frontend/src/domains/runtime/run-launch/hooks/useRunModelPreflight.test.tsx frontend/src/domains/runtime/run-launch/hooks/useRunLaunch.ts frontend/src/domains/runtime/run-launch/hooks/useRunLaunchActions.ts frontend/src/domains/runtime/run-launch/hooks/useRunLaunchActions.test.tsx frontend/src/domains/runtime/run-launch/ui/RunModelSection.tsx frontend/src/domains/runtime/run-launch/ui/RunModelSection.test.tsx frontend/src/domains/runtime/run-launch/ui/RunLaunchPage.tsx frontend/src/styles/styles.css
git commit -m "ui(run-launch): select and confirm run model"
```

---

### Задача 7: Run Console — предупреждение о заменах и default details

**Файлы:**

- Создать: `frontend/src/domains/runtime/run-console/ui/RunModelResolutionNotice.tsx`
- Создать тест: `frontend/src/domains/runtime/run-console/ui/RunModelResolutionNotice.test.tsx`
- Изменить: `frontend/src/domains/runtime/run-console/ui/RunDetailView.tsx`
- Изменить тест: `frontend/src/domains/runtime/run-console/ui/RunDetailView.test.tsx`
- Изменить: `frontend/src/styles/styles.css`

**Интерфейсы:**

- Component получает `resolution` и optional `launchSource`.
- `resolution=null` возвращает `null`.
- Замены отображаются warning-блоком; defaulted node IDs — нейтральными details.

- [ ] **Шаг 1: написать падающие component-тесты**

```tsx
it('shows configured to effective replacements and implicit confirmation', () => {
  render(<RunModelResolutionNotice
    launchSource="run_console"
    resolution={{
      version: 1,
      selected_model: 'model-a',
      available_models: ['model-a'],
      defaulted_node_ids: ['draft'],
      replacements: [{
        node_id: 'review',
        configured_model: 'old-model',
        effective_model: 'model-a',
      }],
      confirmation: 'implicit',
    }}
  />);

  expect(screen.getByText(/models were replaced/i)).toBeInTheDocument();
  expect(screen.getByText(/review: old-model → model-a/i)).toBeInTheDocument();
  expect(screen.getByText(/implicit/i)).toBeInTheDocument();
  expect(screen.getByText(/draft/i)).toBeInTheDocument();
});

it('renders nothing for a legacy run', () => {
  const { container } = render(<RunModelResolutionNotice resolution={null} />);
  expect(container).toBeEmptyDOMElement();
});
```

- [ ] **Шаг 2: подтвердить RED**

```bash
cd frontend && npm test -- --run src/domains/runtime/run-console/ui/RunModelResolutionNotice.test.tsx
```

Ожидаемый результат: module-not-found failure.

- [ ] **Шаг 3: реализовать notice и подключить к detail**

Использовать Ant `Alert`, `Descriptions`, `Tag` без новых библиотек. Разместить
notice в run side card сразу после panel header и до `runSummaryItems`, чтобы
замены были видны без открытия отдельной вкладки:

```tsx
<RunModelResolutionNotice
  resolution={run.model_resolution || null}
  launchSource={run.launch_source || null}
/>
```

Показывать:

- `Selected model: model-a`;
- каждую замену отдельной строкой;
- `Confirmation: explicit|implicit`;
- `Defaulted nodes: draft, implement` нейтральным текстом.

Если `replacements` пуст, warning Alert не создавать; details defaulted nodes
оставить нейтральным блоком.

- [ ] **Шаг 4: добавить integration assertion в `RunDetailView.test.tsx`**

Расширить полный `buildRunResponse` документированными полями
`launch_source`/`model_resolution`, затем отдельным тестом вернуть replacement и
проверить реальный текст notice. Не утверждать наличие mock-компонента.

- [ ] **Шаг 5: прогнать тесты и typecheck**

```bash
cd frontend && npm test -- --run src/domains/runtime/run-console/ui/RunModelResolutionNotice.test.tsx src/domains/runtime/run-console/ui/RunDetailView.test.tsx
cd frontend && npm run typecheck
```

Ожидаемый результат: PASS.

- [ ] **Шаг 6: commit**

```bash
git add frontend/src/domains/runtime/run-console/ui/RunModelResolutionNotice.tsx frontend/src/domains/runtime/run-console/ui/RunModelResolutionNotice.test.tsx frontend/src/domains/runtime/run-console/ui/RunDetailView.tsx frontend/src/domains/runtime/run-console/ui/RunDetailView.test.tsx frontend/src/styles/styles.css
git commit -m "ui(run-console): show model replacements"
```

---

### Задача 8: Документация и полная проверка

**Файлы:**

- Изменить: `docs/onboarding/developer-onboarding.md`
- Проверить: `docs/superpowers/specs/2026-08-14-run-model-resolution-design.md`
- Проверить: все файлы задач 1–7

- [ ] **Шаг 1: обновить документацию runtime model behavior**

В `developer-onboarding.md` заменить прежнее описание
`fallback_current_model` для недоступной `node.model` на новый порядок:

```markdown
При создании run backend получает `availableModels` через отдельную временную
ACP-сессию. Первая модель становится run default, если клиент не передал
`run_model`. Пустые `node.model` и недоступные явно заданные модели разрешаются
до сохранения `flow_snapshot_json`; runtime node execution больше не должен
сталкиваться с недоступной моделью для новых run. Для legacy snapshots защитный
`fallback_current_model` в `AcpRuntimeAdapter` сохраняется.
```

Добавить описание `model_resolution_json`, preflight endpoint и explicit/implicit
confirmation.

- [ ] **Шаг 2: выполнить focused backend verification**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.RunModelResolutionServiceTest" --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpCodingAgentModelCatalogAdapterTest" --tests "ru.hgd.sdlc.application.execution.service.RunModelPreflightServiceTest" --tests "ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest" --tests "ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest" --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"
```

Ожидаемый результат: BUILD SUCCESSFUL, все выбранные тесты PASS.

- [ ] **Шаг 3: выполнить полный backend suite**

```bash
cd backend && ./gradlew test
```

Ожидаемый результат: BUILD SUCCESSFUL.

- [ ] **Шаг 4: выполнить полный frontend suite**

```bash
cd frontend && npm test -- --run
cd frontend && npm run typecheck
cd frontend && npm run build
```

Ожидаемый результат: тесты PASS, typecheck без ошибок, production build успешен.

- [ ] **Шаг 5: проверить migration и рабочее дерево**

```bash
git diff --check
git status --short
```

Ожидаемый результат: `git diff --check` без вывода; status содержит только файлы
этой функции и заранее существовавшие пользовательские изменения.

- [ ] **Шаг 6: финальный commit документации**

```bash
git add docs/onboarding/developer-onboarding.md
git commit -m "docs(runtime): document run model resolution"
```

- [ ] **Шаг 7: запросить code review перед интеграцией**

Использовать `superpowers:requesting-code-review`, исправить только подтверждённые
замечания через `superpowers:receiving-code-review`, затем повторить команды из
шагов 2–5 и перейти к `superpowers:finishing-a-development-branch`.
