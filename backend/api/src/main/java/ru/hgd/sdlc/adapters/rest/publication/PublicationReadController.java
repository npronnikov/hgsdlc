package ru.hgd.sdlc.adapters.rest.publication;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/publications")
public class PublicationReadController {
    private final PublicationQueryUseCase publicationQueries;
    private final AuthorizationService authorizationService;

    public PublicationReadController(PublicationQueryUseCase publicationQueries, AuthorizationService authorizationService) {
        this.publicationQueries = publicationQueries;
        this.authorizationService = authorizationService;
    }

    @GetMapping("/requests")
    public List<PublicationRequestResponse> requests(
            @RequestParam(required = false) String status,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        return publicationQueries.listRequests(status).stream().map(PublicationRequestResponse::from).toList();
    }

    @GetMapping("/jobs")
    public List<PublicationJobResponse> jobs(
            @RequestParam(required = false) String status,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        return publicationQueries.listJobs(status).stream().map(PublicationJobResponse::from).toList();
    }

    @GetMapping("/requests/{requestId}/jobs")
    public List<PublicationJobResponse> jobsByRequest(
            @PathVariable UUID requestId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requirePublicationAccess(user);
        return publicationQueries.jobsByRequest(requestId).stream().map(PublicationJobResponse::from).toList();
    }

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
