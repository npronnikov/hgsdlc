package ru.hgd.sdlc.application.externalgate.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.service.RunStepService.NodeFailureException;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.util.Optional;
import java.util.function.BooleanSupplier;

@Service
@RequiredArgsConstructor
public class ExternalGateRunPreparation {
    private final RunExternalGateBindingRepository bindings;
    private final ExternalAdapterConfigRepository adapters;
    private final ExternalGateProviderRegistry providers;
    private final RunRepositoryWorkspaceService workspaces;
    private final RunBranchSyncService branches;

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
