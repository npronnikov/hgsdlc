package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ConflictException;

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
    private final ExternalGateRequestParameterService requestParameters;

    public ExternalGateBindingService(
            ExternalAdapterConfigRepository configRepository,
            RunExternalGateBindingRepository bindingRepository,
            ExecutionRunRepository runRepository,
            ExternalGateRequestParameterService requestParameters
    ) {
        this.configRepository = configRepository;
        this.bindingRepository = bindingRepository;
        this.runRepository = runRepository;
        this.requestParameters = requestParameters;
    }

    public void bindForRun(UUID runId, FlowModel flowModel) {
        bindForRun(runId, flowModel, Map.of());
    }

    public void bindForRun(UUID runId, FlowModel flowModel, Map<String, String> explicitChoices) {
        if (flowModel == null || flowModel.getNodes() == null) {
            return;
        }
        var run = runRepository.findById(runId)
                .orElseThrow(() -> new ValidationException(
                        "Cannot resolve project for run " + runId + " — external gate binding impossible"));
        UUID projectId = run.getProjectId();
        var selections = flowModel.getNodes().stream().filter(node -> node != null && isExternalGateNode(node))
                .filter(node -> bindingRepository.findByRunIdAndNodeId(runId, node.getId()).isEmpty())
                .map(node -> Map.entry(node, resolveAdapter(node, projectId, explicitChoices)))
                .sorted(java.util.Comparator.comparing(entry -> entry.getValue().adapter().getId()))
                .toList();
        for (var entry : selections) {
            NodeModel node = entry.getKey();
            AdapterSelection selection = entry.getValue();
            ExternalAdapterConfigEntity locked = configRepository.lockById(selection.adapter().getId())
                    .orElseThrow(() -> new ConflictException("External Gate adapter is unavailable: "
                            + selection.adapter().getId()));
            if (locked.getDeletedAt() != null || locked.getStatus() != ExternalAdapterStatus.ACTIVE) {
                throw new ConflictException("External Gate adapter is unavailable: " + locked.getId());
            }
            requestParameters.validate(locked, node.getId(), run);
            bindingRepository.save(RunExternalGateBindingEntity.builder()
                    .id(UUID.randomUUID())
                    .runId(runId)
                    .nodeId(node.getId())
                    .adapterId(locked.getId())
                    .configYaml(locked.getConfigYaml())
                    .configSha256(locked.getConfigSha256())
                    .completionMode(locked.getCompletionMode())
                    .completionTimeoutSeconds(locked.getCompletionTimeoutSeconds())
                    .pollIntervalSeconds(locked.getPollIntervalSeconds())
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
    public void validateBindingPossible(UUID projectId, FlowModel flowModel, Map<String, String> explicitChoices) {
        if (flowModel == null || flowModel.getNodes() == null) {
            return;
        }
        for (NodeModel node : flowModel.getNodes()) {
            if (node == null || !isExternalGateNode(node)) {
                continue;
            }
            resolveAdapter(node, projectId, explicitChoices);
        }
    }

    public void validateRunAdaptersAvailable(UUID runId) {
        for (RunExternalGateBindingEntity binding : bindingRepository.findByRunId(runId)) {
            ExternalAdapterConfigEntity adapter = configRepository.findById(binding.getAdapterId()).orElse(null);
            if (adapter == null || adapter.getDeletedAt() != null
                    || adapter.getStatus() != ExternalAdapterStatus.ACTIVE) {
                throw new ConflictException("External Gate adapter is unavailable: " + binding.getAdapterId());
            }
        }
    }

    /** Evaluate against the actual planned launch values before any workspace I/O. */
    public void validateParameters(ru.hgd.sdlc.domain.execution.RunEntity run, FlowModel flowModel,
                                   Map<String, String> explicitChoices, List<Map<String, String>> plannedRepositories) {
        if (flowModel == null || flowModel.getNodes() == null) return;
        for (NodeModel node : flowModel.getNodes()) {
            if (node == null || !isExternalGateNode(node)) continue;
            var selection = resolveAdapter(node, run.getProjectId(), explicitChoices);
            requestParameters.validate(selection.adapter(), node.getId(), run, plannedRepositories);
        }
    }

    private static boolean isExternalGateNode(NodeModel node) {
        String kind = node.getNodeKind() != null ? node.getNodeKind() : node.getType();
        return NodeKind.EXTERNAL_GATE.equals(kind);
    }

    /** Выбор адаптера для узла: явный (external_gate_bindings) или единственный ACTIVE. */
    public AdapterSelection resolveAdapter(NodeModel node, UUID projectId, Map<String, String> explicitChoices) {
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
            if (!adapter.getProjectId().equals(projectId)) {
                throw new ValidationException("EXTERNAL_ADAPTER_CHOICE_INVALID: adapter '"
                        + adapter.getId() + "' belongs to another project (node '" + node.getId() + "')");
            }
            if (!adapter.getProviderType().equals(providerType)) {
                throw new ValidationException("EXTERNAL_ADAPTER_CHOICE_INVALID: adapter '"
                        + adapter.getId() + "' has provider type '" + adapter.getProviderType()
                        + "', node '" + node.getId() + "' requires '" + providerType + "'");
            }
            if (adapter.getDeletedAt() != null || adapter.getStatus() != ExternalAdapterStatus.ACTIVE) {
                throw new ValidationException("EXTERNAL_ADAPTER_CHOICE_INVALID: adapter '"
                        + adapter.getId() + "' is not ACTIVE");
            }
            return new AdapterSelection(adapter, "USER_SELECTED");
        }
        List<ExternalAdapterConfigEntity> active =
                configRepository.findActiveByProjectIdAndProviderType(projectId, providerType);
        if (active.isEmpty()) {
            throw new ValidationException("EXTERNAL_ADAPTER_MISSING: no ACTIVE adapter configuration for provider type '"
                    + providerType + "' in the run's project (node '" + node.getId()
                    + "'). Configure it in Project Settings → External Gates.");
        }
        if (active.size() > 1) {
            throw new ValidationException("EXTERNAL_ADAPTER_CHOICE_REQUIRED: "
                    + active.size() + " ACTIVE adapter configurations for provider type '" + providerType
                    + "'. Pass external_gate_bindings to choose one.");
        }
        return new AdapterSelection(active.get(0), "AUTO_SINGLE");
    }

    public record AdapterSelection(ExternalAdapterConfigEntity adapter, String source) {
    }
}
