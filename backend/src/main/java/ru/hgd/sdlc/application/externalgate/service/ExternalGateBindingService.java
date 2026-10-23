package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Late binding при старте Run: для каждого узла external_gate фиксирует
 * immutable-снапшот адаптера. Flow не знает config ID: 0 конфигураций — ран не
 * стартует, больше одной — требуется явный выбор (external_gate_bindings),
 * одна — привязывается автоматически.
 */
@Service
public class ExternalGateBindingService {

    private final ExternalAdapterConfigRepository configRepository;
    private final RunExternalGateBindingRepository bindingRepository;
    private final ExecutionRunRepository runRepository;
    private final ProjectRepository projectRepository;

    public ExternalGateBindingService(
            ExternalAdapterConfigRepository configRepository,
            RunExternalGateBindingRepository bindingRepository,
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository
    ) {
        this.configRepository = configRepository;
        this.bindingRepository = bindingRepository;
        this.runRepository = runRepository;
        this.projectRepository = projectRepository;
    }

    public void bindForRun(UUID runId, FlowModel flowModel) {
        bindForRun(runId, flowModel, Map.of());
    }

    public void bindForRun(UUID runId, FlowModel flowModel, Map<String, String> explicitChoices) {
        if (flowModel == null || flowModel.getNodes() == null) {
            return;
        }
        // Адаптеры ищутся в команде рана: team settings — источник конфигураций
        UUID teamId = resolveTeamByProject(runRepository.findById(runId)
                .map(ru.hgd.sdlc.domain.execution.RunEntity::getProjectId)
                .orElseThrow(() -> new ValidationException(
                        "Cannot resolve team for run " + runId + " — external gate binding impossible")));
        for (NodeModel node : flowModel.getNodes()) {
            if (node == null || !isExternalGateNode(node)) {
                continue;
            }
            if (bindingRepository.findByRunIdAndNodeId(runId, node.getId()).isPresent()) {
                continue;
            }
            AdapterSelection selection = resolveAdapter(node, teamId, explicitChoices);
            bindingRepository.save(RunExternalGateBindingEntity.builder()
                    .id(UUID.randomUUID())
                    .runId(runId)
                    .nodeId(node.getId())
                    .adapterId(selection.adapter().getId())
                    .configYaml(selection.adapter().getConfigYaml())
                    .configSha256(selection.adapter().getConfigSha256())
                    .bindingSource(selection.source())
                    .boundAt(Instant.now())
                    .build());
        }
    }

    /**
     * Пре-валидация REQ-02 ДО createRun: тот же выбор адаптера, что и в
     * {@link #bindForRun}, но без записи биндингов — EXTERNAL_ADAPTER_MISSING /
     * CHOICE_REQUIRED роняют запрос запуска, а не создают ран, который тут же
     * уйдёт в FAILED (bindForRun после createRun остаётся защитой от удаления
     * адаптера в окне гонки). Для flow без external_gate-узлов — no-op.
     */
    public void validateBindingPossible(UUID teamId, FlowModel flowModel, Map<String, String> explicitChoices) {
        if (flowModel == null || flowModel.getNodes() == null) {
            return;
        }
        for (NodeModel node : flowModel.getNodes()) {
            if (node == null || !isExternalGateNode(node)) {
                continue;
            }
            resolveAdapter(node, teamId, explicitChoices);
        }
    }

    private UUID resolveTeamByProject(UUID projectId) {
        return projectRepository.findById(projectId)
                .map(project -> project.getTeamId())
                .orElseThrow(() -> new ValidationException(
                        "Cannot resolve team for project " + projectId + " — external gate binding impossible"));
    }

    private static boolean isExternalGateNode(NodeModel node) {
        String kind = node.getNodeKind() != null ? node.getNodeKind() : node.getType();
        return NodeKind.EXTERNAL_GATE.equals(kind);
    }

    /** Выбор адаптера для узла: явный (external_gate_bindings) или единственный ACTIVE. */
    private AdapterSelection resolveAdapter(NodeModel node, UUID teamId, Map<String, String> explicitChoices) {
        String providerType = node.getAdapterType();
        if (providerType == null || providerType.isBlank()) {
            throw new ValidationException("external_gate node '" + node.getId()
                    + "' has no adapter.type in flow snapshot");
        }
        providerType = providerType.trim().toLowerCase();
        String chosenAdapterId = explicitChoices == null ? null
                : explicitChoices.get(node.getId());
        if (chosenAdapterId != null && !chosenAdapterId.isBlank()) {
            ExternalAdapterConfigEntity adapter = configRepository.findById(chosenAdapterId.trim().toLowerCase())
                    .orElseThrow(() -> new ValidationException("EXTERNAL_ADAPTER_CHOICE_INVALID: '"
                            + chosenAdapterId + "' does not exist (node '" + node.getId() + "')"));
            if (!adapter.getTeamId().equals(teamId)) {
                throw new ValidationException("EXTERNAL_ADAPTER_CHOICE_INVALID: adapter '"
                        + adapter.getId() + "' belongs to another team (node '" + node.getId() + "')");
            }
            if (!adapter.getProviderType().equals(providerType)) {
                throw new ValidationException("EXTERNAL_ADAPTER_CHOICE_INVALID: adapter '"
                        + adapter.getId() + "' has provider type '" + adapter.getProviderType()
                        + "', node '" + node.getId() + "' requires '" + providerType + "'");
            }
            if (adapter.getStatus() != ExternalAdapterStatus.ACTIVE) {
                throw new ValidationException("EXTERNAL_ADAPTER_CHOICE_INVALID: adapter '"
                        + adapter.getId() + "' is not ACTIVE");
            }
            return new AdapterSelection(adapter, "USER_SELECTED");
        }
        List<ExternalAdapterConfigEntity> active =
                configRepository.findActiveByTeamAndProviderType(teamId, providerType);
        if (active.isEmpty()) {
            throw new ValidationException("EXTERNAL_ADAPTER_MISSING: no ACTIVE adapter configuration for provider type '"
                    + providerType + "' in the run's team (node '" + node.getId()
                    + "'). Configure it in Team Settings → External Gates.");
        }
        if (active.size() > 1) {
            throw new ValidationException("EXTERNAL_ADAPTER_CHOICE_REQUIRED: "
                    + active.size() + " ACTIVE adapter configurations for provider type '" + providerType
                    + "'. Pass external_gate_bindings or disable the extras.");
        }
        return new AdapterSelection(active.get(0), "AUTO_SINGLE");
    }

    private record AdapterSelection(ExternalAdapterConfigEntity adapter, String source) {
    }
}
