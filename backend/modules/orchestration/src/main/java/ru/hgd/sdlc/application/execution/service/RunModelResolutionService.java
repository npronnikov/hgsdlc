package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.command.RunModelCatalogConfirmation;
import ru.hgd.sdlc.application.execution.command.RunModelReplacementEntry;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.model.RunModelResolution;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelQueries;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class RunModelResolutionService implements CodingAgentModelQueries {
    private static final Logger log = LoggerFactory.getLogger(RunModelResolutionService.class);

    private final CodingAgentModelCatalogPort catalogPort;
    private final ObjectMapper objectMapper;
    private final WorkerExecutionSettings settings;

    public RunModelResolutionService(
            CodingAgentModelCatalogPort catalogPort,
            ObjectMapper objectMapper,
            WorkerSettingQueries settings
    ) {
        this.catalogPort = catalogPort;
        this.objectMapper = objectMapper;
        this.settings = new WorkerExecutionSettings(settings::findById);
    }

    @Override
    public List<AcpModelInfo> loadModels(String codingAgent) {
        List<AcpModelInfo> models = catalogPort.loadModels(codingAgent);
        return models == null ? List.of() : List.copyOf(models);
    }

    public void invalidateModels(String codingAgent) {
        catalogPort.invalidateModels(codingAgent);
    }

    public void reportUnavailableModel(RunEntity run, String codingAgent, AcpRuntimeException error) {
        try {
            invalidateModels(codingAgent);
            if (error.getDetails().get("requested_model") instanceof String requestedModel
                    && run.getModelResolutionJson() != null) {
                var catalog = objectMapper.readTree(run.getModelResolutionJson()).path("catalog");
                var key = catalog.path("profile_key").asText(null);
                var revision = catalog.path("catalog_revision").asLong(0);
                if (key != null && key.startsWith("agent:") && revision > 0) {
                    catalogPort.invalidateMissingModel(key, revision, requestedModel);
                }
            }
        } catch (Exception failure) {
            log.warn("Could not invalidate model catalog for run {} ({})", run.getId(),
                    failure.getClass().getSimpleName());
        }
    }

    public void invalidateAllModels() {
        catalogPort.invalidateAllModels();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRuntimeSettingsUpdated(RuntimeSettingsUpdatedEvent event) {
        if (event != null && event.modelCatalogChanged()) {
            invalidateAllModels();
        }
    }

    public RunModelResolution resolve(
            FlowModel flow,
            String codingAgent,
            String requestedModel,
            boolean explicitConfirmation
    ) {
        return resolve(flow, codingAgent, requestedModel, explicitConfirmation, null);
    }

    public RunModelResolution resolve(FlowModel flow, String codingAgent, String requestedModel,
            boolean explicitConfirmation, RunModelCatalogConfirmation confirmation) {
        var shared = catalogPort.loadSharedSnapshot(codingAgent);
        if (confirmation != null && shared.filter(snapshot ->
                snapshot.profileKey().equals(confirmation.profileKey())
                        && snapshot.catalogRevision() == confirmation.catalogRevision()).isEmpty()) {
            throw RunModelException.confirmationStale();
        }
        if (shared.isPresent()) {
            var snapshot = shared.orElseThrow();
            return resolve(flow, snapshot.models(), requestedModel, explicitConfirmation).withCatalog(snapshot);
        }
        try {
            return resolve(flow, loadModels(codingAgent), requestedModel, explicitConfirmation);
        } catch (RunModelException ex) {
            if (!"RUN_MODEL_UNAVAILABLE".equals(ex.getErrorCode())) {
                throw ex;
            }
            return catalogPort.refreshModelsIfDue(codingAgent)
                    .map(models -> resolve(flow, models, requestedModel, explicitConfirmation))
                    .orElseThrow(() -> ex);
        }
    }

    public RunModelResolution resolve(
            FlowModel flow,
            List<AcpModelInfo> availableModels,
            String requestedModel,
            boolean explicitConfirmation
    ) {
        List<AcpModelInfo> validModels = validModels(availableModels);
        if (validModels.isEmpty()) {
            throw RunModelException.catalogEmpty();
        }
        Set<String> availableModelIds = validModels.stream()
                .map(AcpModelInfo::modelId)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        String selectedModel = TextUtil.trimToNull(requestedModel);
        if (selectedModel == null) {
            selectedModel = resolveDefaultModel(availableModelIds, validModels);
        }
        if (!availableModelIds.contains(selectedModel)) {
            throw RunModelException.modelUnavailable(selectedModel);
        }

        FlowModel resolvedFlow = objectMapper.convertValue(flow, FlowModel.class);
        List<String> defaultedNodeIds = new ArrayList<>();
        List<RunModelResolution.ModelReplacement> replacements = new ArrayList<>();
        List<NodeModel> nodes = resolvedFlow.getNodes() == null ? List.of() : resolvedFlow.getNodes();
        for (NodeModel node : nodes) {
            if (!isAiNode(node)) {
                continue;
            }
            String configuredModel = TextUtil.trimToNull(node.getModel());
            if (configuredModel == null) {
                node.setModel(selectedModel);
                defaultedNodeIds.add(node.getId());
            } else if (!availableModelIds.contains(configuredModel)) {
                node.setModel(selectedModel);
                replacements.add(new RunModelResolution.ModelReplacement(
                        node.getId(),
                        configuredModel,
                        selectedModel
                ));
            }
        }
        RunModelResolution.Confirmation confirmation = replacements.isEmpty()
                ? RunModelResolution.Confirmation.NOT_REQUIRED
                : explicitConfirmation
                ? RunModelResolution.Confirmation.EXPLICIT
                : RunModelResolution.Confirmation.IMPLICIT;
        return new RunModelResolution(
                resolvedFlow,
                validModels,
                selectedModel,
                defaultedNodeIds,
                replacements,
                confirmation
        );
    }

    void lockConfirmedCatalogSettings(CatalogModels prepared) {
        catalogPort.lockSettingsForConfirmation(prepared);
    }

    void lockConfirmedCatalogSnapshot(CatalogModels prepared) {
        catalogPort.lockSnapshotForConfirmation(prepared);
    }

    public RunModelResolution confirmReplacements(
            RunModelResolution resolution,
            List<RunModelReplacementEntry> confirmedReplacements
    ) {
        Set<ReplacementKey> actual = resolution.replacements().stream()
                .filter(java.util.Objects::nonNull)
                .map(item -> new ReplacementKey(item.nodeId(), item.configuredModel(), item.effectiveModel()))
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        Set<ReplacementKey> confirmed = confirmedReplacementSet(confirmedReplacements);
        if (!actual.equals(confirmed)) {
            throw RunModelException.confirmationStale();
        }
        return actual.isEmpty()
                ? resolution.withConfirmation(RunModelResolution.Confirmation.NOT_REQUIRED)
                : resolution.withConfirmation(RunModelResolution.Confirmation.EXPLICIT);
    }

    private Set<ReplacementKey> confirmedReplacementSet(
            List<RunModelReplacementEntry> replacements
    ) {
        if (replacements == null || replacements.isEmpty()) {
            return Set.of();
        }
        return replacements.stream()
                .filter(java.util.Objects::nonNull)
                .map(item -> new ReplacementKey(item.nodeId(), item.configuredModel(), item.effectiveModel()))
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    private record ReplacementKey(String nodeId, String configuredModel, String effectiveModel) {
    }

    private String resolveDefaultModel(Set<String> availableModelIds, List<AcpModelInfo> validModels) {
        String configuredDefault = settings.defaultCodingModel();
        if (configuredDefault != null) {
            if (availableModelIds.contains(configuredDefault)) {
                return configuredDefault;
            }
            log.warn("default_coding_model '{}' is not in the agent catalog, falling back to first model", configuredDefault);
        }
        return validModels.getFirst().modelId();
    }

    private List<AcpModelInfo> validModels(List<AcpModelInfo> availableModels) {
        Map<String, AcpModelInfo> byId = new LinkedHashMap<>();
        if (availableModels == null) {
            return List.of();
        }
        for (AcpModelInfo model : availableModels) {
            if (model == null) {
                continue;
            }
            String modelId = TextUtil.trimToNull(model.modelId());
            if (modelId != null) {
                byId.putIfAbsent(modelId, new AcpModelInfo(modelId, model.name(), model.description()));
            }
        }
        return List.copyOf(byId.values());
    }

    private boolean isAiNode(NodeModel node) {
        if (node == null) {
            return false;
        }
        String kind = TextUtil.trimToNull(node.getNodeKind());
        if (kind == null) {
            kind = TextUtil.trimToNull(node.getType());
        }
        return "ai".equalsIgnoreCase(kind);
    }
}
