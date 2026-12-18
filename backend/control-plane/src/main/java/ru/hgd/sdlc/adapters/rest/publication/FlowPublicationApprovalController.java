package ru.hgd.sdlc.adapters.rest.publication;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowResponse;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.publication.port.in.ApproveFlowPublicationUseCase;
import ru.hgd.sdlc.domain.auth.User;

@RestController
@RequestMapping("/api/publications")
public class FlowPublicationApprovalController {
    private final ApproveFlowPublicationUseCase approval;
    private final FlowYamlParser flowYamlParser;
    private final AuthorizationService authorizationService;

    public FlowPublicationApprovalController(ApproveFlowPublicationUseCase approval, FlowYamlParser flowYamlParser,
            AuthorizationService authorizationService) {
        this.approval = approval;
        this.flowYamlParser = flowYamlParser;
        this.authorizationService = authorizationService;
    }

    @PostMapping("/flows/{flowId}/versions/{version}/approve")
    public FlowResponse approveFlow(@PathVariable String flowId, @PathVariable String version,
            @AuthenticationPrincipal User user) {
        authorizationService.requirePublicationAccess(user);
        var updated = approval.approveFlowPublication(flowId, version, user);
        return FlowResponse.from(updated, flowYamlParser.parse(updated.getFlowYaml()));
    }
}
