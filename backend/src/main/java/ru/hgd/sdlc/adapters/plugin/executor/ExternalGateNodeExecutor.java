package ru.hgd.sdlc.adapters.plugin.executor;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.NodeExecutorPort;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.util.Optional;

/**
 * Executor узла external_gate: пушит рабочую ветку в remote (внешняя job получает
 * только её имя), паркует ран (WAITING_EXTERNAL_GATE) и создаёт execution в
 * DISPATCH_PENDING. Никаких потоков на время ожидания — триггер отправит dispatch
 * worker, резолюцию сделает poller/callback.
 */
@Component
public class ExternalGateNodeExecutor implements NodeExecutorPort {

    private final RunExternalGateBindingRepository bindingRepository;
    private final ExternalAdapterConfigRepository adapterConfigRepository;
    private final ExternalGateProviderRegistry providerRegistry;
    private final ExternalGateTxService txService;
    private final RunRepositoryWorkspaceService repositoryWorkspaceService;
    private final RunBranchSyncService branchSyncService;

    public ExternalGateNodeExecutor(
            RunExternalGateBindingRepository bindingRepository,
            ExternalAdapterConfigRepository adapterConfigRepository,
            ExternalGateProviderRegistry providerRegistry,
            ExternalGateTxService txService,
            RunRepositoryWorkspaceService repositoryWorkspaceService,
            RunBranchSyncService branchSyncService
    ) {
        this.bindingRepository = bindingRepository;
        this.adapterConfigRepository = adapterConfigRepository;
        this.providerRegistry = providerRegistry;
        this.txService = txService;
        this.repositoryWorkspaceService = repositoryWorkspaceService;
        this.branchSyncService = branchSyncService;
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
        pushWorkBranchForExternalCi(run);
        ExternalAdapterConfigEntity adapter = adapterConfigRepository.findById(binding.get().getAdapterId())
                .orElseThrow(() -> new RunStepService.NodeFailureException(
                        "EXTERNAL_ADAPTER_MISSING",
                        "Bound adapter not found: " + binding.get().getAdapterId(),
                        false
                ));
        txService.openExternalGate(run, execution, binding.get(), adapter);
        return false;
    }

    /**
     * Внешняя CI-проверка получает только имя рабочей ветки (HGSDLC_RUN_BRANCH), а
     * до terminal-узла/publish ветки в remote нет — пушим её ДО открытия гейта,
     * иначе job проверяла бы несуществующий ref. Пуш force и идемпотентен при
     * повторных прогонах узла (rework): ensureRemoteWorkBranchFree при старте рана
     * гарантирует, что имя было свободно, т.е. на remote наша же ветка, а откат
     * воркспейса revisit-машиной делает локальную ветку не-fast-forward к ней.
     * Неудача пуша — техническая ошибка узла (implicit failure), как у ai/command.
     */
    private void pushWorkBranchForExternalCi(RunEntity run) {
        try {
            for (RunRepositoryWorkspace repository : repositoryWorkspaceService.repositoriesForRun(run)) {
                branchSyncService.pushWorkBranch(run, repository, "origin", true);
            }
        } catch (RuntimeException ex) {
            throw new RunStepService.NodeFailureException(
                    "EXTERNAL_GATE_PUSH_FAILED",
                    "Work branch push for external gate failed: " + ex.getMessage(),
                    false
            );
        }
    }
}
