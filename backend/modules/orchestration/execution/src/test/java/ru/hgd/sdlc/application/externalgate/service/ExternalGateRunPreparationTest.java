package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.service.OwnedNodeStep;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.OwnedStepTransitions;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterRuntimeQueries;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static ru.hgd.sdlc.application.execution.result.StepResult.TickBoundary.END_TICK;

class ExternalGateRunPreparationTest {
    private final UUID runId = UUID.randomUUID();
    private final UUID attemptId = UUID.randomUUID();
    private final Identity owner = new Identity("gate-worker", UUID.randomUUID());
    private final RunWork queued = new RunWork(runId, owner.workerId(), owner.incarnationId(), 5, "gate", null);
    private final RunWork active = new RunWork(runId, owner.workerId(), owner.incarnationId(), 6, "gate", attemptId);
    private final AttemptPlan plan = new AttemptPlan(attemptId, "external_gate", 1, null);
    private final RunEntity queuedRun = RunEntity.builder().id(runId).currentNodeId("gate").status(RunStatus.QUEUED)
            .resourceVersion(5).build();
    private final RunEntity current = RunEntity.builder().id(runId).currentNodeId("gate").status(RunStatus.RUNNING)
            .resourceVersion(6).flowSnapshotJson("""
                    {"nodes":[{"id":"gate","node_kind":"external_gate"}]}
                    """).build();
    private final OwnedNodeStep step = new OwnedNodeStep(queued, queuedRun,
            NodeModel.builder().id("gate").nodeKind("external_gate").build(),
            NodeExecutionEntity.builder().id(attemptId).runId(runId).nodeId("gate").nodeKind("external_gate").attemptNo(1).build());
    private final RunExternalGateBindingEntity binding = RunExternalGateBindingEntity.builder()
            .runId(runId).nodeId("gate").adapterId("jenkins@fixture").configYaml("fixture config").build();
    private final ExternalAdapterConfigEntity adapter = ExternalAdapterConfigEntity.builder().id(binding.getAdapterId()).build();
    private final RunRepositoryWorkspace repository = new RunRepositoryWorkspace(runId, "main", Path.of("/workspace/main"),
            "https://example.invalid/repository", "main", "run-branch", "head");
    private final RunRepositoryWorkspace secondRepository = new RunRepositoryWorkspace(runId, "second", Path.of("/workspace/second"),
            "https://example.invalid/second", "main", "run-branch", "head");

    private final RunExternalGateBindingRepository bindings = mock(RunExternalGateBindingRepository.class);
    private final ExternalAdapterRuntimeQueries adapters = mock(ExternalAdapterRuntimeQueries.class);
    private final ExternalGateProviderRegistry providers = mock(ExternalGateProviderRegistry.class);
    private final ExternalGateProviderPort provider = mock(ExternalGateProviderPort.class);
    private final RunRepositoryWorkspaceService workspaces = mock(RunRepositoryWorkspaceService.class);
    private final RunBranchSyncService branches = mock(RunBranchSyncService.class);
    private final OwnedRunWorkspacePreparation workspace = mock(OwnedRunWorkspacePreparation.class);
    private final NodeExecutionTxService transactions = mock(NodeExecutionTxService.class);
    private final AcpProcessLifecyclePort processes = mock(AcpProcessLifecyclePort.class);
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final ExecutionNodeExecutionRepository attempts = mock(ExecutionNodeExecutionRepository.class);
    private final RunNodeTransitionTxService nodeTransitions = mock(RunNodeTransitionTxService.class);
    private final RevisitWorkspaceService revisit = mock(RevisitWorkspaceService.class);
    private final ExternalGateOpenTxService gates = mock(ExternalGateOpenTxService.class);
    private final RunActivityRegistry activities = new RunActivityRegistry();
    private ExternalGateRunPreparation service;

    @BeforeEach
    void setUp() {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("activities", activities);
        var transitions = new OwnedStepTransitions(queue, runs, attempts, new ObjectMapper(),
                beans.getBeanProvider(RunActivityRegistry.class), processes, nodeTransitions, revisit);
        service = new ExternalGateRunPreparation(bindings, adapters, providers, workspaces, branches, workspace,
                transactions, processes, runs, transitions, gates);

        when(transactions.recordStart(queued, plan, null)).thenReturn(true);
        when(transactions.findCommittedStart(queued, plan, null)).thenAnswer(call -> {
            when(queue.findOwnedRun(owner, runId)).thenReturn(Optional.of(new RunWorkerQueueRepository.OwnedRun(active, RunStatus.RUNNING)));
            return Optional.of(active);
        });
        when(runs.findById(runId)).thenReturn(Optional.of(current));
        when(bindings.findByRunIdAndNodeId(runId, "gate")).thenReturn(Optional.of(binding));
        when(providers.require("jenkins")).thenReturn(provider);
        when(workspaces.repositoriesForRun(current)).thenReturn(List.of(repository));
        when(adapters.findById(binding.getAdapterId())).thenReturn(Optional.of(adapter));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void externalGateCommitsAnAttemptBeforePreparationAndEndsTheTickOnlyAfterOpening(boolean opened) {
        var prepared = new ExternalGateRunPreparation.PreparedGate(binding, adapter);
        when(gates.openOwnedExternalGate(active, prepared)).thenReturn(opened);

        assertEquals(opened ? StepResult.WAITING_EXTERNAL_GATE : StepResult.NO_CONFIRMED_ADVANCE, service.execute(step));

        var order = inOrder(workspace, transactions, processes, runs, queue, bindings, providers, provider,
                workspaces, branches, adapters, gates);
        order.verify(workspace).requireInitialReady(queued);
        order.verify(transactions).recordStart(queued, plan, null);
        order.verify(transactions).findCommittedStart(queued, plan, null);
        order.verify(processes).stop(runId, "leave AI section at external gate");
        order.verify(runs).findById(runId);
        order.verify(queue).findOwnedRun(owner, runId);
        order.verify(bindings).findByRunIdAndNodeId(runId, "gate");
        order.verify(providers).require("jenkins");
        order.verify(provider).parseAndValidate(binding.getConfigYaml());
        order.verify(workspaces).repositoriesForRun(current);
        order.verify(queue).findOwnedRun(owner, runId);
        order.verify(branches).pushWorkBranch(current, repository, "origin", true);
        order.verify(adapters).findById(binding.getAdapterId());
        order.verify(gates).openOwnedExternalGate(active, prepared);
        verifyNoMoreInteractions(transactions, gates, branches);
        verifyNoInteractions(nodeTransitions, revisit);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void recordedExternalGatePreparationFailureEndsTheTick(boolean recorded) {
        String message = "Work branch push for external gate failed: could not push";
        doThrow(new IllegalStateException("could not push")).when(branches).pushWorkBranch(current, repository, "origin", true);
        when(nodeTransitions.recordOwnedNodeFailure(active, "EXTERNAL_GATE_PUSH_FAILED", message,
                AuditEvent.NODE_EXECUTION_FAILED, Map.of())).thenReturn(recorded);

        assertEquals(recorded ? new StepResult(StepResult.Kind.FAILURE_RECORDED, END_TICK) : StepResult.NO_CONFIRMED_ADVANCE,
                service.execute(step));

        var order = inOrder(workspace, transactions, processes, branches, nodeTransitions);
        order.verify(workspace).requireInitialReady(queued);
        order.verify(transactions).recordStart(queued, plan, null);
        order.verify(transactions).findCommittedStart(queued, plan, null);
        order.verify(processes).stop(runId, "leave AI section at external gate");
        order.verify(branches).pushWorkBranch(current, repository, "origin", true);
        order.verify(nodeTransitions).recordOwnedNodeFailure(active, "EXTERNAL_GATE_PUSH_FAILED", message,
                AuditEvent.NODE_EXECUTION_FAILED, Map.of());
        verifyNoMoreInteractions(nodeTransitions, branches);
        verifyNoInteractions(gates, adapters, revisit);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void committedExternalGateStopFailureEndsTheTickAndPreservesDetails(boolean recorded) {
        var details = Map.<String, Object>of("process", "fixture-process");
        doThrow(new AcpRuntimeException("STOP_FAILED", "not stopped", details)).when(processes)
                .stop(runId, "leave AI section at external gate");
        when(nodeTransitions.recordOwnedNodeFailure(active, "ACP_COMPLETION_STOP_UNCONFIRMED", "not stopped",
                AuditEvent.NODE_EXECUTION_FAILED, details)).thenReturn(recorded);

        assertEquals(recorded ? new StepResult(StepResult.Kind.FAILURE_RECORDED, END_TICK) : StepResult.NO_CONFIRMED_ADVANCE,
                service.execute(step));

        var order = inOrder(workspace, transactions, processes, nodeTransitions);
        order.verify(workspace).requireInitialReady(queued);
        order.verify(transactions).recordStart(queued, plan, null);
        order.verify(transactions).findCommittedStart(queued, plan, null);
        order.verify(processes).stop(runId, "leave AI section at external gate");
        order.verify(nodeTransitions).recordOwnedNodeFailure(active, "ACP_COMPLETION_STOP_UNCONFIRMED", "not stopped",
                AuditEvent.NODE_EXECUTION_FAILED, details);
        verifyNoMoreInteractions(nodeTransitions, processes);
        verifyNoInteractions(bindings, providers, provider, workspaces, branches, adapters, gates, revisit);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void externalGateStopsPreparationBetweenRepositoryPushesWhenProgressIsRevoked(boolean admissionClosed) {
        when(workspaces.repositoriesForRun(current)).thenReturn(List.of(repository, secondRepository));
        doAnswer(call -> {
            if (admissionClosed) {
                activities.closeAdmission();
            } else {
                var newer = new RunWork(runId, owner.workerId(), owner.incarnationId(), 7, "gate", attemptId);
                when(queue.findOwnedRun(owner, runId)).thenReturn(
                        Optional.of(new RunWorkerQueueRepository.OwnedRun(newer, RunStatus.STOPPING)));
            }
            return null;
        }).when(branches).pushWorkBranch(current, repository, "origin", true);

        assertEquals(StepResult.NO_CONFIRMED_ADVANCE, service.execute(step));

        verify(branches).pushWorkBranch(current, repository, "origin", true);
        verifyNoMoreInteractions(branches);
        verifyNoInteractions(adapters, gates, nodeTransitions, revisit);
    }

    @Test
    void rejectedExternalGateAttemptCannotStopAcpOrPrepare() {
        when(transactions.recordStart(queued, plan, null)).thenReturn(false);

        assertEquals(StepResult.NO_CONFIRMED_ADVANCE, service.execute(step));

        var order = inOrder(workspace, transactions);
        order.verify(workspace).requireInitialReady(queued);
        order.verify(transactions).recordStart(queued, plan, null);
        verifyNoMoreInteractions(transactions);
        verifyNoInteractions(processes, runs, queue, bindings, providers, provider, workspaces, branches, adapters,
                gates, nodeTransitions, revisit);
    }
}
