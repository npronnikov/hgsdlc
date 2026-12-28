package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand.ArtifactContext;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand.SelectionRange;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCommentRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.RunArtifactContext;
import ru.hgd.sdlc.application.execution.service.GateReviewCommentService;
import ru.hgd.sdlc.application.execution.service.GitReviewService;
import ru.hgd.sdlc.application.execution.service.LocalGateReviewCommentContext;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.application.execution.support.GateReviewRequestReceiptService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkerGateContextControllerTest {
    private static final String ARTIFACT = ".hgsdlc/nodes/prepare/attempt-1/answer.txt";
    private static final String CONTENT = "answer\n";

    private final UUID runId = UUID.randomUUID();
    private final UUID gateId = UUID.randomUUID();
    private final User actor = mock(User.class);
    private final Identity identity = new Identity("worker", UUID.randomUUID());
    private final RunEntity run = RunEntity.builder().id(runId).build();
    private final GateInstanceEntity gate = GateInstanceEntity.builder().id(gateId).runId(runId).build();
    private final GateReviewPolicyService policy = mock(GateReviewPolicyService.class);
    private final GitReviewService sources = mock(GitReviewService.class);
    private final GateTxService transactions = mock(GateTxService.class);
    private WorkerGateContextController controller;

    @BeforeEach
    void setUp() {
        when(actor.getId()).thenReturn(UUID.randomUUID());
        var registration = mock(WorkerRegistrationSession.class);
        when(registration.identity()).thenReturn(identity);
        when(registration.canAccessOwnedWorkspace()).thenReturn(true);
        var factory = new StaticListableBeanFactory(Map.of("workerRegistration", registration));
        var queue = mock(RunWorkerQueueRepository.class);
        when(queue.findOwnedRun(identity, runId))
                .thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(null, RunStatus.WAITING_GATE)));
        var gates = mock(ExecutionGateInstanceRepository.class);
        when(gates.findRunIdByGateId(gateId)).thenReturn(Optional.of(runId));
        when(gates.findById(gateId)).thenReturn(Optional.of(gate));
        when(policy.requireMutationAccess(runId, actor)).thenReturn(run);
        var cycleRepository = mock(GateReviewCycleRepository.class);
        when(cycleRepository.findByGateId(gateId)).thenReturn(Optional.empty());
        var snapshots = new GateReviewCommentContextSnapshot(new JsonPayloads(new ObjectMapper().findAndRegisterModules()));
        var local = new LocalGateReviewCommentContext(mock(RunRepositoryWorkspaceService.class),
                mock(RunBranchSyncService.class), sources, transactions, snapshots, Optional.of(registration), queue,
                new ru.hgd.sdlc.application.execution.support.RunWorkflowLockService());
        var comments = new GateReviewCommentService(gates, cycleRepository, mock(GateReviewSlotRepository.class),
                mock(GateReviewCommentRepository.class), policy, mock(GateReviewRequestReceiptService.class),
                Optional.of(local), snapshots);
        var context = new RunArtifactContext(ARTIFACT, ChecksumUtil.sha256(CONTENT), "prepare", UUID.randomUUID(), 1);
        when(sources.buildGateDiff(gateId, ARTIFACT, null, actor)).thenReturn(new GateDiffResult(gateId, runId, ARTIFACT,
                null, null, CONTENT, false, false, false, null, null, null, null, false, context));
        controller = new WorkerGateContextController(
                new WorkerRunAccess(factory.getBeanProvider(WorkerRegistrationSession.class), queue, gates), comments);
    }

    @Test
    void confirmsTheCurrentOwnersDisplayedSelectionAndRechecksPermissionsUnderTheGuard() {
        doAnswer(invocation -> {
            BiConsumer<RunEntity, GateInstanceEntity> requireWritable = invocation.getArgument(4);
            requireWritable.accept(run, gate);
            return null;
        }).when(transactions).confirmCommentContext(eq(runId), eq(gateId), any(), any(), any());

        var response = controller.confirmGateContext(runId, request(identity.incarnationId(), "answer"), actor);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        String signature = response.getBody().contextSignature();
        assertThat(signature).matches("[0-9a-f]{64}");
        verify(transactions).confirmCommentContext(eq(runId), eq(gateId), eq(signature), any(), any());
        verify(policy, times(2)).requireDiscussionAction(gate, run, List.of(), actor);
    }

    @Test
    void staleGenerationAndMissingCredentialCannotReadTheWorkspace() {
        var stale = controller.confirmGateContext(runId, request(UUID.randomUUID(), "answer"), actor);
        assertThat(stale.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(stale.getHeaders().getFirst(WorkerRunWorkspaceRequest.ROUTE_STATUS))
                .isEqualTo(WorkerRunWorkspaceRequest.STALE);
        assertThatThrownBy(() -> controller.confirmGateContext(runId, request(identity.incarnationId(), "answer"), null))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(sources, transactions);
    }

    @Test
    void deniesUnpermittedOrChangedSelectionBeforePersistingProof() {
        assertThatThrownBy(() -> controller.confirmGateContext(runId, request(identity.incarnationId(), "old"), actor))
                .isInstanceOf(ValidationException.class).hasMessage("Selection does not match Source");
        doThrow(new ForbiddenException("Discussion denied"))
                .when(policy).requireDiscussionAction(gate, run, List.of(), actor);
        assertThatThrownBy(() -> controller.confirmGateContext(runId, request(identity.incarnationId(), "answer"), actor))
                .isInstanceOf(ForbiddenException.class).hasMessage("Discussion denied");
        verify(sources).buildGateDiff(gateId, ARTIFACT, null, actor);
        verifyNoInteractions(transactions);
    }

    private WorkerGateContextRequest request(UUID incarnationId, String selectedText) {
        var selection = new CreateGateReviewCommentCommand(null, null, null, null, null, null, null,
                new SelectionRange(1, 1, 1, 7), selectedText, null, null,
                new ArtifactContext(ARTIFACT, ChecksumUtil.sha256(CONTENT)));
        return new WorkerGateContextRequest(identity.workerId(), incarnationId, gateId, selection);
    }
}
