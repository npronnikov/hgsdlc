package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunStateTxServiceBaseHeadShaTest {

    private final ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);

    private RunStateTxService newService() {
        return new RunStateTxService(org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.service.RunCreationGuard.class),
                runRepository,
                Mockito.mock(ExecutionRunScheduleRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class),
                Mockito.mock(ExecutionGateInstanceRepository.class),
                Mockito.mock(ExecutionAuditEventRepository.class),
                Mockito.mock(RunRepositoryRepository.class),
                Mockito.mock(JsonPayloads.class),
                Mockito.mock(ClockPort.class),
                Mockito.mock(AfterCommitHookDispatcher.class),
                Mockito.mock(ru.hgd.sdlc.application.execution.support.GateReviewOutcomeTxService.class),
                Mockito.mock(ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService.class)
        , new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())),
                Mockito.mock(ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService.class),
                Mockito.mock(ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository.class));
    }

    @Test
    void recordsBaseHeadShaWhenAbsent() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        service.recordBaseHeadSha(runId, "  abc123def  ");

        assertEquals("abc123def", run.getBaseHeadSha());
        verify(runRepository, times(1)).save(run);
    }

    @Test
    void doesNotOverwriteExistingBaseHeadSha() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).baseHeadSha("original-sha").build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        service.recordBaseHeadSha(runId, "new-sha");

        assertEquals("original-sha", run.getBaseHeadSha());
        verify(runRepository, never()).save(any());
    }

    @Test
    void ignoresBlankOrNullSha() {
        RunStateTxService service = newService();
        UUID runId = UUID.randomUUID();

        service.recordBaseHeadSha(runId, "   ");
        service.recordBaseHeadSha(runId, null);

        // Blank/null must short-circuit before any repository lookup or write.
        verify(runRepository, never()).findById(eq(runId));
        verify(runRepository, never()).save(any());
    }
}
