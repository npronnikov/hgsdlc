package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.rest.runtime.RunOwnerDataController;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;

import java.util.List;
import java.util.UUID;

class RuntimeRestMapperRunScopeChangesTest {

    @Test
    void gateDiffResponseMarksDeletedRunScopePlaceholder() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();

        RunOwnerDataController.GateDiffResponse response = RunOwnerDataController.toGateDiffResponse(new GateDiffResult(
                gateId,
                runId,
                ".hgsdlc/nodes/ai/attempt-1/removed.md",
                "",
                "",
                "",
                false,
                false,
                true
        ));

        Assertions.assertTrue(response.deleted());
        Assertions.assertEquals("", response.originalContent());
        Assertions.assertEquals("", response.modifiedContent());
    }

    @Test
    void gateChangesResponseIncludesRunScopeChanges() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();

        RunOwnerDataController.GateChangesResponse response = RunOwnerDataController.toGateChangesResponse(new GateChangesResult(
                gateId,
                runId,
                "human_approval",
                "awaiting_decision",
                "Ready for review",
                List.of(),
                List.of(new RunScopeChangeEntry("nodes/ai/attempt-1/report.md", "present", 6L, "abc")),
                0,
                0,
                0,
                null,
                null,
                null
        ));

        Assertions.assertEquals(1, response.runScopeChanges().size());
        Assertions.assertEquals("nodes/ai/attempt-1/report.md", response.runScopeChanges().get(0).path());
        Assertions.assertEquals(6L, response.runScopeChanges().get(0).sizeBytes());
    }
}
