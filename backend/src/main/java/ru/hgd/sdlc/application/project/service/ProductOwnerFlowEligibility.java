package ru.hgd.sdlc.application.project.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.service.FlowEnvironmentService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

@Service
public class ProductOwnerFlowEligibility {
    private final WorkflowRepository workflows;
    private final CatalogContentResolver contentResolver;
    private final FlowYamlParser parser;
    private final SettingsService settings;
    private final FlowEnvironmentService flowEnvironmentService;

    public ProductOwnerFlowEligibility(WorkflowRepository workflows, CatalogContentResolver contentResolver,
            FlowYamlParser parser, SettingsService settings, FlowEnvironmentService flowEnvironmentService) {
        this.workflows = workflows;
        this.contentResolver = contentResolver;
        this.parser = parser;
        this.settings = settings;
        this.flowEnvironmentService = flowEnvironmentService;
    }

    public FlowModel requireLaunchable(String canonicalName) {
        var flow = workflows.findFirstByCanonicalName(canonicalName)
                .orElseThrow(() -> new ValidationException("Flow not found: " + canonicalName));
        if (flow.getStatus() != FlowStatus.PUBLISHED) {
            throw new ValidationException("Flow is not published: " + canonicalName);
        }
        if (flow.getLifecycleStatus() != null && flow.getLifecycleStatus() != FlowLifecycleStatus.ACTIVE) {
            throw new ValidationException("Flow is not active: " + canonicalName);
        }
        String currentAgent = TextUtil.normalize(settings.getRuntimeSettings().codingAgent());
        if (!TextUtil.normalize(flow.getCodingAgent()).equals(currentAgent)) {
            throw new ValidationException("Flow coding agent is incompatible with current runtime: " + canonicalName);
        }
        FlowModel model = parser.parse(contentResolver.resolveFlowYaml(flow));
        if (model.isMultirepositoryEnabled()) {
            throw new ValidationException("Multirepository flow cannot be launched by product owner: " + canonicalName);
        }
        if (!flowEnvironmentService.collectRequiredEnvVars(model).isEmpty()) {
            throw new ValidationException("Flow requires environment variables: " + canonicalName);
        }
        return model;
    }
}
