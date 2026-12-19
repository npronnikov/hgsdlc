package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DebugContinuationSessionTest {
    @Test
    void pendingContinuationOverridesSharedSessionAndResumePreviousSession() {
        AiNodeExecutionService service = new AiNodeExecutionService(null, null, null, null,
                null, null, null, null, null, null, null, null, null,
                null, null, List.of(), null, null, null, null);
        RunEntity shared = RunEntity.builder().id(UUID.randomUUID())
                .aiSessionMode(AiSessionMode.SHARED_RUN_SESSION).runSessionId("old-session")
                .debugNewSessionPending(true).build();
        RunEntity isolated = RunEntity.builder().id(UUID.randomUUID())
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .debugNewSessionPending(true).build();
        NodeModel node = NodeModel.builder().id("A").build();

        var sharedSelection = service.selectAgentSession(shared, node, "codex", null);
        var isolatedSelection = service.selectAgentSession(isolated, node, "codex",
                new AiNodeExecutionService.ReworkContext("resume_previous_session"));

        assertEquals(AcpSessionOperation.NEW_SESSION, sharedSelection.operation());
        assertNull(sharedSelection.sessionId());
        assertEquals(AcpSessionOperation.NEW_SESSION, isolatedSelection.operation());
        assertNull(isolatedSelection.sessionId());
    }
}
