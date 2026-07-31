# План реализации исправлений MCP-секретов и JSON-preview

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Исправить ротацию MCP-секретов, сделать отсутствие snapshot-секрета фатальной ошибкой запуска, исключить коллизии сгенерированных env names и сохранять metadata формы при редактировании JSON-preview.

**Architecture:** Версии секретов остаются append-only до удаления сервера, а новая миграция снимает ошибочную уникальность binding. Runtime заранее разрешает все секреты выбранной MCP-конфигурации и передаёт значения через имена, построенные из UUID секрета; frontend2 обновляет из JSON только конфигурационную часть формы.

**Tech Stack:** Java 21, Spring Boot 3, JPA, Liquibase, H2/PostgreSQL, JUnit 5, Mockito, React 18, TypeScript, Ant Design Form, Vitest, Testing Library.

## Global Constraints

- Удаление MCP-сервера остаётся разрушительным и каскадно удаляет его секреты.
- Retry/resume с удалённым секретом должен завершаться ошибкой до записи MCP config и запуска агента.
- Раскрытые значения секретов нельзя записывать в settings, snapshots, файлы конфигурации, логи, audit metadata и сообщения исключений.
- Ротация не изменяет старую строку секрета: новая версия получает новый `secret_id`.
- Сгенерированное runtime env name сохранённого HTTP-секрета имеет вид `MCP_SECRET_<32 uppercase UUID hex characters>`.
- Пользовательские имена переменных дочернего STDIO-процесса не переименовываются.
- `canonical_name` и `description` не входят в редактируемый JSON-preview и должны сохраняться отдельно.
- Не выполнять `git add` или `git commit`, пока пользователь отдельно не разрешит Git-операции; предыдущее разрешение было отклонено.

---

## Карта файлов

- `backend/src/main/resources/db/changelog/089-mcp-secret-history.sql` — снимает уникальность `(server_id, binding_key)`.
- `backend/src/main/resources/db/changelog/db.changelog-master.yaml` — подключает миграцию 089.
- `backend/src/test/java/ru/hgd/sdlc/application/settings/mcp/McpSettingsPersistenceTest.java` — проверяет ротацию на реальной схеме Liquibase/JPA.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpWorkspaceMaterializer.java` — заранее и строго разрешает snapshot-секреты.
- `backend/src/test/java/ru/hgd/sdlc/application/execution/mcp/McpWorkspaceMaterializerTest.java` — покрывает fail-fast и изоляцию credentials.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java` — преобразует ошибку MCP materializer в node failure.
- `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java` — проверяет код ошибки ноды.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpEnvironmentNameUtil.java` — единый UUID-based генератор env names.
- `backend/src/test/java/ru/hgd/sdlc/application/execution/mcp/McpEnvironmentNameUtilTest.java` — проверяет persisted и preview names.
- `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/McpSecretNameExtractor.java` — вычисляет `required_env` тем же генератором.
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/AgentMcpJson.java` — использует UUID-based placeholders в JSON-конфигах.
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/CodexMcpConfigRenderer.java` — использует UUID-based env references в TOML.
- `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/CodexMcpConfigRendererTest.java` — обновляет ожидания TOML.
- `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/QwenMcpConfigRendererTest.java` — обновляет ожидания JSON.
- `frontend2/src/domains/platform/settings/ui/McpServersSection.tsx` — сохраняет metadata при preview→form синхронизации.
- `frontend2/src/domains/platform/settings/ui/McpServersSection.test.tsx` — воспроизводит очистку metadata.

---

### Task 1: Разрешить append-only ротацию в базе данных

**Files:**
- Create: `backend/src/test/java/ru/hgd/sdlc/application/settings/mcp/McpSettingsPersistenceTest.java`
- Create: `backend/src/main/resources/db/changelog/089-mcp-secret-history.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`

**Interfaces:**
- Consumes: `McpSettingsService.create(...)`, `McpSettingsService.update(...)`, `McpServerSecretRepository.findById(...)`.
- Produces: схема, допускающая несколько immutable secret rows с одинаковыми `server_id` и `binding_key`.

- [ ] **Step 1: Написать integration test, воспроизводящий ошибку уникального индекса**

Создать тест:

```java
package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class McpSettingsPersistenceTest {
    @Autowired
    private McpSettingsService service;

    @Autowired
    private McpServerSecretRepository secretRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("DELETE FROM mcp_server_secrets");
        jdbcTemplate.execute("DELETE FROM mcp_server_settings");
    }

    @Test
    void rotatingSecretCreatesNewVersionAndPreservesPreviousVersion() throws Exception {
        McpServerSettingRecord created = service.create(new CreateMcpServerSettingCommand(
                "github",
                "GitHub tools",
                true,
                configWithToken("first-secret")
        ), actor());
        UUID originalSecretId = UUID.fromString(created.config()
                .path("environment").get(0).path("value").path("secret_id").asText());

        McpServerSettingRecord updated = service.update(created.id(), new UpdateMcpServerSettingCommand(
                "github",
                "GitHub tools",
                true,
                configWithToken("second-secret"),
                created.resourceVersion()
        ), actor());
        UUID rotatedSecretId = UUID.fromString(updated.config()
                .path("environment").get(0).path("value").path("secret_id").asText());

        Assertions.assertNotEquals(originalSecretId, rotatedSecretId);
        Assertions.assertEquals("first-secret", secretRepository.findById(originalSecretId).orElseThrow().getSecretValue());
        Assertions.assertEquals("second-secret", secretRepository.findById(rotatedSecretId).orElseThrow().getSecretValue());
        Assertions.assertEquals(2, secretRepository.findByServerId(created.id()).size());
    }

    private com.fasterxml.jackson.databind.JsonNode configWithToken(String value) throws Exception {
        return objectMapper.readTree("""
                {
                  "connection": { "type": "LOCAL_COMMAND", "command": "npx" },
                  "environment": [
                    { "name": "GITHUB_TOKEN", "value": { "kind": "SECRET", "value": "%s" } }
                  ]
                }
                """.formatted(value));
    }

    private User actor() {
        User user = new User();
        user.setUsername("tester");
        return user;
    }
}
```

- [ ] **Step 2: Запустить тест и подтвердить RED**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.mcp.McpSettingsPersistenceTest"
```

Expected: FAIL на втором insert/flush с нарушением `UX_MCP_SERVER_SECRETS_SERVER_BINDING`.

- [ ] **Step 3: Добавить миграцию, снимающую ошибочную уникальность**

Создать `089-mcp-secret-history.sql`:

```sql
--liquibase formatted sql
-- changeset hgd:089-mcp-secret-history

DROP INDEX IF EXISTS ux_mcp_server_secrets_server_binding;
```

В конец `db.changelog-master.yaml` добавить:

```yaml
  - include:
      file: db/changelog/089-mcp-secret-history.sql
```

- [ ] **Step 4: Повторно запустить integration test и подтвердить GREEN**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.mcp.McpSettingsPersistenceTest"
```

Expected: PASS; обе версии доступны по разным `secret_id`.

- [ ] **Step 5: Проверить границы изменения**

Run:

```bash
git diff --check
git diff -- backend/src/main/resources/db/changelog backend/src/test/java/ru/hgd/sdlc/application/settings/mcp/McpSettingsPersistenceTest.java
```

Expected: нет whitespace errors; migration не изменяет FK и `ON DELETE CASCADE`.

---

### Task 2: Останавливать материализацию при недоступном snapshot-секрете

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/mcp/McpWorkspaceMaterializerTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpWorkspaceMaterializer.java`

**Interfaces:**
- Consumes: `McpSecretValueResolver.resolve(UUID)`.
- Produces: `McpWorkspaceMaterializer.materialize(...)`, который либо возвращает полное окружение, либо выбрасывает `ValidationException` до записи файлов.

- [ ] **Step 1: Написать parameterized regression test для missing/malformed/unknown ID**

Добавить imports `ParameterizedTest`, `ValueSource`, `Optional` и тест:

```java
@ParameterizedTest
@ValueSource(strings = {
        "",
        "not-a-uuid",
        "00000000-0000-0000-0000-000000000099"
})
void unavailableSnapshotSecretFailsBeforeConfigIsWritten(String secretId) throws Exception {
    String idField = secretId.isBlank() ? "" : ", \"secret_id\": \"" + secretId + "\"";
    McpRunSnapshot snapshot = new McpRunSnapshot(
            1,
            Instant.parse("2026-07-21T00:00:00Z"),
            Map.of("foo-bar", new McpRunSnapshot.Setting(
                    McpTransport.HTTP,
                    objectMapper.readTree("""
                            {
                              "server_name": "foo-bar",
                              "connection": {
                                "type": "REMOTE_ENDPOINT",
                                "url": "https://mcp.example.com",
                                "auth": {
                                  "type": "BEARER",
                                  "token": { "kind": "SECRET" %s }
                                }
                              }
                            }
                            """.formatted(idField)),
                    List.of()
            )),
            Map.of("ai", new McpRunSnapshot.NodeBinding(List.of("foo-bar"), List.of("foo-bar"), List.of())),
            List.of()
    );
    RunEntity run = RunEntity.builder()
            .mcpSnapshotJson(objectMapper.writeValueAsString(snapshot))
            .build();
    McpWorkspaceMaterializer materializer = new McpWorkspaceMaterializer(
            objectMapper,
            List.of(new QwenMcpConfigRenderer()),
            ignored -> Optional.empty()
    );

    ru.hgd.sdlc.domain.shared.ValidationException ex = Assertions.assertThrows(
            ru.hgd.sdlc.domain.shared.ValidationException.class,
            () -> materializer.materialize(
                    run,
                    FlowModel.builder().codingAgent("qwen").build(),
                    NodeModel.builder().id("ai").type("ai").build(),
                    tempDir,
                    tempDir
            )
    );

    Assertions.assertTrue(ex.getMessage().contains("foo-bar"));
    Assertions.assertTrue(ex.getMessage().contains("auth:bearer"));
    Assertions.assertFalse(Files.exists(tempDir.resolve(".qwen/settings.json")));
}
```

- [ ] **Step 2: Запустить тест и подтвердить RED**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializerTest.unavailableSnapshotSecretFailsBeforeConfigIsWritten"
```

Expected: FAIL, потому что текущий код молча возвращает пустой `Optional` и успевает записать config.

- [ ] **Step 3: Перенести разрешение секретов до рендеринга и сделать его строгим**

В `materialize(...)` вычислить environment до renderer и `writeFiles`:

```java
Map<String, String> environment = resolveEnvironment(snapshot, selectedRefs);
RenderedMcpConfig rendered = renderer.render(new AgentMcpConfigRenderer.RenderRequest(
        codingAgent,
        projectRoot,
        targetRoot,
        snapshot.settings(),
        selectedRefs
));
writeFiles(targetRoot, rendered);
return new RenderedMcpConfig(
        rendered.filesToWrite(),
        rendered.additionalCliArgs(),
        environment,
        fingerprint(rendered),
        rendered.auditMetadata()
);
```

Передавать контекст binding при разрешении:

```java
private void putLocalEnvironmentSecrets(Map<String, String> result, String ref, McpRunSnapshot.Setting setting) {
    var environment = setting.config().get("environment");
    if (environment == null || !environment.isArray()) {
        return;
    }
    environment.forEach(entry -> {
        var value = entry.path("value");
        if (isSecret(value)) {
            String name = entry.path("name").asText();
            result.put(name, resolveSecret(value, ref, "env:" + name));
        }
    });
}

private String resolveSecret(JsonNode value, String ref, String binding) {
    String secretId = value.path("secret_id").asText("");
    UUID parsed;
    try {
        parsed = UUID.fromString(secretId);
    } catch (IllegalArgumentException ex) {
        throw unavailableSecret(ref, binding);
    }
    return secretValueResolver.resolve(parsed)
            .orElseThrow(() -> unavailableSecret(ref, binding));
}

private ValidationException unavailableSecret(String ref, String binding) {
    return new ValidationException(
            "MCP secret is unavailable for server '" + ref + "', binding '" + binding + "'"
    );
}
```

Для HTTP auth использовать binding `auth:bearer`, для заголовка — `header:<name>`. Не включать `secret_id` или значение секрета в сообщение.

- [ ] **Step 4: Запустить весь тест materializer и подтвердить GREEN**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializerTest"
```

Expected: PASS; существующий успешный secret resolution остаётся рабочим.

- [ ] **Step 5: Проверить diff**

Run:

```bash
git diff --check
git diff -- backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpWorkspaceMaterializer.java backend/src/test/java/ru/hgd/sdlc/application/execution/mcp/McpWorkspaceMaterializerTest.java
```

Expected: только fail-fast resolution и regression coverage.

---

### Task 3: Присвоить MCP materialization отдельный код ошибки ноды

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`

**Interfaces:**
- Consumes: `McpWorkspaceMaterializer.materialize(...)`, выбрасывающий `ValidationException`.
- Produces: `RunStepService.NodeFailureException` с `errorCode = MCP_CONFIG_MATERIALIZATION_FAILED`.

- [ ] **Step 1: Написать failing unit test для преобразования ошибки**

Добавить тест по образцу существующих `execute...` tests:

```java
@Test
void executeMapsMcpMaterializationFailureToMcpNodeError() {
    UUID runId = UUID.randomUUID();
    RunEntity run = RunEntity.builder()
            .id(runId)
            .flowSnapshotJson("{\"coding_agent\":\"codex\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
            .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
            .status(RunStatus.RUNNING)
            .build();
    NodeModel node = NodeModel.builder().id("draft").nodeKind("ai").handlers(Map.of()).build();
    NodeExecutionEntity execution = NodeExecutionEntity.builder()
            .id(UUID.randomUUID())
            .runId(runId)
            .nodeId("draft")
            .nodeKind("ai")
            .attemptNo(1)
            .status(NodeExecutionStatus.RUNNING)
            .startedAt(Instant.now())
            .build();

    Mockito.when(instructionTemplateRenderer.hasTemplateSyntax(Mockito.any())).thenReturn(false);
    Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution))
            .thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
    Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
    Mockito.when(nodeExecutionRepository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
            runId, "ai", NodeExecutionStatus.SUCCEEDED)).thenReturn(List.of());
    Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
    Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(Path.of("/tmp/project-root"));
    Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(Path.of("/tmp/run-root"));
    Mockito.when(mcpWorkspaceMaterializer.materialize(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
            .thenThrow(new ru.hgd.sdlc.domain.shared.ValidationException(
                    "MCP secret is unavailable for server 'github', binding 'auth:bearer'"
            ));

    RunStepService.NodeFailureException ex = Assertions.assertThrows(
            RunStepService.NodeFailureException.class,
            () -> service.execute(Mockito.mock(RunStepService.class), run, node, execution)
    );

    Assertions.assertEquals("MCP_CONFIG_MATERIALIZATION_FAILED", ex.getErrorCode());
    Assertions.assertTrue(ex.getMessage().contains("github"));
    Mockito.verify(codingAgentPort, Mockito.never()).materializeWorkspace(Mockito.any());
}
```

- [ ] **Step 2: Запустить тест и подтвердить RED**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest.executeMapsMcpMaterializationFailureToMcpNodeError"
```

Expected: FAIL, потому что наружу выходит исходный `ValidationException`.

- [ ] **Step 3: Добавить узкую границу преобразования ошибки**

Заменить прямой вызов materializer на helper:

```java
RenderedMcpConfig mcpConfig = materializeMcpConfig(run, flowModel, node, projectRoot, workingRoot);
```

Добавить helper рядом с `materializeWorkspaceSettings(...)`:

```java
private RenderedMcpConfig materializeMcpConfig(
        RunEntity run,
        FlowModel flowModel,
        NodeModel node,
        Path projectRoot,
        Path workingRoot
) {
    if (mcpWorkspaceMaterializer == null) {
        return new RenderedMcpConfig(Map.of(), List.of(), Map.of());
    }
    try {
        return mcpWorkspaceMaterializer.materialize(run, flowModel, node, projectRoot, workingRoot);
    } catch (ValidationException ex) {
        throw new RunStepService.NodeFailureException(
                "MCP_CONFIG_MATERIALIZATION_FAILED",
                ex.getMessage(),
                false
        );
    }
}
```

- [ ] **Step 4: Запустить тест класса и подтвердить GREEN**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"
```

Expected: PASS; agent workspace не материализуется после MCP failure.

- [ ] **Step 5: Проверить diff**

Run:

```bash
git diff --check
git diff -- backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java
```

Expected: MCP exception не попадает в `CHECKPOINT_CREATION_FAILED`.

---

### Task 4: Исключить коллизии сгенерированных env names

**Files:**
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/mcp/McpEnvironmentNameUtilTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/mcp/McpWorkspaceMaterializerTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpEnvironmentNameUtil.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpWorkspaceMaterializer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/McpSecretNameExtractor.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/AgentMcpJson.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/CodexMcpConfigRenderer.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/CodexMcpConfigRendererTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/QwenMcpConfigRendererTest.java`

**Interfaces:**
- Produces: `bearerTokenName(JsonNode secret, String serverName)` и `headerSecretName(JsonNode secret, String serverName, String headerName)`.
- Consumes: structured secret node с `secret_id` или preview node без ID.

- [ ] **Step 1: Написать failing tests для persisted и preview identity**

Создать `McpEnvironmentNameUtilTest`:

```java
package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class McpEnvironmentNameUtilTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void persistedSecretNameUsesSecretUuid() throws Exception {
        JsonNode secret = objectMapper.readTree("""
                { "kind": "SECRET", "secret_id": "00000000-0000-0000-0000-000000000001" }
                """);

        Assertions.assertEquals(
                "MCP_SECRET_00000000000000000000000000000001",
                McpEnvironmentNameUtil.bearerTokenName(secret, "foo-bar")
        );
    }

    @Test
    void unsavedPreviewNamesPreserveExactServerIdentity() throws Exception {
        JsonNode secret = objectMapper.readTree("{ \"kind\": \"SECRET\", \"value\": \"not-used-for-name\" }");

        Assertions.assertNotEquals(
                McpEnvironmentNameUtil.bearerTokenName(secret, "foo-bar"),
                McpEnvironmentNameUtil.bearerTokenName(secret, "foo_bar")
        );
    }
}
```

В `McpWorkspaceMaterializerTest` добавить тест с двумя HTTP settings `foo-bar` и `foo_bar`, secret IDs `...0001` и `...0002`, resolver values `first-secret` и `second-secret`. Проверить:

```java
String firstName = "MCP_SECRET_00000000000000000000000000000001";
String secondName = "MCP_SECRET_00000000000000000000000000000002";
Assertions.assertEquals(Map.of(
        firstName, "first-secret",
        secondName, "second-secret"
), rendered.environment());
String settingsJson = Files.readString(tempDir.resolve(".qwen/settings.json"));
Assertions.assertTrue(settingsJson.contains("${" + firstName + "}"));
Assertions.assertTrue(settingsJson.contains("${" + secondName + "}"));
```

- [ ] **Step 2: Запустить tests и подтвердить RED**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.mcp.McpEnvironmentNameUtilTest" --tests "ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializerTest"
```

Expected: FAIL/compile failure из-за нового API; текущая реализация также сводит два server names к одному ключу.

- [ ] **Step 3: Реализовать единый UUID-based генератор**

Заменить API `McpEnvironmentNameUtil`:

```java
public static String bearerTokenName(JsonNode secret, String serverName) {
    return secretName(secret, "bearer\0" + exact(serverName));
}

public static String headerSecretName(JsonNode secret, String serverName, String headerName) {
    return secretName(secret, "header\0" + exact(serverName) + "\0" + exact(headerName));
}

private static String secretName(JsonNode secret, String previewScope) {
    String secretId = secret == null ? "" : secret.path("secret_id").asText("");
    try {
        UUID uuid = UUID.fromString(secretId);
        return "MCP_SECRET_" + uuid.toString().replace("-", "").toUpperCase(Locale.ROOT);
    } catch (IllegalArgumentException ex) {
        return "MCP_PREVIEW_" + sha256(previewScope);
    }
}

private static String sha256(String value) {
    try {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().withUpperCase().formatHex(digest);
    } catch (NoSuchAlgorithmException ex) {
        throw new IllegalStateException("SHA-256 is unavailable", ex);
    }
}

private static String exact(String value) {
    return value == null ? "" : value;
}
```

Добавить imports `JsonNode`, `StandardCharsets`, `MessageDigest`, `NoSuchAlgorithmException`, `HexFormat`, `Locale`, `UUID`.

- [ ] **Step 4: Перевести всех consumers на новый API**

Использовать сам secret node в каждом месте:

```java
McpEnvironmentNameUtil.bearerTokenName(auth.path("token"), config.path("server_name").asText())
McpEnvironmentNameUtil.headerSecretName(value, config.path("server_name").asText(), headerName)
```

В `McpWorkspaceMaterializer` передавать `auth.path("token")` или header `value`; в `McpSecretNameExtractor` передавать те же nodes. Renderer и materializer обязаны вычислять одинаковое имя.

- [ ] **Step 5: Обновить renderer expectations**

В `CodexMcpConfigRendererTest` ожидать:

```java
Assertions.assertTrue(toml.contains("bearer_token_env_var = \"MCP_SECRET_00000000000000000000000000000001\""));
Assertions.assertTrue(toml.contains("env_http_headers = { \"X-Api-Key\" = \"MCP_SECRET_00000000000000000000000000000002\" }"));
```

В `QwenMcpConfigRendererTest` ожидать:

```java
Assertions.assertTrue(json.contains("\"Authorization\":\"Bearer ${MCP_SECRET_00000000000000000000000000000001}\""));
Assertions.assertTrue(json.contains("\"X-Api-Key\":\"${MCP_SECRET_00000000000000000000000000000002}\""));
```

- [ ] **Step 6: Запустить весь MCP backend slice и подтвердить GREEN**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.mcp.*" --tests "ru.hgd.sdlc.application.settings.mcp.*" --tests "ru.hgd.sdlc.adapters.plugin.agent.mcp.*"
```

Expected: PASS; в output и exception messages отсутствуют раскрытые значения секретов.

- [ ] **Step 7: Проверить diff**

Run:

```bash
git diff --check
git diff -- backend/src/main/java/ru/hgd/sdlc/application/execution/mcp backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/McpSecretNameExtractor.java backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/mcp backend/src/test/java/ru/hgd/sdlc/application/execution/mcp backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/mcp
```

Expected: все HTTP secret env names вычисляются централизованно из secret node.

---

### Task 5: Сохранить canonical name и description при редактировании JSON-preview

**Files:**
- Modify: `frontend2/src/domains/platform/settings/ui/McpServersSection.test.tsx`
- Modify: `frontend2/src/domains/platform/settings/ui/McpServersSection.tsx`

**Interfaces:**
- Consumes: `mcpConfigToFormValues({ config: parsed })`.
- Produces: preview→form sync, изменяющий config fields и сохраняющий `canonical_name`/`description`.

- [ ] **Step 1: Написать UI regression test**

Добавить после существующего test `updates constructor fields when generated JSON preview is edited`:

```tsx
it('preserves server name and description when generated JSON preview is edited', async () => {
  const user = userEvent.setup();
  render(<McpServersSection readOnly={false} />);

  await screen.findByText('github');
  await user.click(screen.getByRole('button', { name: 'Edit' }));
  const preview = await screen.findByLabelText('Generated JSON preview');

  fireEvent.change(preview, { target: { value: JSON.stringify({
    connection: {
      type: 'LOCAL_COMMAND',
      command: 'uvx',
    },
  }) } });

  expect(screen.getByLabelText('Server name')).toHaveValue('github');
  expect(screen.getByLabelText('Description')).toHaveValue('Repository context');
  expect(screen.getByLabelText('Command')).toHaveValue('uvx');
});
```

- [ ] **Step 2: Запустить test и подтвердить RED**

Run:

```bash
cd frontend2 && npm test -- src/domains/platform/settings/ui/McpServersSection.test.tsx
```

Expected: FAIL; `Server name` и `Description` становятся пустыми.

- [ ] **Step 3: Сохранить metadata перед преобразованием config**

Изменить `handlePreviewChange`:

```tsx
const handlePreviewChange = (text: string): void => {
  setJsonPreview(text);
  try {
    const parsed = JSON.parse(text);
    const metadata = form.getFieldsValue(['canonical_name', 'description']);
    applyingJsonPreviewRef.current = true;
    form.setFieldsValue({
      ...mcpConfigToFormValues({ config: parsed }),
      canonical_name: metadata.canonical_name || '',
      description: metadata.description || '',
    });
    applyingJsonPreviewRef.current = false;
    setJsonPreviewError(null);
  } catch {
    applyingJsonPreviewRef.current = false;
    setJsonPreviewError('Preview must be valid JSON to update the form.');
  }
};
```

- [ ] **Step 4: Запустить component и builder tests и подтвердить GREEN**

Run:

```bash
cd frontend2 && npm test -- src/domains/platform/settings/ui/McpServersSection.test.tsx src/domains/platform/settings/lib/mcpConfigBuilder.test.ts
```

Expected: PASS; config fields синхронизируются, metadata сохраняются.

- [ ] **Step 5: Проверить diff**

Run:

```bash
git diff --check
git diff -- frontend2/src/domains/platform/settings/ui/McpServersSection.tsx frontend2/src/domains/platform/settings/ui/McpServersSection.test.tsx
```

Expected: изменение ограничено preview→form synchronization.

---

### Task 6: Полная регрессионная верификация

**Files:**
- Verify: все изменённые backend/frontend2 файлы.
- Verify: `docs/superpowers/specs/2026-07-31-mcp-secret-lifecycle-and-preview-fixes-design.md`.
- Verify: `docs/superpowers/plans/2026-07-31-mcp-secret-lifecycle-and-preview-fixes.md`.

**Interfaces:**
- Consumes: deliverables Tasks 1–5.
- Produces: свежие доказательства прохождения tests, typecheck, lint и builds.

- [ ] **Step 1: Запустить focused backend regressions**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.mcp.McpSettingsPersistenceTest" --tests "ru.hgd.sdlc.application.execution.mcp.*" --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest" --tests "ru.hgd.sdlc.adapters.plugin.agent.mcp.*"
```

Expected: PASS, 0 failed tests.

- [ ] **Step 2: Запустить полный backend suite**

Run:

```bash
cd backend && ./gradlew test
```

Expected: `BUILD SUCCESSFUL`, 0 failed tests.

- [ ] **Step 3: Запустить полный frontend2 test suite**

Run:

```bash
cd frontend2 && npm test
```

Expected: все Vitest suites PASS.

- [ ] **Step 4: Проверить frontend2 types и lint**

Run:

```bash
cd frontend2 && npm run typecheck
cd frontend2 && npm run lint
```

Expected: обе команды завершаются с exit code 0 без errors.

- [ ] **Step 5: Собрать frontend2 production bundle**

Run:

```bash
cd frontend2 && npm run build
```

Expected: Vite build завершается с exit code 0.

- [ ] **Step 6: Выполнить итоговую проверку diff и требований**

Run:

```bash
git diff --check
git status --short
```

Проверить по спецификации:

```text
[ ] rotation создаёт новый ID и сохраняет старую версию до удаления сервера
[ ] delete остаётся cascade
[ ] missing secret даёт MCP_CONFIG_MATERIALIZATION_FAILED до запуска агента
[ ] foo-bar и foo_bar не разделяют process env credential
[ ] JSON-preview сохраняет canonical_name и description
[ ] secret values отсутствуют в snapshots/files/logs/errors
```

Expected: все пункты подтверждены тестами и review diff; изменения остаются незакоммиченными до отдельного разрешения пользователя.
