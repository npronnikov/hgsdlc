package ru.hgd.sdlc.adapters.rest.publication;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillResponse;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentResponse;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowResponse;
import ru.hgd.sdlc.application.publication.port.in.PublicationCommandUseCase;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;


@RestController
@RequestMapping("/api/publications")
public class PublicationController {
    private final PublicationCommandUseCase publicationCommandUseCase;
    private final FlowYamlParser flowYamlParser;
    private final PublicationRestMapper mapper;
    private final AuthorizationService authorizationService;

    public PublicationController(
            PublicationCommandUseCase publicationCommandUseCase,
            FlowYamlParser flowYamlParser,
            PublicationRestMapper mapper,
            AuthorizationService authorizationService
    ) {
        this.publicationCommandUseCase = publicationCommandUseCase;
        this.flowYamlParser = flowYamlParser;
        this.mapper = mapper;
        this.authorizationService = authorizationService;
    }

    @PostMapping("/skills/{skillId}/versions/{version}/approve")
    public SkillResponse approveSkill(
            @PathVariable String skillId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        SkillVersion updated = publicationCommandUseCase.approveSkillPublication(skillId, version, user);
        return mapper.toSkillResponse(updated);
    }

    @PostMapping("/skills/{skillId}/versions/{version}/reject")
    public SkillResponse rejectSkill(
            @PathVariable String skillId,
            @PathVariable String version,
            @AuthenticationPrincipal User user,
            @RequestBody(required = false) RejectRequest request
    ) {
        authorizationService.requirePublicationAccess(user);
        SkillVersion updated = publicationCommandUseCase.rejectSkillPublication(
                skillId,
                version,
                user,
                request == null ? null : request.reason()
        );
        return mapper.toSkillResponse(updated);
    }

    // Withdraw доступен автору заявки, поэтому без requirePublicationAccess —
    // права проверяет PublicationService (автор или аппрувер).
    @PostMapping("/skills/{skillId}/versions/{version}/withdraw")
    public SkillResponse withdrawSkill(
            @PathVariable String skillId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        SkillVersion updated = publicationCommandUseCase.withdrawSkillPublication(skillId, version, user);
        return mapper.toSkillResponse(updated);
    }

    @PostMapping("/skills/{skillId}/versions/{version}/retry")
    public SkillResponse retrySkill(
            @PathVariable String skillId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        SkillVersion updated = publicationCommandUseCase.retrySkillPublication(skillId, version, user);
        return mapper.toSkillResponse(updated);
    }

    @PostMapping("/subagents/{subagentId}/versions/{version}/approve")
    public SubagentResponse approveSubagent(
            @PathVariable String subagentId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        SubagentVersion updated = publicationCommandUseCase.approveSubagentPublication(subagentId, version, user);
        return mapper.toSubagentResponse(updated);
    }

    @PostMapping("/subagents/{subagentId}/versions/{version}/reject")
    public SubagentResponse rejectSubagent(
            @PathVariable String subagentId,
            @PathVariable String version,
            @AuthenticationPrincipal User user,
            @RequestBody(required = false) RejectRequest request
    ) {
        authorizationService.requirePublicationAccess(user);
        SubagentVersion updated = publicationCommandUseCase.rejectSubagentPublication(
                subagentId,
                version,
                user,
                request == null ? null : request.reason()
        );
        return mapper.toSubagentResponse(updated);
    }

    @PostMapping("/subagents/{subagentId}/versions/{version}/withdraw")
    public SubagentResponse withdrawSubagent(
            @PathVariable String subagentId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        SubagentVersion updated = publicationCommandUseCase.withdrawSubagentPublication(subagentId, version, user);
        return mapper.toSubagentResponse(updated);
    }

    @PostMapping("/subagents/{subagentId}/versions/{version}/retry")
    public SubagentResponse retrySubagent(
            @PathVariable String subagentId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        SubagentVersion updated = publicationCommandUseCase.retrySubagentPublication(subagentId, version, user);
        return mapper.toSubagentResponse(updated);
    }
    @PostMapping("/flows/{flowId}/versions/{version}/reject")
    public FlowResponse rejectFlow(
            @PathVariable String flowId,
            @PathVariable String version,
            @AuthenticationPrincipal User user,
            @RequestBody(required = false) RejectRequest request
    ) {
        authorizationService.requirePublicationAccess(user);
        FlowVersion updated = publicationCommandUseCase.rejectFlowPublication(
                flowId,
                version,
                user,
                request == null ? null : request.reason()
        );
        return mapper.toFlowResponse(updated, flowYamlParser);
    }

    @PostMapping("/flows/{flowId}/versions/{version}/withdraw")
    public FlowResponse withdrawFlow(
            @PathVariable String flowId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        FlowVersion updated = publicationCommandUseCase.withdrawFlowPublication(flowId, version, user);
        return mapper.toFlowResponse(updated, flowYamlParser);
    }

    @PostMapping("/flows/{flowId}/versions/{version}/retry")
    public FlowResponse retryFlow(
            @PathVariable String flowId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        FlowVersion updated = publicationCommandUseCase.retryFlowPublication(flowId, version, user);
        return mapper.toFlowResponse(updated, flowYamlParser);
    }
    public record RejectRequest(
            @JsonProperty("reason") String reason
    ) {}
}
