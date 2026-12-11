package ru.hgd.sdlc.application.project.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.StoredCatalogContent;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Optional;

@Service
public class ProductOwnerFlowEligibility {
    private final WorkflowRepository workflows;
    private final Optional<LegacyRunPreparation> legacy;
    private final FlowYamlParser parser;
    private final SettingsService settings;
    private final AiInstructionEnvVarScanner envScanner;

    public ProductOwnerFlowEligibility(WorkflowRepository workflows, Optional<LegacyRunPreparation> legacy,
            FlowYamlParser parser, SettingsService settings, AiInstructionEnvVarScanner envScanner) {
        this.workflows = workflows;
        this.legacy = legacy;
        this.parser = parser;
        this.settings = settings;
        this.envScanner = envScanner;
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
        String yaml = legacy.map(preparation -> preparation.resolveFlowYaml(flow))
                .orElseGet(() -> StoredCatalogContent.resolveFlowYaml(flow));
        FlowModel model = parser.parse(yaml);
        if (model.isMultirepositoryEnabled()) {
            throw new ValidationException("Multirepository flow cannot be launched by product owner: " + canonicalName);
        }
        if (!envScanner.collectRequiredEnvVars(model).isEmpty()) {
            throw new ValidationException("Flow requires environment variables: " + canonicalName);
        }
        return model;
    }
}
