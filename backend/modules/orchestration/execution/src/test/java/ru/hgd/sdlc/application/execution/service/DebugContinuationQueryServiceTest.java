package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowVersionQueries;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.support.DebugContinuationOptionsService;
import ru.hgd.sdlc.application.execution.support.DebugFlowCompatibilityService;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class DebugContinuationQueryServiceTest {
    private final FlowVersionQueries flows = mock(FlowVersionQueries.class);
    private final DebugFlowCompatibilityService compatibility = mock(DebugFlowCompatibilityService.class);
    private final DebugContinuationOptionsService options = mock(DebugContinuationOptionsService.class);
    private final DebugWorkerEpochService workers = mock(DebugWorkerEpochService.class);
    private final RunAccess authorization = mock(RunAccess.class);
    private final DebugContinuationRepository continuations = mock(DebugContinuationRepository.class);
    private final DebugContinuationQueryService service = new DebugContinuationQueryService(
            flows, compatibility, options, workers, authorization, continuations);

    @Test
    void rejectedOwnerRightsPreventAllContextReads() {
        UUID runId = UUID.randomUUID();
        User actor = User.builder().id(UUID.randomUUID()).build();
        when(authorization.requireRunOperate(runId, actor)).thenReturn(RunEntity.builder().id(runId).build());
        doThrow(new ForbiddenException("Catalog permission revoked")).when(authorization).requireCatalogEdit(actor);
        assertThrows(ForbiddenException.class, () -> service.optionsForOperation(runId, "ai", actor));
        verifyNoInteractions(flows, compatibility, options, workers, continuations);

        when(authorization.requireRunView(runId, actor)).thenThrow(new ForbiddenException("Run access denied"));
        assertThrows(ForbiddenException.class, () -> service.contextForView(runId, "ai", actor));
        verifyNoInteractions(flows, compatibility, options, workers, continuations);
    }

    @Test
    void authorizedContextReturnsOnlyTheLatestOperationReceipt() {
        UUID runId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        UUID checkpoint = UUID.randomUUID();
        User actor = User.builder().id(UUID.randomUUID()).build();
        RunEntity run = RunEntity.builder().id(runId).flowCanonicalName("flow@1").resourceVersion(8).build();
        when(authorization.requireRunView(runId, actor)).thenReturn(run);
        when(flows.findFirstByCanonicalName("flow@1")).thenReturn(Optional.empty());
        when(continuations.findLatestByRunId(runId)).thenReturn(Optional.of(DebugContinuationEntity.builder()
                .id(operationId).checkpointNodeExecutionId(checkpoint).status(DebugContinuationStatus.NEEDS_DISPATCH)
                .failureCode("DISPATCH_FAILED").frozenPayloadJson("private payload").build()));

        var context = service.contextForView(runId, null, actor);
        assertThat(context.options().runResourceVersion()).isEqualTo(8);
        assertThat(context.operation().operationId()).isEqualTo(operationId);
        assertThat(context.operation().checkpointNodeExecutionId()).isEqualTo(checkpoint);
        assertThat(context.operation().status()).isEqualTo(DebugContinuationStatus.NEEDS_DISPATCH);
        assertThat(context.operation().error()).isEqualTo("DISPATCH_FAILED");
    }
}
