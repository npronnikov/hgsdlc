package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.StoredCatalogContent;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * Preflight внешних гейтов перед запуском: для каждого external_gate-узла флоу
 * сообщает, есть ли ACTIVE-адаптер и требуется ли явный выбор пользователя
 * (аналог model-preflight для late binding-а моделей).
 */
public class ExternalGatePreflightService {

    public record AdapterOption(String id, String displayName, List<String> referencedEnvKeys,
                                List<String> parameterLocations) {
        public AdapterOption(String id, String displayName) { this(id, displayName, List.of(), List.of()); }
    }

    public record NodePreflight(
            String nodeId,
            String adapterType,
            String status,
            List<AdapterOption> activeAdapters
    ) {
    }

    private final WorkflowRepository flowVersionRepository;
    private final ObjectProvider<LegacyRunPreparation> legacyPreparation;
    private final FlowYamlParser flowYamlParser;
    private final ExternalAdapterConfigRepository adapterConfigRepository;
    private final AuthorizationService authorizationService;
    private final ExternalGateRequestParameterService requestParameters;

    public ExternalGatePreflightService(
            WorkflowRepository flowVersionRepository,
            ObjectProvider<LegacyRunPreparation> legacyPreparation,
            FlowYamlParser flowYamlParser,
            ExternalAdapterConfigRepository adapterConfigRepository,
            AuthorizationService authorizationService,
            ExternalGateRequestParameterService requestParameters
    ) {
        this.flowVersionRepository = flowVersionRepository;
        this.legacyPreparation = legacyPreparation;
        this.flowYamlParser = flowYamlParser;
        this.adapterConfigRepository = adapterConfigRepository;
        this.authorizationService = authorizationService;
        this.requestParameters = requestParameters;
    }

    /**
     * status: ok (один ACTIVE) | choice_required (>1) | missing (0) — в команде проекта.
     * Авторизация и guard'ы как у model-preflight (requireLaunchFromRunConsole +
     * archived-проект + published-флоу): список адаптеров команды видят только те,
     * кто вправе запускать раны этого проекта, и только для реального запуска.
     */
    public List<NodePreflight> preflight(String flowCanonicalName, java.util.UUID projectId, User user) {
        return preflight(flowCanonicalName, projectId, false, user);
    }

    public List<NodePreflight> preflight(String flowCanonicalName, java.util.UUID projectId,
            boolean debugMode, User user) {
        if (projectId == null) {
            throw new ru.hgd.sdlc.domain.shared.ValidationException("project_id is required");
        }
        ru.hgd.sdlc.domain.project.Project project =
                authorizationService.requireLaunchFromRunConsole(projectId, user);
        if (project.getStatus() != ru.hgd.sdlc.domain.project.ProjectStatus.ACTIVE) {
            throw new ru.hgd.sdlc.domain.shared.ValidationException(
                    "Project is archived and cannot be launched: " + projectId);
        }
        var flowVersion = flowVersionRepository.findFirstByCanonicalName(flowCanonicalName)
                .orElseThrow(() -> new ru.hgd.sdlc.domain.shared.ValidationException(
                        "Flow not found: " + flowCanonicalName));
        if (flowVersion.getStatus() != ru.hgd.sdlc.domain.catalog.workflow.FlowStatus.PUBLISHED
                && !(debugMode && flowVersion.getStatus() == ru.hgd.sdlc.domain.catalog.workflow.FlowStatus.DRAFT)) {
            throw new ru.hgd.sdlc.domain.shared.ValidationException(
                    "Flow is not published: " + flowCanonicalName);
        }
        if (flowVersion.getLifecycleStatus() != null
                && flowVersion.getLifecycleStatus() != ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus.ACTIVE) {
            throw new ru.hgd.sdlc.domain.shared.ValidationException(
                    "Flow is not active: " + flowCanonicalName);
        }
        var legacy = legacyPreparation.getIfAvailable();
        String flowYaml = legacy == null
                ? StoredCatalogContent.resolveFlowYaml(flowVersion) : legacy.resolveFlowYaml(flowVersion);
        FlowModel flowModel = flowYamlParser.parse(flowYaml);
        List<NodePreflight> result = new ArrayList<>();
        if (flowModel == null || flowModel.getNodes() == null) {
            return result;
        }
        for (NodeModel node : flowModel.getNodes()) {
            if (node == null) {
                continue;
            }
            String kind = node.getNodeKind() != null ? node.getNodeKind() : node.getType();
            if (!NodeKind.EXTERNAL_GATE.equals(kind)) {
                continue;
            }
            String providerType = node.getAdapterType() == null ? "" : node.getAdapterType().trim().toLowerCase();
            List<ExternalAdapterConfigEntity> active = providerType.isEmpty()
                    ? List.of()
                    : adapterConfigRepository.findActiveByProjectIdAndProviderType(projectId, providerType);
            String status = active.isEmpty() ? "missing" : active.size() > 1 ? "choice_required" : "ok";
            List<AdapterOption> options = active.stream()
                    .map(adapter -> new AdapterOption(adapter.getId(), adapter.getDisplayName(),
                            requestParameters.referencedEnvironment(adapter),
                            List.of("body", "header", "query")))
                    .toList();
            result.add(new NodePreflight(node.getId(), providerType, status, options));
        }
        return result;
    }
}
