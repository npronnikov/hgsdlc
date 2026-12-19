package ru.hgd.sdlc.application.externalgate.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.service.OwnedNodeStep;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.OwnedStepTransitions;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterRuntimeQueries;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Optional;
import java.util.function.BooleanSupplier;

import static ru.hgd.sdlc.application.execution.result.StepResult.TickBoundary.END_TICK;

@Service
@RequiredArgsConstructor
public class ExternalGateRunPreparation {
    private final RunExternalGateBindingRepository bindings;
    private final ExternalAdapterRuntimeQueries adapters;
    private final ExternalGateProviderRegistry providers;
    private final RunRepositoryWorkspaceService workspaces;
    private final RunBranchSyncService branches;
    private final OwnedRunWorkspacePreparation ownedWorkspace;
    private final NodeExecutionTxService transactions;
    private final AcpProcessLifecyclePort processes;
    private final ExecutionRunRepository runs;
    private final OwnedStepTransitions transitions;
    private final ExternalGateOpenTxService gateTransactions;

    /** Opens the external Gate on its owner while the writer registration is held. */
    @Transactional(propagation = Propagation.NEVER)
    public StepResult execute(OwnedNodeStep step) {
        var work = step.queued();
        var attempt = step.attempt();
        ownedWorkspace.requireInitialReady(work);
        var plan = new AttemptPlan(attempt.getId(), attempt.getNodeKind(), attempt.getAttemptNo(), null);
        var started = NodeExecutionTxService.commitOwnedAttempt(transactions, work, plan, null);
        if (started.isEmpty()) {
            return StepResult.NO_CONFIRMED_ADVANCE;
        }
        var active = started.get();
        try {
            processes.stop(work.runId(), "leave AI section at external gate");
            var run = runs.findById(work.runId())
                    .orElseThrow(() -> new ValidationException("Run not found: " + work.runId()));
            boolean opened = prepare(run, step.node(),
                    () -> !transitions.isOwnedAdmissionClosed() && transitions.isCurrentOwnedRun(active))
                    .filter(prepared -> gateTransactions.openOwnedExternalGate(active, prepared)).isPresent();
            return StepResult.confirmed(opened, StepResult.WAITING_EXTERNAL_GATE);
        } catch (NodeFailureException failure) {
            return transitions.finishOwnedFailure(active, failure).withFailureBoundary(END_TICK);
        } catch (AcpRuntimeException failure) {
            return transitions.finishOwnedFailure(active, new NodeFailureException("ACP_COMPLETION_STOP_UNCONFIRMED",
                    failure.getMessage(), false, failure.getDetails())).withFailureBoundary(END_TICK);
        }
    }

    public Optional<PreparedGate> prepare(RunEntity run, NodeModel node, BooleanSupplier current) {
        if (!current.getAsBoolean()) return Optional.empty();
        var binding = bindings.findByRunIdAndNodeId(run.getId(), node.getId()).orElseThrow(() ->
                new NodeFailureException("EXTERNAL_BINDING_MISSING", "No external gate binding for node "
                        + node.getId() + "; late binding failed at run start", false));
        var providerType = node.getAdapterType() != null && !node.getAdapterType().isBlank()
                ? node.getAdapterType() : binding.getAdapterId().split("@", 2)[0];
        var provider = providers.require(providerType);
        try {
            provider.parseAndValidate(binding.getConfigYaml());
        } catch (RuntimeException failure) {
            throw new NodeFailureException("EXTERNAL_GATE_CONFIG_INVALID",
                    "Bound adapter config is invalid: " + failure.getMessage(), false);
        }
        // CI needs the Run's branch before the Gate can be triggered. Rework may have rewound it.
        try {
            for (var repository : workspaces.repositoriesForRun(run)) {
                if (!current.getAsBoolean()) return Optional.empty();
                branches.pushWorkBranch(run, repository, "origin", true);
            }
        } catch (RuntimeException failure) {
            throw new NodeFailureException("EXTERNAL_GATE_PUSH_FAILED",
                    "Work branch push for external gate failed: " + failure.getMessage(), false);
        }
        var adapter = adapters.findById(binding.getAdapterId()).orElseThrow(() ->
                new NodeFailureException("EXTERNAL_ADAPTER_MISSING", "Bound adapter not found: "
                        + binding.getAdapterId(), false));
        return Optional.of(new PreparedGate(binding, adapter));
    }

    public record PreparedGate(RunExternalGateBindingEntity binding, ExternalAdapterConfigEntity adapter) {}
}
