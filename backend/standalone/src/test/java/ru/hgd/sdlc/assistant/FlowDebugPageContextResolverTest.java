package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.*;
import ru.hgd.sdlc.application.assistant.service.*;
import ru.hgd.sdlc.application.authz.port.in.AuthorizeUseCase;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationQueryUseCase;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOperation;
import ru.hgd.sdlc.application.execution.port.in.ExecutionDebugContinuationQueryUseCase.Context;
import ru.hgd.sdlc.application.execution.result.DebugContinuationOptionsResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlowDebugPageContextResolverTest {
    private final AuthorizeUseCase authorization = mock(AuthorizeUseCase.class);
    private final FlowQueryUseCase flows = mock(FlowQueryUseCase.class);
    private final ExecutionDebugContinuationQueryUseCase query = mock(ExecutionDebugContinuationQueryUseCase.class);
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final FlowDebugPageContextResolver resolver = new FlowDebugPageContextResolver(
            authorization, flows, query, mapper);
    private final User user = User.builder().id(UUID.randomUUID()).build();
    private final UUID runId = UUID.randomUUID();
    private final UUID attemptId = UUID.randomUUID();
    private RunEntity run;
    private FlowVersion draft;

    @BeforeEach
    void setup() {
        run = RunEntity.builder().id(runId).debugMode(true).status(RunStatus.CANCELLED)
                .flowCanonicalName("flow@1.2").currentNodeId("ai").build();
        draft = FlowVersion.builder().flowId("flow").canonicalName("flow@1.2")
                .version("1.2").status(FlowStatus.DRAFT).flowYaml("instruction: saved").build();
        doCallRealMethod().when(authorization).requireRunViewSnapshot(any(), any());
        when(authorization.requireRunView(runId, user)).thenReturn(run);
        when(flows.getVersion("flow", "1.2")).thenReturn(draft);
        when(flows.getVersions("flow")).thenReturn(List.of(draft));
        when(query.contextForView(runId, "ai", user)).thenReturn(new Context(options(true, null, true, null), null));
    }

    private DebugContinuationOptionsResult options(boolean compatible, String reason, boolean available, String attemptReason) {
        return new DebugContinuationOptionsResult(compatible, reason,
                compatible ? List.of() : List.of("nodes[0].model"), 4L, 8L,
                List.of(new DebugContinuationOptionsResult.Attempt(attemptId, 1, "FAILED", null,
                        "sha", available, attemptReason)));
    }

    private ChatContext context(String yaml, boolean dirty) {
        return new ChatContext("why?", new ChatContext.UiContext(AssistantScreen.FLOW_DEBUG, "/flow-debug", "view", null),
                List.of(new ChatContext.EntityId("RUN", runId.toString()), new ChatContext.EntityId("FLOW", "flow")),
                List.of(new ChatChange(yaml, "ai", List.of(), attemptId.toString(), "flow@1.2", dirty, "edit")));
    }

    private String body(ChatContext context, String source) {
        return resolver.resolve(AssistantScreen.FLOW_DEBUG, context, user).stream()
                .filter(b -> source.equals(b.source())).findFirst().orElseThrow().body();
    }

    @Test
    void cancelledRunCanContinueAndUsesExactDraftInsteadOfLatestVersion() throws Exception {
        var json = mapper.readTree(body(context(null, false), "DEBUG_CONTINUATION"));
        assertTrue(json.path("attempts").get(0).path("available").asBoolean());
        assertEquals(attemptId.toString(), json.path("attempts").get(0).path("nodeExecutionId").asText());
        verify(flows, never()).getLatest(any());
        assertTrue(body(context(null, false), "FLOW_DEBUG_DRAFT").contains("flow@1.2"));
    }

    @Test
    void includesUnsavedYamlWithoutConfusingItWithSavedCompatibility() {
        ChatContext context = context("instruction: changed\napi_key: sk-ant-abcdefghijklmnopqrst", true);
        assertTrue(body(context, "FLOW_DEBUG").contains("\"draftDirty\":true"));
        assertTrue(body(context, "FLOW_DEBUG_DRAFT").contains("instruction: saved"));
        String unsaved = body(context, "FLOW_DEBUG_UNSAVED");
        assertTrue(unsaved.contains("instruction: changed"));
        assertFalse(unsaved.contains("sk-ant-abcdefghijklmnopqrst"));
        assertTrue(body(context, "DEBUG_CONTINUATION").contains("\"compatible\":true"));
        assertTrue(body(context("", true), "FLOW_DEBUG_UNSAVED").contains("\"currentYaml\":\"\""));
    }

    @Test
    void missingCheckpointAndIncompatibleDraftPreserveServerReasons() {
        when(query.contextForView(runId, "ai", user)).thenReturn(new Context(options(true, null, false, "CHECKPOINT_MISSING"), null));
        assertTrue(body(context(null, false), "DEBUG_CONTINUATION").contains("CHECKPOINT_MISSING"));
        when(query.contextForView(runId, "ai", user)).thenReturn(new Context(options(false, "FLOW_CHANGED_NEW_RUN_REQUIRED", false, "FLOW_CHANGED_NEW_RUN_REQUIRED"), null));
        String json = body(context(null, false), "DEBUG_CONTINUATION");
        assertTrue(json.contains("nodes[0].model"));
        assertTrue(json.contains("FLOW_CHANGED_NEW_RUN_REQUIRED"));
    }

    @Test
    void operationExposesStatusButNeverFrozenPayload() {
        var operation = DebugContinuationOperation.from(DebugContinuationEntity.builder()
                .id(UUID.randomUUID()).status(DebugContinuationStatus.NEEDS_DISPATCH)
                .checkpointNodeExecutionId(attemptId).failureCode("DISPATCH_FAILED")
                .frozenPayloadJson("private-workspace-payload").build());
        when(query.contextForView(runId, "ai", user)).thenReturn(new Context(options(true, null, true, null), operation));
        String json = body(context(null, false), "DEBUG_CONTINUATION");
        assertTrue(json.contains("NEEDS_DISPATCH"));
        assertFalse(json.contains("private-workspace-payload"));
    }

    @Test
    void noRunStillSuppliesDraftAndCapsYaml() {
        draft.setFlowYaml("x".repeat(10_000));
        ChatContext context = new ChatContext("q", null, List.of(new ChatContext.EntityId("FLOW", "flow")));
        String json = body(context, "FLOW_DEBUG_DRAFT");
        assertTrue(json.contains("…[truncated]"));
        assertTrue(json.length() < 9000);
        verifyNoInteractions(query);
    }

    @Test
    void forbiddenRunDoesNotReadDraftCheckpointsOrOperations() {
        when(authorization.requireRunView(runId, user)).thenThrow(new ForbiddenException("denied"));
        assertThrows(ForbiddenException.class, () -> resolver.resolve(AssistantScreen.FLOW_DEBUG, context(null, false), user));
        verifyNoInteractions(flows, query);
    }

    @Test
    void chatChangeWirePreservesDebugFields() throws Exception {
        ChatChange change = mapper.readValue("""
                {"currentYaml":"", "selectedNodeId":"ai", "selectedNodeExecutionId":"attempt",
                 "flowCanonicalName":"flow@1.2", "draftDirty":true, "tab":"edit"}
                """, ChatChange.class);
        assertEquals("attempt", change.selectedNodeExecutionId());
        assertEquals("flow@1.2", change.flowCanonicalName());
        assertEquals(Boolean.TRUE, change.draftDirty());
        assertEquals("", change.currentYaml());
    }
}
