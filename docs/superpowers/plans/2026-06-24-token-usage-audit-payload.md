# Token Usage Audit Payload Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make `token_usage_captured` audit events include a compact `usage` object with `input_tokens`, `output_tokens`, and `total_tokens` so runtime audit is readable without opening node logs or inspecting node/run storage.

**Architecture:** Keep full token usage storage unchanged in `node_executions.token_usage_json` and `runs.token_usage_json`. Only the audit payload contract changes: `TokenUsageTxService` will append a compact nested `usage` object while preserving existing metadata fields and event types. The runtime audit REST API and current frontend renderer should continue to work without schema changes because audit payloads are already emitted as generic JSON.

**Tech Stack:** Java 21, Spring Boot, Jackson, JUnit 5, MockMvc

---

## File Map

- Modify: [backend/src/main/java/ru/hgd/sdlc/application/execution/TokenUsageTxService.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/TokenUsageTxService.java)
  Responsibility: append compact `usage` into `token_usage_captured` audit payload.
- Create or modify: [backend/src/main/java/ru/hgd/sdlc/application/execution/CompactTokenUsagePayload.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/CompactTokenUsagePayload.java)
  Responsibility: represent the three-field audit-only usage shape and keep `TokenUsageTxService` small.
- Modify: [backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java)
  Responsibility: prove `token_usage_captured` still appears and now carries compact usage values.
- Modify: [backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java)
  Responsibility: lock the REST audit payload contract for API consumers.
- Optional polish: [frontend/src/components/run/AuditTab.jsx](/Users/nick/IdeaProjects/human-guided-development/frontend/src/components/run/AuditTab.jsx)
  Responsibility: add a tiny summary row for token usage events if the generic nested renderer is not considered readable enough after backend change.

## Contract Target

`token_usage_captured.payload` should match this shape:

```json
{
  "node_execution_id": "…",
  "node_id": "ai-start",
  "coding_agent": "codex",
  "source": "stdout",
  "warnings": [],
  "usage": {
    "input_tokens": 120,
    "output_tokens": 45,
    "total_tokens": 165
  }
}
```

Notes:
- Keep existing `token_usage_unavailable` and `token_usage_capture_failed` event types unchanged unless a failing contract test proves they already rely on removed fields.
- Drop `run_aggregate_known` and `missing_node_executions` from the audit event unless there is a demonstrated consumer. Those values remain available in run-level token usage storage.

### Task 1: Add an audit-only compact usage shape

**Files:**
- Create or modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/CompactTokenUsagePayload.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/TokenUsageTxService.java`

- [ ] **Step 1: Add the compact payload type**

```java
package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.domain.execution.TokenUsage;

public record CompactTokenUsagePayload(
        @JsonProperty("input_tokens") long inputTokens,
        @JsonProperty("output_tokens") long outputTokens,
        @JsonProperty("total_tokens") long totalTokens
) {
    public static CompactTokenUsagePayload from(TokenUsage usage) {
        TokenUsage resolved = usage == null ? TokenUsage.unknown() : usage;
        return new CompactTokenUsagePayload(
                resolved.inputTokens(),
                resolved.outputTokens(),
                resolved.totalTokens()
        );
    }
}
```

- [ ] **Step 2: Use the compact payload only for `token_usage_captured` audit events**

```java
auditTxService.appendAudit(
        runId,
        nodeExecutionId,
        null,
        result.usage().known() ? "token_usage_captured" : "token_usage_unavailable",
        ActorType.SYSTEM,
        "runtime",
        result.usage().known()
                ? jsonPayloads.mapOf(
                        "node_execution_id", nodeExecutionId,
                        "node_id", execution.getNodeId(),
                        "coding_agent", TextUtil.normalize(codingAgent),
                        "source", result.source(),
                        "warnings", result.warnings(),
                        "usage", CompactTokenUsagePayload.from(result.usage())
                )
                : jsonPayloads.mapOf(
                        "node_execution_id", nodeExecutionId,
                        "node_id", execution.getNodeId(),
                        "coding_agent", TextUtil.normalize(codingAgent),
                        "source", result.source(),
                        "warnings", result.warnings()
                )
);
```

- [ ] **Step 3: Compile the backend**

Run: `cd backend && ./gradlew compileJava`
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 4: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/CompactTokenUsagePayload.java backend/src/main/java/ru/hgd/sdlc/application/execution/TokenUsageTxService.java
git commit -m "feat(audit): add compact token usage payload"
```

### Task 2: Lock runtime regression behavior

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java`

- [ ] **Step 1: Strengthen the existing token usage regression test**

Add assertions inside `aiFailureStillCapturesTokenUsageBeforeRunFails()`:

```java
JsonNode capturedPayload = null;
for (JsonNode event : events) {
    if ("token_usage_captured".equals(event.path("event_type").asText())) {
        capturedPayload = event.path("payload");
        break;
    }
}
Assertions.assertNotNull(capturedPayload, "Expected token_usage_captured event before failure handling");
Assertions.assertEquals("ai-start", capturedPayload.path("node_id").asText());
Assertions.assertEquals("codex", capturedPayload.path("coding_agent").asText());
Assertions.assertEquals(165L, capturedPayload.path("usage").path("total_tokens").asLong());
Assertions.assertEquals(123L, capturedPayload.path("usage").path("input_tokens").asLong());
Assertions.assertEquals(42L, capturedPayload.path("usage").path("output_tokens").asLong());
Assertions.assertTrue(capturedPayload.path("warnings").isArray());
```
```

- [ ] **Step 2: Run the focused regression test**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest.aiFailureStillCapturesTokenUsageBeforeRunFails"`
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 3: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java
git commit -m "test(runtime): verify compact token usage audit payload"
```

### Task 3: Lock the REST contract for audit consumers

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`

- [ ] **Step 1: Add or update an audit contract test for `token_usage_captured`**

Use the existing token usage contract flow and assert the REST payload shape:

```java
MvcResult auditResult = mockMvc.perform(get("/api/runs/{runId}/audit", runId)
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andReturn();

JsonNode events = parseJson(readBody(auditResult)).path("data");
JsonNode captured = findEvent(events, "token_usage_captured");
Assertions.assertTrue(captured.path("payload").path("usage").isObject());
Assertions.assertEquals(165L, captured.path("payload").path("usage").path("total_tokens").asLong());
Assertions.assertTrue(captured.path("payload").path("warnings").isArray());
Assertions.assertFalse(captured.path("payload").has("run_aggregate_known"));
Assertions.assertFalse(captured.path("payload").has("missing_node_executions"));
```

- [ ] **Step 2: If the test needs a helper, add a local helper method instead of repeating the loop**

```java
private JsonNode findEvent(JsonNode events, String eventType) {
    for (JsonNode event : events) {
        if (eventType.equals(event.path("event_type").asText())) {
            return event;
        }
    }
    Assertions.fail("Expected event not found: " + eventType);
    return objectMapper.nullNode();
}
```

- [ ] **Step 3: Run the focused API contract test**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeApiContractTest"`
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 4: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java
git commit -m "test(api): lock token usage audit contract"
```

### Task 4: Verify no frontend work is required

**Files:**
- Inspect: `frontend/src/components/run/AuditTab.jsx`

- [ ] **Step 1: Manually verify the generic audit renderer already shows nested `usage` cleanly**

Check that `renderAuditData(...)` renders plain objects as a one-column `Descriptions` block and arrays of warnings as a list.

- [ ] **Step 2: Skip frontend edits unless manual review shows unreadable output**

If readability is acceptable, do not edit frontend code.

- [ ] **Step 3: If polish is needed, add a small special-case card for `token_usage_captured`**

```jsx
if (item.event_type === 'token_usage_captured' && payload.usage) {
  sections.push(
    <Card key="token-usage" size="small" title="Token Usage">
      <Descriptions bordered size="small" column={1}>
        <Descriptions.Item label="Input Tokens">{payload.usage.input_tokens}</Descriptions.Item>
        <Descriptions.Item label="Output Tokens">{payload.usage.output_tokens}</Descriptions.Item>
        <Descriptions.Item label="Total Tokens">{payload.usage.total_tokens}</Descriptions.Item>
      </Descriptions>
    </Card>,
  );
}
```

- [ ] **Step 4: If frontend changed, verify the build**

Run: `cd frontend && npm run build`
Expected: Vite production build succeeds.

### Task 5: Final verification

**Files:**
- Verify modified backend and optional frontend files

- [ ] **Step 1: Run the full backend test suite**

Run: `cd backend && ./gradlew test`
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 2: Summarize the final contract in the PR or handoff**

Document that:
- node/run token usage storage remains full-fidelity
- audit now exposes only compact `usage`
- `token_usage_captured` is the event to use in UI for per-attempt token numbers

- [ ] **Step 3: Final commit if Task 4 changed frontend or verification required follow-up edits**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/TokenUsageTxService.java backend/src/main/java/ru/hgd/sdlc/application/execution/CompactTokenUsagePayload.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java frontend/src/components/run/AuditTab.jsx
git commit -m "feat(audit): expose compact token usage in runtime events"
```
