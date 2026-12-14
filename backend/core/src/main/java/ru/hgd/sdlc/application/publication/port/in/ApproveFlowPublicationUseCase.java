package ru.hgd.sdlc.application.publication.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

public interface ApproveFlowPublicationUseCase {
    FlowVersion approveFlowPublication(String flowId, String version, User approver);
}
