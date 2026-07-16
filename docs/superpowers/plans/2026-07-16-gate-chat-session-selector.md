# Gate Chat Session Selector Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a human gate chat ask a selected successful upstream AI execution session, while defaulting to the latest successful AI session exactly as today.

**Architecture:** Extend the existing gate chat model-state endpoint to also return selectable successful AI execution sessions. Keep current behavior as the fallback by resolving the latest successful upstream AI session when no `session_id` is provided. The frontend stores a selected gate-chat session id, renders a session dropdown and model dropdown in one row, reloads model state when the selected session changes, and sends `session_id` with ask requests.

**Tech Stack:** Spring Boot Java 21, JUnit 5, Mockito, React, Vite, Ant Design, Vitest.

---

## File Structure

- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChatModelStateResult.java`
  - Add selected/current session id and available session DTOs to the application result.
- Create `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChatSessionInfoResult.java`
  - Small result record for one selectable AI execution session.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionStartUseCase.java`
  - Add overloads/parameters for optional selected gate-chat `sessionId`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
  - Pass optional selected session id through to `GateAskService`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateAskService.java`
  - Build selectable session list.
  - Resolve default session as the current latest successful AI execution.
  - Validate explicit selected session id belongs to a successful AI execution in the same run.
  - Use selected session for ask and model loading.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
  - Accept `session_id` in `GateAskRequest`.
  - Accept optional `session_id` query param on `/gates/{gateId}/chat/models`.
  - Add `available_sessions` and `current_session_id` to `GateChatModelsResponse`.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
  - Map application session DTOs to REST response DTOs.
- Modify `backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateAskServiceTest.java`
  - Add focused backend tests for explicit selection, default selection, and invalid session rejection.
- Modify `frontend/src/components/run/gate/useGate.js`
  - Add `chatSession`, `chatSessionOptions`, session-aware model loading, and ask payload `session_id`.
- Modify `frontend/src/components/run/gate/GateChat.jsx`
  - Render session dropdown and model dropdown in one row.
- Modify `frontend/src/components/run/gate/GatePanel.jsx`
  - Pass session props from `useGate` into `GateChat`.
- Modify `frontend/src/components/run/gate/useGate.test.jsx`
  - Add hook tests for loading sessions, default selection, model reload on session change, and ask payload.
- Modify `frontend/src/components/run/HumanGatePanel.actions.test.jsx`
  - Update existing ask-chat characterization expectation to allow the new optional `session_id` behavior where needed.

## API Contract

`GET /gates/{gateId}/chat/models?session_id=<optional-agent-session-id>`

```json
{
  "available_models": [
    { "model_id": "acp-gpt", "name": "ACP GPT", "description": "reported by runtime" }
  ],
  "current_model_id": "acp-gpt",
  "available_sessions": [
    {
      "session_id": "dd88262d-7e6a-43d1-8f48-2ef706c654c4",
      "node_execution_id": "2b6b102c-6ce8-48bc-a3aa-6bb1c3581000",
      "node_id": "ai-review",
      "attempt_no": 1,
      "started_at": "2026-07-16T12:00:00Z",
      "label": "ai-review · attempt 1 · dd88262d"
    }
  ],
  "current_session_id": "dd88262d-7e6a-43d1-8f48-2ef706c654c4"
}
```

`POST /gates/{gateId}/ask`

```json
{
  "question": "а id сессии какой?",
  "model": "acp-gpt",
  "session_id": "dd88262d-7e6a-43d1-8f48-2ef706c654c4"
}
```

If `session_id` is omitted or blank, backend uses the current default latest successful AI execution session.

## Task 1: Backend Result Contract

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChatSessionInfoResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChatModelStateResult.java`

- [ ] **Step 1: Create the session info result record**

Create `backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChatSessionInfoResult.java`:

```java
package ru.hgd.sdlc.application.execution.result;

import java.time.Instant;
import java.util.UUID;

public record GateChatSessionInfoResult(
        String sessionId,
        UUID nodeExecutionId,
        String nodeId,
        int attemptNo,
        Instant startedAt,
        String label
) {
}
```

- [ ] **Step 2: Extend model state result**

Replace `GateChatModelStateResult` with:

```java
package ru.hgd.sdlc.application.execution.result;

import java.util.List;

public record GateChatModelStateResult(
        List<GateChatModelInfoResult> availableModels,
        String currentModelId,
        List<GateChatSessionInfoResult> availableSessions,
        String currentSessionId
) {
    public GateChatModelStateResult {
        availableModels = availableModels == null ? List.of() : List.copyOf(availableModels);
        availableSessions = availableSessions == null ? List.of() : List.copyOf(availableSessions);
    }
}
```

- [ ] **Step 3: Update existing constructor call sites to compile minimally**

Search:

```bash
rg -n "new GateChatModelStateResult" backend/src/main/java backend/src/test/java
```

Change existing calls from:

```java
new GateChatModelStateResult(models, currentModel)
```

to:

```java
new GateChatModelStateResult(models, currentModel, List.of(), null)
```

This is temporary compile support; later tasks will fill real sessions in `GateAskService`.

- [ ] **Step 4: Run compile to verify contract edits**

Run:

```bash
cd backend && ./gradlew compileTestJava
```

Expected: compilation succeeds. If it fails, fix only type/signature errors from this task.

## Task 2: Backend Default And Explicit Session Tests

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateAskServiceTest.java`

- [ ] **Step 1: Add failing test for session list and default latest session**

Add this test to `GateAskServiceTest`:

```java
@Test
void getChatModelStateReturnsSuccessfulAiSessionsAndDefaultsToLatest() {
    UUID gateId = UUID.randomUUID();
    UUID runId = UUID.randomUUID();
    UUID gateExecutionId = UUID.randomUUID();
    TestFixture fixture = fixture(gateId, runId, gateExecutionId);

    NodeExecutionEntity firstAi = NodeExecutionEntity.builder()
            .id(UUID.randomUUID())
            .runId(runId)
            .nodeId("ai-propose")
            .nodeKind("ai")
            .attemptNo(1)
            .status(NodeExecutionStatus.SUCCEEDED)
            .agentSessionId("a5f73570-a5a2-4374-97d9-c45c9437f53b")
            .startedAt(Instant.parse("2026-07-16T10:00:00Z"))
            .build();
    NodeExecutionEntity latestAi = NodeExecutionEntity.builder()
            .id(UUID.randomUUID())
            .runId(runId)
            .nodeId("ai-review")
            .nodeKind("ai")
            .attemptNo(2)
            .status(NodeExecutionStatus.SUCCEEDED)
            .agentSessionId("dd88262d-7e6a-43d1-8f48-2ef706c654c4")
            .startedAt(Instant.parse("2026-07-16T10:05:00Z"))
            .build();
    NodeExecutionEntity failedAi = NodeExecutionEntity.builder()
            .id(UUID.randomUUID())
            .runId(runId)
            .nodeId("ai-failed")
            .nodeKind("ai")
            .attemptNo(1)
            .status(NodeExecutionStatus.FAILED)
            .agentSessionId("failed-session")
            .startedAt(Instant.parse("2026-07-16T10:10:00Z"))
            .build();

    Mockito.when(fixture.nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
            .thenReturn(List.of(firstAi, latestAi, failedAi, fixture.gateExecution()));
    Mockito.when(fixture.acpRuntimePort.loadSessionModels(Mockito.any())).thenReturn(new AcpSessionModels(
            List.of(new AcpModelInfo("acp-gpt", "ACP GPT", "reported by runtime")),
            "acp-gpt"
    ));

    GateChatModelStateResult result = fixture.service().getChatModelState(gateId, null);

    Assertions.assertEquals("dd88262d-7e6a-43d1-8f48-2ef706c654c4", result.currentSessionId());
    Assertions.assertEquals(2, result.availableSessions().size());
    Assertions.assertEquals("ai-propose", result.availableSessions().get(0).nodeId());
    Assertions.assertEquals(1, result.availableSessions().get(0).attemptNo());
    Assertions.assertEquals("ai-review", result.availableSessions().get(1).nodeId());
    Assertions.assertEquals(2, result.availableSessions().get(1).attemptNo());
    Assertions.assertTrue(result.availableSessions().get(1).label().contains("ai-review"));
    Assertions.assertTrue(result.availableSessions().get(1).label().contains("attempt 2"));

    ArgumentCaptor<AcpRuntimePort.SessionModelsRequest> requestCaptor =
            ArgumentCaptor.forClass(AcpRuntimePort.SessionModelsRequest.class);
    Mockito.verify(fixture.acpRuntimePort).loadSessionModels(requestCaptor.capture());
    Assertions.assertEquals("dd88262d-7e6a-43d1-8f48-2ef706c654c4", requestCaptor.getValue().sessionId());
}
```

This test needs a local `TestFixture` helper. Add it in the same test class in Step 2.

- [ ] **Step 2: Add the test fixture helper**

At the bottom of `GateAskServiceTest`, before the closing class brace, add:

```java
private TestFixture fixture(UUID gateId, UUID runId, UUID gateExecutionId) {
    ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
    ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
    ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    ExecutionGateChatMessageRepository chatRepository = Mockito.mock(ExecutionGateChatMessageRepository.class);
    AcpRuntimePort acpRuntimePort = Mockito.mock(AcpRuntimePort.class);
    WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
    SettingsService settingsService = Mockito.mock(SettingsService.class);
    RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
    GateAskService service = new GateAskService(
            gateRepository,
            nodeExecutionRepository,
            runRepository,
            chatRepository,
            acpRuntimePort,
            workspacePort,
            settingsService,
            new ObjectMapper(),
            runWorkspacePaths,
            new ByteArrayResource("Instruction: {NODE_INSTRUCTION}\nQuestion: {QUESTION}".getBytes()),
            new ByteArrayResource("Вопрос: {QUESTION}".getBytes())
    );
    GateInstanceEntity gate = GateInstanceEntity.builder()
            .id(gateId)
            .runId(runId)
            .nodeExecutionId(gateExecutionId)
            .build();
    NodeExecutionEntity gateExecution = NodeExecutionEntity.builder()
            .id(gateExecutionId)
            .runId(runId)
            .nodeId("review")
            .nodeKind("human_approval")
            .attemptNo(1)
            .status(NodeExecutionStatus.SUCCEEDED)
            .startedAt(Instant.parse("2026-07-16T10:06:00Z"))
            .build();
    RunEntity run = RunEntity.builder()
            .id(runId)
            .flowSnapshotJson("""
                    {"coding_agent":"codex","nodes":[{"id":"review","node_kind":"human_approval","instruction":"Review it"}]}
                    """)
            .workspaceRoot("/tmp/run-" + runId)
            .build();
    Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
    Mockito.when(nodeExecutionRepository.findById(gateExecutionId)).thenReturn(Optional.of(gateExecution));
    Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
    Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run-" + runId));
    Mockito.when(settingsService.getPromptLanguage()).thenReturn("en");
    return new TestFixture(
            service,
            gateExecution,
            nodeExecutionRepository,
            chatRepository,
            acpRuntimePort
    );
}

private record TestFixture(
        GateAskService service,
        NodeExecutionEntity gateExecution,
        ExecutionNodeExecutionRepository nodeExecutionRepository,
        ExecutionGateChatMessageRepository chatRepository,
        AcpRuntimePort acpRuntimePort
) {
}
```

- [ ] **Step 3: Add failing test for explicit selected session in ask**

Add this test:

```java
@Test
void askUsesExplicitSuccessfulAiSessionWhenProvided() {
    UUID gateId = UUID.randomUUID();
    UUID runId = UUID.randomUUID();
    UUID gateExecutionId = UUID.randomUUID();
    TestFixture fixture = fixture(gateId, runId, gateExecutionId);

    NodeExecutionEntity firstAi = NodeExecutionEntity.builder()
            .id(UUID.randomUUID())
            .runId(runId)
            .nodeId("ai-propose")
            .nodeKind("ai")
            .attemptNo(1)
            .status(NodeExecutionStatus.SUCCEEDED)
            .agentSessionId("a5f73570-a5a2-4374-97d9-c45c9437f53b")
            .startedAt(Instant.parse("2026-07-16T10:00:00Z"))
            .build();
    NodeExecutionEntity latestAi = NodeExecutionEntity.builder()
            .id(UUID.randomUUID())
            .runId(runId)
            .nodeId("ai-review")
            .nodeKind("ai")
            .attemptNo(1)
            .status(NodeExecutionStatus.SUCCEEDED)
            .agentSessionId("dd88262d-7e6a-43d1-8f48-2ef706c654c4")
            .startedAt(Instant.parse("2026-07-16T10:05:00Z"))
            .build();

    Mockito.when(fixture.nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
            .thenReturn(List.of(firstAi, latestAi, fixture.gateExecution()));
    Mockito.when(fixture.chatRepository.findByGateIdOrderByCreatedAtAsc(gateId)).thenReturn(List.of());
    Mockito.when(fixture.acpRuntimePort.executeAskTurn(Mockito.any(), Mockito.any())).thenAnswer(invocation -> {
        ru.hgd.sdlc.application.execution.acp.AcpTurnListener listener = invocation.getArgument(1);
        listener.onMessage("answer from selected session");
        return new AcpTurnResult(
                "a5f73570-a5a2-4374-97d9-c45c9437f53b",
                new AcpModelSelection("o4-mini", "o4-mini", "requested"),
                "end_turn",
                "answer from selected session"
        );
    });

    GateAskResult result = fixture.service().ask(
            gateId,
            "Which session?",
            null,
            "o4-mini",
            "a5f73570-a5a2-4374-97d9-c45c9437f53b"
    );

    Assertions.assertEquals("answer from selected session", result.answer());
    ArgumentCaptor<AcpRuntimePort.AskTurnRequest> requestCaptor =
            ArgumentCaptor.forClass(AcpRuntimePort.AskTurnRequest.class);
    Mockito.verify(fixture.acpRuntimePort).executeAskTurn(requestCaptor.capture(), Mockito.any());
    Assertions.assertEquals("a5f73570-a5a2-4374-97d9-c45c9437f53b", requestCaptor.getValue().sessionId());
}
```

- [ ] **Step 4: Add failing test for invalid explicit session rejection**

Add this test:

```java
@Test
void askRejectsExplicitSessionOutsideSuccessfulAiExecutions() {
    UUID gateId = UUID.randomUUID();
    UUID runId = UUID.randomUUID();
    UUID gateExecutionId = UUID.randomUUID();
    TestFixture fixture = fixture(gateId, runId, gateExecutionId);

    NodeExecutionEntity validAi = NodeExecutionEntity.builder()
            .id(UUID.randomUUID())
            .runId(runId)
            .nodeId("ai-propose")
            .nodeKind("ai")
            .attemptNo(1)
            .status(NodeExecutionStatus.SUCCEEDED)
            .agentSessionId("valid-session")
            .startedAt(Instant.parse("2026-07-16T10:00:00Z"))
            .build();

    Mockito.when(fixture.nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
            .thenReturn(List.of(validAi, fixture.gateExecution()));

    UnprocessableEntityException ex = Assertions.assertThrows(
            UnprocessableEntityException.class,
            () -> fixture.service().ask(gateId, "Question", null, null, "foreign-session")
    );

    Assertions.assertTrue(ex.getMessage().contains("Gate ask session is not available for this gate"));
    Mockito.verify(fixture.acpRuntimePort, Mockito.never()).executeAskTurn(Mockito.any(), Mockito.any());
}
```

Add import if missing:

```java
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
```

- [ ] **Step 5: Run tests to verify RED**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.GateAskServiceTest"
```

Expected: tests fail to compile because `GateAskService.getChatModelState(UUID, String)` and `GateAskService.ask(UUID, String, String, String, String)` do not exist yet.

## Task 3: Backend Session Resolution Implementation

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateAskService.java`

- [ ] **Step 1: Add overloads for selected session**

Replace public ask/model methods with overload-compatible methods:

```java
public GateAskResult ask(UUID gateId, String question, String selectedDiff) {
    return ask(gateId, question, selectedDiff, null, null);
}

public GateAskResult ask(UUID gateId, String question, String selectedDiff, String model) {
    return ask(gateId, question, selectedDiff, model, null);
}

public GateAskResult ask(UUID gateId, String question, String selectedDiff, String model, String sessionId) {
    return executeAsk(gateId, question, selectedDiff, model, sessionId, event -> {
    }, true);
}

public void streamAsk(
        UUID gateId,
        String question,
        String selectedDiff,
        String model,
        Consumer<GateAskStreamEvent> eventConsumer
) {
    streamAsk(gateId, question, selectedDiff, model, null, eventConsumer);
}

public void streamAsk(
        UUID gateId,
        String question,
        String selectedDiff,
        String model,
        String sessionId,
        Consumer<GateAskStreamEvent> eventConsumer
) {
    executeAsk(gateId, question, selectedDiff, model, sessionId, eventConsumer, false);
}
```

Update `executeAsk` signature:

```java
private GateAskResult executeAsk(
        UUID gateId,
        String question,
        String selectedDiff,
        String model,
        String selectedSessionId,
        Consumer<GateAskStreamEvent> eventConsumer,
        boolean throwOnError
)
```

Inside it, replace:

```java
AskSessionContext context = resolveAskSessionContext(gateId);
```

with:

```java
AskSessionContext context = resolveAskSessionContext(gateId, selectedSessionId);
```

- [ ] **Step 2: Add session list and selected-session validation helpers**

Add imports:

```java
import ru.hgd.sdlc.application.execution.result.GateChatSessionInfoResult;
```

Add methods:

```java
private List<NodeExecutionEntity> findAvailableAiSessionExecutions(RunEntity run) {
    return nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId()).stream()
            .filter(execution -> NodeExecutionStatus.SUCCEEDED == execution.getStatus())
            .filter(execution -> NodeKind.AI.equals(execution.getNodeKind()))
            .filter(execution -> TextUtil.trimToNull(execution.getAgentSessionId()) != null)
            .toList();
}

private List<GateChatSessionInfoResult> toSessionInfo(List<NodeExecutionEntity> executions) {
    return executions.stream()
            .map(execution -> {
                String sessionId = TextUtil.trimToNull(execution.getAgentSessionId());
                String shortSessionId = sessionId == null || sessionId.length() <= 8
                        ? sessionId
                        : sessionId.substring(0, 8);
                String label = execution.getNodeId()
                        + " · attempt " + execution.getAttemptNo()
                        + (shortSessionId == null ? "" : " · " + shortSessionId);
                return new GateChatSessionInfoResult(
                        sessionId,
                        execution.getId(),
                        execution.getNodeId(),
                        execution.getAttemptNo(),
                        execution.getStartedAt(),
                        label
                );
            })
            .toList();
}

private NodeExecutionEntity selectAvailableAiSessionExecution(
        List<NodeExecutionEntity> availableExecutions,
        String selectedSessionId
) {
    String requested = TextUtil.trimToNull(selectedSessionId);
    if (requested == null) {
        return availableExecutions.stream()
                .reduce((ignored, latest) -> latest)
                .orElseThrow(() -> new UnprocessableEntityException("Gate ask requires an upstream agent session"));
    }
    return availableExecutions.stream()
            .filter(execution -> requested.equals(TextUtil.trimToNull(execution.getAgentSessionId())))
            .findFirst()
            .orElseThrow(() -> new UnprocessableEntityException("Gate ask session is not available for this gate"));
}
```

- [ ] **Step 3: Replace upstream session resolution**

Replace `resolveUpstreamAgentExecution` and `resolveAskSessionContext` with:

```java
private NodeExecutionEntity resolveUpstreamAgentExecution(
        RunEntity run,
        NodeExecutionEntity gateExecution,
        String selectedSessionId
) {
    String requested = TextUtil.trimToNull(selectedSessionId);
    if (requested == null && TextUtil.trimToNull(gateExecution.getAgentSessionId()) != null) {
        return gateExecution;
    }
    return selectAvailableAiSessionExecution(findAvailableAiSessionExecutions(run), selectedSessionId);
}

private AskSessionContext resolveAskSessionContext(UUID gateId, String selectedSessionId) {
    GateInstanceEntity gate = gateInstanceRepository.findById(gateId)
            .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));

    NodeExecutionEntity gateExecution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
            .orElseThrow(() -> new NotFoundException("NodeExecution not found: " + gate.getNodeExecutionId()));

    RunEntity run = runRepository.findById(gate.getRunId())
            .orElseThrow(() -> new NotFoundException("Run not found: " + gate.getRunId()));

    NodeExecutionEntity upstreamExecution = resolveUpstreamAgentExecution(run, gateExecution, selectedSessionId);
    String sessionId = TextUtil.trimToNull(upstreamExecution.getAgentSessionId());
    if (sessionId == null) {
        throw new UnprocessableEntityException("Gate ask requires an upstream agent session");
    }
    return new AskSessionContext(gateExecution, run, sessionId);
}
```

- [ ] **Step 4: Make model state session-aware**

Replace `getChatModelState(UUID gateId)` with:

```java
public GateChatModelStateResult getChatModelState(UUID gateId) {
    return getChatModelState(gateId, null);
}

public GateChatModelStateResult getChatModelState(UUID gateId, String selectedSessionId) {
    AskSessionContext context = resolveAskSessionContext(gateId, selectedSessionId);
    List<NodeExecutionEntity> availableExecutions = findAvailableAiSessionExecutions(context.run());
    var models = acpRuntimePort.loadSessionModels(new AcpRuntimePort.SessionModelsRequest(
            context.run(),
            gateId,
            resolveCodingAgent(context.run()),
            runWorkspacePaths.resolveRunWorkspaceRoot(context.run()),
            context.sessionId()
    ));
    return new GateChatModelStateResult(
            models.availableModels().stream()
                    .map(model -> new GateChatModelInfoResult(
                            model.modelId(),
                            model.name(),
                            model.description()
                    ))
                    .toList(),
            models.currentModelId(),
            toSessionInfo(availableExecutions),
            context.sessionId()
    );
}
```

- [ ] **Step 5: Run backend tests to verify GREEN**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.GateAskServiceTest"
```

Expected: `GateAskServiceTest` passes.

## Task 4: Backend Use Case And REST Wiring

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionStartUseCase.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`

- [ ] **Step 1: Extend use case interface**

In `ExecutionStartUseCase`, add overloads while keeping old signatures:

```java
GateAskResult askGate(UUID gateId, String question, String selectedDiff, String model, String sessionId);

void streamGateAsk(
        UUID gateId,
        String question,
        String selectedDiff,
        String model,
        String sessionId,
        Consumer<GateAskStreamEvent> eventConsumer
);

GateChatModelStateResult getGateChatModelState(UUID gateId, String sessionId);
```

- [ ] **Step 2: Wire RuntimeCommandService**

Add methods:

```java
public GateAskResult askGate(UUID gateId, String question, String selectedDiff, String model, String sessionId) {
    return gateAskService.ask(gateId, question, selectedDiff, model, sessionId);
}

public void streamGateAsk(
        UUID gateId,
        String question,
        String selectedDiff,
        String model,
        String sessionId,
        Consumer<GateAskStreamEvent> eventConsumer
) {
    gateAskService.streamAsk(gateId, question, selectedDiff, model, sessionId, eventConsumer);
}

public GateChatModelStateResult getGateChatModelState(UUID gateId, String sessionId) {
    return gateAskService.getChatModelState(gateId, sessionId);
}
```

Keep the existing no-session methods as compatibility wrappers.

- [ ] **Step 3: Extend RuntimeController endpoints**

Change model endpoint signature:

```java
public GateChatModelsResponse getGateChatModels(
        @PathVariable UUID gateId,
        @RequestParam(name = "session_id", required = false) String sessionId,
        @AuthenticationPrincipal User user
)
```

Change call:

```java
GateChatModelStateResult result = executionCommandUseCase.getGateChatModelState(gateId, sessionId);
```

Change ask call:

```java
GateAskResult result = executionCommandUseCase.askGate(
        gateId,
        request.question(),
        request.selectedDiff(),
        request.model(),
        request.sessionId()
);
```

Change stream call:

```java
return outputStream -> executionCommandUseCase.streamGateAsk(
        gateId,
        request.question(),
        request.selectedDiff(),
        request.model(),
        request.sessionId(),
        event -> {
            try {
                outputStream.write(objectMapper.writeValueAsBytes(event));
                outputStream.write('\n');
                outputStream.flush();
            } catch (java.io.IOException ex) {
                throw new RuntimeException(ex);
            }
        }
);
```

Extend request record:

```java
public record GateAskRequest(
        @JsonProperty("question") String question,
        @JsonProperty("selected_diff") String selectedDiff,
        @JsonProperty("model") String model,
        @JsonProperty("session_id") String sessionId
) {}
```

Extend response records:

```java
public record GateChatModelsResponse(
        @JsonProperty("available_models") List<ModelResponse> availableModels,
        @JsonProperty("current_model_id") String currentModelId,
        @JsonProperty("available_sessions") List<GateChatSessionResponse> availableSessions,
        @JsonProperty("current_session_id") String currentSessionId
) {}

public record GateChatSessionResponse(
        @JsonProperty("session_id") String sessionId,
        @JsonProperty("node_execution_id") UUID nodeExecutionId,
        @JsonProperty("node_id") String nodeId,
        @JsonProperty("attempt_no") int attemptNo,
        @JsonProperty("started_at") Instant startedAt,
        @JsonProperty("label") String label
) {}
```

- [ ] **Step 4: Extend RuntimeRestMapper**

Change `toGateChatModelsResponse`:

```java
public RuntimeController.GateChatModelsResponse toGateChatModelsResponse(GateChatModelStateResult result) {
    return new RuntimeController.GateChatModelsResponse(
            result.availableModels().stream()
                    .map(this::toModelResponse)
                    .toList(),
            result.currentModelId(),
            result.availableSessions().stream()
                    .map(this::toGateChatSessionResponse)
                    .toList(),
            result.currentSessionId()
    );
}

private RuntimeController.GateChatSessionResponse toGateChatSessionResponse(GateChatSessionInfoResult session) {
    return new RuntimeController.GateChatSessionResponse(
            session.sessionId(),
            session.nodeExecutionId(),
            session.nodeId(),
            session.attemptNo(),
            session.startedAt(),
            session.label()
    );
}
```

Add import:

```java
import ru.hgd.sdlc.application.execution.result.GateChatSessionInfoResult;
```

- [ ] **Step 5: Run backend compile and targeted tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.GateAskServiceTest" --tests "ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapperTest"
```

Expected: tests pass or only existing mapper tests require expectation updates for the new fields.

## Task 5: Frontend Hook Tests

**Files:**
- Modify: `frontend/src/components/run/gate/useGate.test.jsx`

- [ ] **Step 1: Update mock model response with sessions**

In the existing `apiRequest` mock branch for `/gates/gate-1/chat/models`, return:

```js
if (path.startsWith('/gates/gate-1/chat/models')) return {
  current_model_id: 'acp-gpt',
  current_session_id: 'session-latest',
  available_models: [
    { model_id: 'acp-gpt', name: 'ACP GPT' },
    { model_id: 'acp-fast', name: 'ACP Fast' },
  ],
  available_sessions: [
    {
      session_id: 'session-first',
      node_execution_id: 'exec-1',
      node_id: 'ai-propose',
      attempt_no: 1,
      started_at: '2026-07-16T10:00:00Z',
      label: 'ai-propose · attempt 1 · session-',
    },
    {
      session_id: 'session-latest',
      node_execution_id: 'exec-2',
      node_id: 'ai-review',
      attempt_no: 2,
      started_at: '2026-07-16T10:05:00Z',
      label: 'ai-review · attempt 2 · session-',
    },
  ],
};
```

- [ ] **Step 2: Add failing test for loading default session**

Add:

```js
it('openChat загружает доступные agent sessions и выбирает current_session_id', async () => {
  const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1' }));

  await act(async () => {
    await result.current.openChat();
  });

  expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/chat/models');
  expect(result.current.chatSession).toBe('session-latest');
  expect(result.current.chatSessionOptions).toEqual([
    expect.objectContaining({ session_id: 'session-first', node_id: 'ai-propose', attempt_no: 1 }),
    expect.objectContaining({ session_id: 'session-latest', node_id: 'ai-review', attempt_no: 2 }),
  ]);
});
```

- [ ] **Step 3: Add failing test for sending selected session**

Add:

```js
it('sendChatMessage отправляет выбранный session_id вместе с вопросом', async () => {
  const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1' }));

  await act(async () => {
    await result.current.openChat();
  });
  act(() => {
    result.current.setChatSession('session-first');
    result.current.setChatInput('why this node?');
  });
  await act(async () => {
    await result.current.sendChatMessage();
  });

  expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/ask', {
    method: 'POST',
    body: JSON.stringify({
      question: 'why this node?',
      model: 'acp-gpt',
      session_id: 'session-first',
    }),
  });
});
```

- [ ] **Step 4: Add failing test for reloading models when session changes**

Add:

```js
it('changeChatSession перечитывает models для выбранной session', async () => {
  const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1' }));

  await act(async () => {
    await result.current.openChat();
  });
  await act(async () => {
    await result.current.changeChatSession('session-first');
  });

  expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/chat/models?session_id=session-first');
  expect(result.current.chatSession).toBe('session-first');
});
```

- [ ] **Step 5: Run frontend tests to verify RED**

Run:

```bash
cd frontend && npm test -- --run src/components/run/gate/useGate.test.jsx
```

If `npm test` is not configured, run the existing project test command from `package.json`. Expected: tests fail because `chatSession`, `chatSessionOptions`, and `changeChatSession` do not exist yet.

## Task 6: Frontend Hook Implementation

**Files:**
- Modify: `frontend/src/components/run/gate/useGate.js`

- [ ] **Step 1: Add session state**

Near existing chat state:

```js
const [chatSession, setChatSession] = useState('');
const [chatSessionOptions, setChatSessionOptions] = useState([]);
```

- [ ] **Step 2: Extract model/session loading helper**

Add near `openChat`:

```js
const loadChatModels = async (sessionId = '') => {
  const suffix = sessionId ? `?session_id=${encodeURIComponent(sessionId)}` : '';
  const data = await apiRequest(`/gates/${gateId}/chat/models${suffix}`);
  const modelOptions = Array.isArray(data?.available_models) ? data.available_models : [];
  const sessionOptions = Array.isArray(data?.available_sessions) ? data.available_sessions : [];
  const currentModelId = data?.current_model_id || '';
  const currentSessionId = data?.current_session_id || sessionId || '';

  setChatModelOptions(modelOptions);
  setChatSessionOptions(sessionOptions);
  if (currentSessionId) {
    setChatSession(currentSessionId);
  }
  if (currentModelId) {
    setChatModel((prev) => prev || currentModelId);
  }
};
```

- [ ] **Step 3: Use helper in openChat**

Replace the model loading block in `openChat` with:

```js
try {
  await loadChatModels();
} catch {
  setChatModelOptions([]);
  setChatSessionOptions([]);
}
```

- [ ] **Step 4: Add session-change handler**

Add:

```js
const changeChatSession = async (sessionId) => {
  const nextSessionId = sessionId || '';
  setChatSession(nextSessionId);
  setChatModel('');
  if (!gateId || !nextSessionId) {
    return;
  }
  try {
    await loadChatModels(nextSessionId);
  } catch {
    setChatModelOptions([]);
  }
};
```

- [ ] **Step 5: Include selected session in ask payload**

In `sendChatMessage`, change body to:

```js
body: JSON.stringify({
  question,
  ...(chatModel ? { model: chatModel } : {}),
  ...(chatSession ? { session_id: chatSession } : {}),
}),
```

- [ ] **Step 6: Return new state and handlers**

Add to the object returned by `useGate`:

```js
chatSession,
setChatSession,
changeChatSession,
chatSessionOptions,
```

- [ ] **Step 7: Run frontend hook tests**

Run:

```bash
cd frontend && npm test -- --run src/components/run/gate/useGate.test.jsx
```

Expected: `useGate.test.jsx` passes.

## Task 7: Frontend Chat Dropdown Row

**Files:**
- Modify: `frontend/src/components/run/gate/GateChat.jsx`
- Modify: `frontend/src/components/run/gate/GatePanel.jsx`
- Modify: `frontend/src/components/run/HumanGatePanel.actions.test.jsx`

- [ ] **Step 1: Extend GateChat props**

Add props:

```js
session = '',
sessionOptions = [],
onSessionChange,
```

- [ ] **Step 2: Normalize session options**

Add after model option normalization:

```js
const normalizedSessionOptions = (Array.isArray(sessionOptions) ? sessionOptions : [])
  .map((option) => {
    const value = option?.session_id || option?.sessionId || option?.value || '';
    if (!value) {
      return null;
    }
    return {
      value,
      label: option?.label || `${option?.node_id || 'ai'} · attempt ${option?.attempt_no || 1}`,
      title: value,
    };
  })
  .filter(Boolean);
const sessionSelectOptions = session && !normalizedSessionOptions.some((option) => option.value === session)
  ? [{ value: session, label: session, title: session }, ...normalizedSessionOptions]
  : normalizedSessionOptions;
```

- [ ] **Step 3: Render session and model selectors in one row**

Replace the single model `<Select />` block with:

```jsx
<div style={{ display: 'flex', gap: 8, marginBottom: 8 }}>
  <Select
    showSearch
    value={session || undefined}
    onChange={(value) => onSessionChange?.(value || '')}
    placeholder="Session"
    disabled={loading}
    optionFilterProp="label"
    notFoundContent="No upstream AI sessions"
    style={{ flex: 1, minWidth: 0 }}
    options={sessionSelectOptions}
  />
  <Select
    allowClear
    showSearch
    value={model || undefined}
    onChange={(value) => onModelChange?.(value || '')}
    placeholder="Default model"
    disabled={loading}
    optionFilterProp="label"
    notFoundContent="ACP runtime did not report models"
    style={{ flex: 1, minWidth: 0 }}
    options={selectOptions}
  />
</div>
```

- [ ] **Step 4: Pass props from GatePanel**

In `GatePanel.jsx`, add:

```jsx
session={chatSession}
sessionOptions={chatSessionOptions}
onSessionChange={changeChatSession}
```

to `<GateChat />`.

Ensure these names are destructured from `useGate` return at the top of `GatePanel`.

- [ ] **Step 5: Update existing ask characterization test**

In `HumanGatePanel.actions.test.jsx`, update the existing expected ask body from:

```js
expect(state.ask).toEqual({ question: 'why did this change?' });
```

to:

```js
expect(state.ask).toEqual({
  question: 'why did this change?',
  session_id: 'session-latest',
});
```

If the test mock does not return `current_session_id`, add it to the `/gates/gate-1/chat/models` mock response:

```js
current_session_id: 'session-latest',
available_sessions: [
  { session_id: 'session-latest', node_id: 'ai-review', attempt_no: 1, label: 'ai-review · attempt 1 · session-' },
],
```

- [ ] **Step 6: Run focused frontend tests**

Run:

```bash
cd frontend && npm test -- --run src/components/run/gate/useGate.test.jsx src/components/run/HumanGatePanel.actions.test.jsx
```

Expected: tests pass.

## Task 8: Full Verification

**Files:**
- No source edits unless verification reveals defects.

- [ ] **Step 1: Run backend targeted tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.GateAskServiceTest" --tests "ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapperTest"
```

Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 2: Run frontend focused tests**

Run:

```bash
cd frontend && npm test -- --run src/components/run/gate/useGate.test.jsx src/components/run/HumanGatePanel.actions.test.jsx
```

Expected: tests pass.

- [ ] **Step 3: Run frontend build**

Run:

```bash
cd frontend && npm run build
```

Expected: build succeeds with no TypeScript/Vite errors.

- [ ] **Step 4: Run backend compile or full targeted suite**

Run:

```bash
cd backend && ./gradlew test
```

Expected: `BUILD SUCCESSFUL`. If the full suite is too slow for the session, record the targeted backend test evidence and the reason full suite was skipped.

## Task 9: Commit

**Files:**
- All modified files from Tasks 1-8.

- [ ] **Step 1: Inspect diff**

Run:

```bash
git status -sb
git diff -- backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChatModelStateResult.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChatSessionInfoResult.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateAskService.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionStartUseCase.java \
  backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java \
  backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java \
  backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateAskServiceTest.java \
  frontend/src/components/run/gate/useGate.js \
  frontend/src/components/run/gate/GateChat.jsx \
  frontend/src/components/run/gate/GatePanel.jsx \
  frontend/src/components/run/gate/useGate.test.jsx \
  frontend/src/components/run/HumanGatePanel.actions.test.jsx
```

Expected: diff contains only gate-chat session selector changes.

- [ ] **Step 2: Stage intended files only**

Run:

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChatModelStateResult.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/result/GateChatSessionInfoResult.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateAskService.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionStartUseCase.java \
  backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java \
  backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java \
  backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateAskServiceTest.java \
  frontend/src/components/run/gate/useGate.js \
  frontend/src/components/run/gate/GateChat.jsx \
  frontend/src/components/run/gate/GatePanel.jsx \
  frontend/src/components/run/gate/useGate.test.jsx \
  frontend/src/components/run/HumanGatePanel.actions.test.jsx
```

- [ ] **Step 3: Commit**

Run:

```bash
git commit -m "feat(gate-chat): select upstream agent session"
```

Expected: commit succeeds.

## Self-Review Notes

- Spec coverage: the plan covers backend API, selected-session validation, default latest-session behavior, frontend state, one-row session/model dropdowns, and focused verification.
- Placeholder scan: no unresolved placeholder markers remain.
- Type consistency: backend uses `sessionId` in Java records/methods and `session_id` in JSON; frontend uses `chatSession` for selected id and `chatSessionOptions` for choices.
