package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.StoredCatalogContent;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.port.in.RunMcpPreflightUseCase;
import ru.hgd.sdlc.application.execution.result.McpRefIssue;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

public class RunMcpPreflightService implements RunMcpPreflightUseCase {
    private final AuthorizationService authorizationService;
    private final WorkflowRepository workflowRepository;
    private final ObjectProvider<LegacyRunPreparation> legacyPreparation;
    private final FlowYamlParser flowYamlParser;
    private final McpRunSnapshotService mcpRunSnapshotService;

    public RunMcpPreflightService(AuthorizationService authorizationService,
            WorkflowRepository workflowRepository, ObjectProvider<LegacyRunPreparation> legacyPreparation,
            FlowYamlParser flowYamlParser, McpRunSnapshotService mcpRunSnapshotService) {
        this.authorizationService = authorizationService;
        this.workflowRepository = workflowRepository;
        this.legacyPreparation = legacyPreparation;
        this.flowYamlParser = flowYamlParser;
        this.mcpRunSnapshotService = mcpRunSnapshotService;
    }

    @Override
    public List<McpRefIssue> preflight(UUID projectId, String flowCanonicalName,
            boolean debugMode, User user) {
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        if (flowCanonicalName == null || flowCanonicalName.isBlank()) {
            throw new ValidationException("flow_canonical_name is required");
        }
        var project = authorizationService.requireLaunchFromRunConsole(projectId, user);
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw new ValidationException("Project is archived and cannot be launched: " + projectId);
        }
        var flow = workflowRepository.findFirstByCanonicalName(flowCanonicalName)
                .orElseThrow(() -> new NotFoundException("Flow not found: " + flowCanonicalName));
        if (flow.getStatus() != FlowStatus.PUBLISHED
                && !(debugMode && flow.getStatus() == FlowStatus.DRAFT)) {
            throw new ValidationException("Flow is not published: " + flowCanonicalName);
        }
        if (flow.getLifecycleStatus() != null && flow.getLifecycleStatus() != FlowLifecycleStatus.ACTIVE) {
            throw new ValidationException("Flow is deprecated and cannot be launched: " + flowCanonicalName);
        }
        var legacy = legacyPreparation.getIfAvailable();
        String flowYaml = legacy == null
                ? StoredCatalogContent.resolveFlowYaml(flow) : legacy.resolveFlowYaml(flow);
        var model = flowYamlParser.parse(flowYaml);
        return mcpRunSnapshotService.checkAvailability(projectId, model);
    }
}
