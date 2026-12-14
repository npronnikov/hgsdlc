package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.StoredCatalogContent;
import ru.hgd.sdlc.application.execution.command.RunModelPreflightCommand;
import ru.hgd.sdlc.application.execution.model.RunModelResolution;
import ru.hgd.sdlc.application.execution.port.in.RunModelPreflightUseCase;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.result.RunModelPreflightResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

public class RunModelPreflightService implements RunModelPreflightUseCase {
    private final AuthorizationService authorizationService;
    private final WorkflowRepository workflowRepository;
    private final ObjectProvider<LegacyRunPreparation> legacyPreparation;
    private final FlowYamlParser flowYamlParser;
    private final RunModelResolutionService runModelResolutionService;

    public RunModelPreflightService(
            AuthorizationService authorizationService,
            WorkflowRepository workflowRepository,
            ObjectProvider<LegacyRunPreparation> legacyPreparation,
            FlowYamlParser flowYamlParser,
            RunModelResolutionService runModelResolutionService
    ) {
        this.authorizationService = authorizationService;
        this.workflowRepository = workflowRepository;
        this.legacyPreparation = legacyPreparation;
        this.flowYamlParser = flowYamlParser;
        this.runModelResolutionService = runModelResolutionService;
    }

    @Override
    public RunModelPreflightResult preflight(RunModelPreflightCommand command, User user) {
        if (command == null || command.projectId() == null) {
            throw new ValidationException("project_id is required");
        }
        if (command.flowCanonicalName() == null || command.flowCanonicalName().isBlank()) {
            throw new ValidationException("flow_canonical_name is required");
        }
        var project = authorizationService.requireLaunchFromRunConsole(command.projectId(), user);
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw new ValidationException("Project is archived and cannot be launched: " + command.projectId());
        }
        FlowVersion flow = workflowRepository.findFirstByCanonicalName(command.flowCanonicalName())
                .orElseThrow(() -> new NotFoundException("Flow not found: " + command.flowCanonicalName()));
        if (flow.getStatus() != FlowStatus.PUBLISHED
                && !(command.debugMode() && flow.getStatus() == FlowStatus.DRAFT)) {
            throw new ValidationException("Flow is not published: " + command.flowCanonicalName());
        }
        if (flow.getLifecycleStatus() != null && flow.getLifecycleStatus() != FlowLifecycleStatus.ACTIVE) {
            throw new ValidationException("Flow is deprecated and cannot be launched: " + command.flowCanonicalName());
        }
        var legacy = legacyPreparation.getIfAvailable();
        String flowYaml = legacy == null ? StoredCatalogContent.resolveFlowYaml(flow) : legacy.resolveFlowYaml(flow);
        FlowModel model = flowYamlParser.parse(flowYaml);
        model.setCodingAgent(flow.getCodingAgent());
        RunModelResolution resolution = runModelResolutionService.resolve(
                model,
                flow.getCodingAgent(),
                command.selectedModel(),
                false
        );
        return RunModelPreflightResult.from(resolution);
    }
}
