package ru.hgd.sdlc.adapters.plugin.executor;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.NodeExecutorPort;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.util.Optional;

/**
 * Executor узла external_gate: паркует ран (WAITING_EXTERNAL_GATE) и создаёт
 * execution в DISPATCH_PENDING. Никаких потоков на время ожидания — триггер
 * отправит dispatch worker, резолюцию сделает poller/callback.
 */
@Component
public class ExternalGateNodeExecutor implements NodeExecutorPort {

    private final RunExternalGateBindingRepository bindingRepository;
    private final ExternalGateProviderRegistry providerRegistry;
    private final ExternalGateTxService txService;

    public ExternalGateNodeExecutor(
            RunExternalGateBindingRepository bindingRepository,
            ExternalGateProviderRegistry providerRegistry,
            ExternalGateTxService txService
    ) {
        this.bindingRepository = bindingRepository;
        this.providerRegistry = providerRegistry;
        this.txService = txService;
    }

    @Override
    public String nodeKind() {
        return "external_gate";
    }

    @Override
    public boolean execute(
            RunStepService stepService,
            RunEntity run,
            NodeModel node,
            NodeExecutionEntity execution
    ) {
        Optional<RunExternalGateBindingEntity> binding =
                bindingRepository.findByRunIdAndNodeId(run.getId(), node.getId());
        if (binding.isEmpty()) {
            throw new RunStepService.NodeFailureException(
                    "EXTERNAL_BINDING_MISSING",
                    "No external gate binding for node " + node.getId()
                            + "; late binding failed at run start",
                    false
            );
        }
        String providerType = node.getAdapterType() != null && !node.getAdapterType().isBlank()
                ? node.getAdapterType()
                : binding.get().getAdapterId().split("@", 2)[0];
        ExternalGateProviderPort provider = providerRegistry.require(providerType);
        ExternalGateProviderPort.ProviderConfig config;
        try {
            config = provider.parseAndValidate(binding.get().getConfigYaml());
        } catch (RuntimeException ex) {
            throw new RunStepService.NodeFailureException(
                    "EXTERNAL_GATE_CONFIG_INVALID",
                    "Bound adapter config is invalid: " + ex.getMessage(),
                    false
            );
        }
        txService.openExternalGate(run, execution, binding.get(), config);
        return false;
    }
}
