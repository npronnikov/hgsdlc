package ru.hgd.sdlc.application.publication;

import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.publication.port.in.ApproveFlowPublicationUseCase;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.CatalogOwnerUnavailableException;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

public class DatabaseFlowPublicationApproval implements ApproveFlowPublicationUseCase {
    private final PublicationRepository publications;
    private final WorkflowRepository workflows;
    private final FlowYamlParser flowYamlParser;
    private final FlowApprovalTransactions transactions;

    public DatabaseFlowPublicationApproval(PublicationRepository publications, WorkflowRepository workflows,
            FlowYamlParser flowYamlParser, FlowApprovalTransactions transactions) {
        this.publications = publications;
        this.workflows = workflows;
        this.flowYamlParser = flowYamlParser;
        this.transactions = transactions;
    }

    @Override
    public FlowVersion approveFlowPublication(String flowId, String version, User approver) {
        PublicationRequestService.requireApprover(approver);
        var request = publications.findRequestByEntityTypeAndEntityIdAndVersion(PublicationEntityType.FLOW, flowId, version)
                .orElseThrow(() -> new NotFoundException("Publication request not found for flow: " + flowId + "@" + version));
        var flow = workflows.findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));
        flowYamlParser.parse(flow.getFlowYaml());
        if (!PublicationRequestService.isTeamScope(flow.getScope())) {
            throw new CatalogOwnerUnavailableException();
        }
        String actor = transactions.approve(request, approver);
        var job = transactions.startTeam(flow, request, actor);
        try {
            job.beginDatabaseFinalize();
            publications.saveJob(job);
            return transactions.completeTeam(flow, request, job, actor);
        } catch (Exception failure) {
            String error = failure.getMessage() == null ? failure.toString() : failure.getMessage();
            transactions.failTeam(flow, request, job, error);
            throw new ValidationException("Publish failed: " + error);
        }
    }
}
