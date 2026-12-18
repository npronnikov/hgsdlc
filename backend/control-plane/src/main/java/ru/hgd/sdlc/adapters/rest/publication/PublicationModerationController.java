package ru.hgd.sdlc.adapters.rest.publication;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillResponse;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentResponse;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowResponse;
import ru.hgd.sdlc.application.publication.port.in.PublicationModerationUseCase;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;


@RestController
@RequestMapping("/api/publications")
public class PublicationModerationController {
    private final PublicationModerationUseCase moderation;
    private final FlowYamlParser flowYamlParser;
    private final PublicationRestMapper mapper;
    private final AuthorizationService authorizationService;

    public PublicationModerationController(
            PublicationModerationUseCase moderation,
            FlowYamlParser flowYamlParser,
            PublicationRestMapper mapper,
            AuthorizationService authorizationService
    ) {
        this.moderation = moderation;
        this.flowYamlParser = flowYamlParser;
        this.mapper = mapper;
        this.authorizationService = authorizationService;
    }

    @PostMapping("/skills/{skillId}/versions/{version}/reject")
    public SkillResponse rejectSkill(
            @PathVariable String skillId,
            @PathVariable String version,
            @AuthenticationPrincipal User user,
            @RequestBody(required = false) RejectRequest request
    ) {
        authorizationService.requirePublicationAccess(user);
        SkillVersion updated = moderation.rejectSkillPublication(
                skillId,
                version,
                user,
                request == null ? null : request.reason()
        );
        return mapper.toSkillResponse(updated);
    }

    // Withdraw доступен автору заявки, поэтому без requirePublicationAccess —
    // права проверяет PublicationModerationService (автор или аппрувер).
    @PostMapping("/skills/{skillId}/versions/{version}/withdraw")
    public SkillResponse withdrawSkill(
            @PathVariable String skillId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        SkillVersion updated = moderation.withdrawSkillPublication(skillId, version, user);
        return mapper.toSkillResponse(updated);
    }

    @PostMapping("/subagents/{subagentId}/versions/{version}/reject")
    public SubagentResponse rejectSubagent(
            @PathVariable String subagentId,
            @PathVariable String version,
            @AuthenticationPrincipal User user,
            @RequestBody(required = false) RejectRequest request
    ) {
        authorizationService.requirePublicationAccess(user);
        SubagentVersion updated = moderation.rejectSubagentPublication(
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
        SubagentVersion updated = moderation.withdrawSubagentPublication(subagentId, version, user);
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
        FlowVersion updated = moderation.rejectFlowPublication(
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
        FlowVersion updated = moderation.withdrawFlowPublication(flowId, version, user);
        return mapper.toFlowResponse(updated, flowYamlParser);
    }

    public record RejectRequest(
            @JsonProperty("reason") String reason
    ) {}
}
