package ru.hgd.sdlc.application.project.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.project.port.out.LaunchProfileDependencies;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;

import java.util.Locale;
import java.util.Optional;

/** Control-plane composition of Catalog, Integration and Orchestration capabilities. */
@Component
public class LaunchProfileDependenciesBridge implements LaunchProfileDependencies {
    private final WorkflowRepository workflows;
    private final ExternalAdapterConfigRepository adapters;
    private final ProductOwnerFlowEligibility eligibility;
    private final ExternalGateBindingService gates;

    public LaunchProfileDependenciesBridge(WorkflowRepository workflows, ExternalAdapterConfigRepository adapters,
                                           ProductOwnerFlowEligibility eligibility, ExternalGateBindingService gates) {
        this.workflows = workflows;
        this.adapters = adapters;
        this.eligibility = eligibility;
        this.gates = gates;
    }

    @Override
    public FlowAvailability flowAvailability(String canonicalName) {
        var flow = workflows.findFirstByCanonicalName(canonicalName).orElse(null);
        if (flow == null) return FlowAvailability.MISSING;
        if (flow.getStatus() != FlowStatus.PUBLISHED) return FlowAvailability.UNPUBLISHED;
        if (flow.getLifecycleStatus() != null && flow.getLifecycleStatus() != FlowLifecycleStatus.ACTIVE) {
            return FlowAvailability.RETIRED;
        }
        return FlowAvailability.OK;
    }

    @Override
    public Optional<AdapterView> findAdapter(String adapterId) {
        return adapters.findById(adapterId).map(adapter -> new AdapterView(adapter.getId(), adapter.getProjectId(),
                adapter.getDisplayName(), adapter.getStatus() == ExternalAdapterStatus.ACTIVE));
    }

    @Override
    public BindingCheck requireProductOwnerFlow(String canonicalName) {
        var model = eligibility.requireLaunchable(canonicalName);
        return (projectId, bindings) -> gates.validateBindingPossible(projectId, model, bindings);
    }

    @Override
    public String normalizePublishMode(String value) {
        return RunPublishMode.fromApiValue(value).apiValue();
    }

    @Override
    public String normalizeGateMode(String value) {
        return RunGateMode.fromApiValue(value).name().toLowerCase(Locale.ROOT);
    }
}
