package ru.hgd.sdlc.adapters.rest.publication;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.adapters.rest.catalog.rule.RuleResponse;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillResponse;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentResponse;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowResponse;
import ru.hgd.sdlc.application.publication.port.in.PublicationCommandUseCase;
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/publications")
public class PublicationController {
    private final PublicationQueryUseCase publicationQueryUseCase;
    private final PublicationCommandUseCase publicationCommandUseCase;
    private final FlowYamlParser flowYamlParser;
    private final PublicationRestMapper mapper;
    private final AuthorizationService authorizationService;

    public PublicationController(
            PublicationQueryUseCase publicationQueryUseCase,
            PublicationCommandUseCase publicationCommandUseCase,
            FlowYamlParser flowYamlParser,
            PublicationRestMapper mapper,
            AuthorizationService authorizationService
    ) {
        this.publicationQueryUseCase = publicationQueryUseCase;
        this.publicationCommandUseCase = publicationCommandUseCase;
        this.flowYamlParser = flowYamlParser;
        this.mapper = mapper;
        this.authorizationService = authorizationService;
    }

    @GetMapping("/requests")
    public List<PublicationRequestResponse> requests(
            @RequestParam(required = false) String status,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        return mapper.toRequestResponses(publicationQueryUseCase.listRequests(status));
    }

    @GetMapping("/jobs")
    public List<PublicationJobResponse> jobs(
            @RequestParam(required = false) String status,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        return mapper.toJobResponses(publicationQueryUseCase.listJobs(status));
    }

    @GetMapping("/requests/{requestId}/jobs")
    public List<PublicationJobResponse> jobsByRequest(
            @PathVariable UUID requestId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        return mapper.toJobResponses(publicationQueryUseCase.jobsByRequest(requestId));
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

    @PostMapping("/rules/{ruleId}/versions/{version}/approve")
    public RuleResponse approveRule(
            @PathVariable String ruleId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        RuleVersion updated = publicationCommandUseCase.approveRulePublication(ruleId, version, user);
        return mapper.toRuleResponse(updated);
    }

    @PostMapping("/rules/{ruleId}/versions/{version}/reject")
    public RuleResponse rejectRule(
            @PathVariable String ruleId,
            @PathVariable String version,
            @AuthenticationPrincipal User user,
            @RequestBody(required = false) RejectRequest request
    ) {
        authorizationService.requirePublicationAccess(user);
        RuleVersion updated = publicationCommandUseCase.rejectRulePublication(
                ruleId,
                version,
                user,
                request == null ? null : request.reason()
        );
        return mapper.toRuleResponse(updated);
    }

    @PostMapping("/rules/{ruleId}/versions/{version}/retry")
    public RuleResponse retryRule(
            @PathVariable String ruleId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        RuleVersion updated = publicationCommandUseCase.retryRulePublication(ruleId, version, user);
        return mapper.toRuleResponse(updated);
    }

    @PostMapping("/flows/{flowId}/versions/{version}/approve")
    public FlowResponse approveFlow(
            @PathVariable String flowId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        FlowVersion updated = publicationCommandUseCase.approveFlowPublication(flowId, version, user);
        return mapper.toFlowResponse(updated, flowYamlParser);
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

    public record PublicationRequestResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("entity_type") String entityType,
            @JsonProperty("entity_id") String entityId,
            @JsonProperty("version") String version,
            @JsonProperty("canonical_name") String canonicalName,
            @JsonProperty("author") String author,
            @JsonProperty("status") String status,
            @JsonProperty("approval_count") int approvalCount,
            @JsonProperty("required_approvals") int requiredApprovals,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("last_error") String lastError
    ) {
        static PublicationRequestResponse from(PublicationRequest request) {
            return new PublicationRequestResponse(
                    request.getId(),
                    request.getEntityType() == null ? null : request.getEntityType().name().toLowerCase(),
                    request.getEntityId(),
                    request.getVersion(),
                    request.getCanonicalName(),
                    request.getAuthor(),
                    request.getStatus() == null ? null : request.getStatus().name().toLowerCase(),
                    request.getApprovalCount(),
                    request.getRequiredApprovals(),
                    request.getCreatedAt(),
                    request.getUpdatedAt(),
                    request.getLastError()
            );
        }
    }

    public record PublicationJobResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("request_id") UUID requestId,
            @JsonProperty("entity_type") String entityType,
            @JsonProperty("entity_id") String entityId,
            @JsonProperty("version") String version,
            @JsonProperty("status") String status,
            @JsonProperty("step") String step,
            @JsonProperty("attempt_no") int attemptNo,
            @JsonProperty("branch_name") String branchName,
            @JsonProperty("pr_url") String prUrl,
            @JsonProperty("pr_number") Integer prNumber,
            @JsonProperty("commit_sha") String commitSha,
            @JsonProperty("error") String error,
            @JsonProperty("started_at") Instant startedAt,
            @JsonProperty("finished_at") Instant finishedAt,
            @JsonProperty("created_at") Instant createdAt
    ) {
        static PublicationJobResponse from(PublicationJob job) {
            return new PublicationJobResponse(
                    job.getId(),
                    job.getRequestId(),
                    job.getEntityType() == null ? null : job.getEntityType().name().toLowerCase(),
                    job.getEntityId(),
                    job.getVersion(),
                    job.getStatus() == null ? null : job.getStatus().name().toLowerCase(),
                    job.getStep(),
                    job.getAttemptNo(),
                    job.getBranchName(),
                    job.getPrUrl(),
                    job.getPrNumber(),
                    job.getCommitSha(),
                    job.getError(),
                    job.getStartedAt(),
                    job.getFinishedAt(),
                    job.getCreatedAt()
            );
        }
    }
}
