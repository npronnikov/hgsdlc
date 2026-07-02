package ru.hgd.sdlc.adapters.rest.benchmark;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.BenchmarkDiffService;
import ru.hgd.sdlc.application.benchmark.port.in.BenchmarkCommandUseCase;
import ru.hgd.sdlc.application.benchmark.port.in.BenchmarkQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.benchmark.BenchmarkCaseEntity;
import ru.hgd.sdlc.domain.benchmark.BenchmarkRunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/benchmark")
public class BenchmarkController {
    private final BenchmarkQueryUseCase benchmarkQueryUseCase;
    private final BenchmarkCommandUseCase benchmarkCommandUseCase;
    private final BenchmarkRestMapper mapper;
    private final AuthorizationService authorizationService;

    public BenchmarkController(
            BenchmarkQueryUseCase benchmarkQueryUseCase,
            BenchmarkCommandUseCase benchmarkCommandUseCase,
            BenchmarkRestMapper mapper,
            AuthorizationService authorizationService
    ) {
        this.benchmarkQueryUseCase = benchmarkQueryUseCase;
        this.benchmarkCommandUseCase = benchmarkCommandUseCase;
        this.mapper = mapper;
        this.authorizationService = authorizationService;
    }

    // --- Cases ---

    @PostMapping("/cases")
    public ResponseEntity<CaseResponse> createCase(
            @RequestBody CreateCaseRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireBenchmarkAccess(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        String actor = user != null ? user.getUsername() : "system";
        BenchmarkCaseEntity entity = benchmarkCommandUseCase.createCase(mapper.toCreateCaseCommand(request, actor));
        return ResponseEntity.status(HttpStatus.CREATED).body(CaseResponse.from(entity));
    }

    @DeleteMapping("/cases/{caseId}")
    public ResponseEntity<Void> deleteCase(@PathVariable UUID caseId, @AuthenticationPrincipal User user) {
        authorizationService.requireBenchmarkAccess(user);
        benchmarkCommandUseCase.deleteCase(mapper.toDeleteCaseCommand(caseId));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/cases")
    public List<CaseResponse> listCases(@AuthenticationPrincipal User user) {
        authorizationService.requireBenchmarkAccess(user);
        return benchmarkQueryUseCase.listCases().stream().map(CaseResponse::from).toList();
    }

    @GetMapping("/cases/{caseId}/runs")
    public List<RunResponse> listRunsByCase(@PathVariable UUID caseId, @AuthenticationPrincipal User user) {
        authorizationService.requireBenchmarkAccess(user);
        return benchmarkQueryUseCase.listRunsByCase(caseId).stream().map(RunResponse::from).toList();
    }

    // --- Runs ---

    @PostMapping("/runs")
    public ResponseEntity<RunResponse> startRun(
            @RequestBody StartRunRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireBenchmarkAccess(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        String actor = user != null ? user.getUsername() : "system";
        BenchmarkRunEntity entity = benchmarkCommandUseCase.startRun(mapper.toStartRunCommand(request, actor));
        return ResponseEntity.status(HttpStatus.CREATED).body(RunResponse.from(entity));
    }

    @PostMapping("/runs/{runId}/rerun")
    public ResponseEntity<RunResponse> rerunBenchmark(
            @PathVariable UUID runId,
            @RequestBody(required = false) RerunRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireBenchmarkAccess(user);
        String actor = user != null ? user.getUsername() : "system";
        RerunRequest req = request != null ? request : new RerunRequest(null, null, null, null, null);
        BenchmarkRunEntity entity = benchmarkCommandUseCase.rerun(mapper.toRerunCommand(runId, req, actor));
        return ResponseEntity.status(HttpStatus.CREATED).body(RunResponse.from(entity));
    }

    @GetMapping("/runs")
    public List<RunResponse> listAllRuns(@AuthenticationPrincipal User user) {
        authorizationService.requireBenchmarkAccess(user);
        return benchmarkQueryUseCase.listAllRuns().stream().map(RunResponse::from).toList();
    }

    @GetMapping("/runs/{runId}")
    public RunResponse getBenchmarkRun(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireBenchmarkAccess(user);
        return RunResponse.from(benchmarkQueryUseCase.getBenchmarkRun(runId));
    }

    @GetMapping("/runs/{runId}/file-comparison")
    public FileComparisonResponse getRunFileComparison(@PathVariable UUID runId, @AuthenticationPrincipal User user) {
        authorizationService.requireBenchmarkAccess(user);
        return mapper.toFileComparisonResponse(runId, benchmarkQueryUseCase.getRunFileComparison(runId));
    }

    @PostMapping("/runs/{runId}/verdict")
    public RunResponse submitVerdict(
            @PathVariable UUID runId,
            @RequestBody VerdictRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireBenchmarkAccess(user);
        if (request == null) {
            throw new ValidationException("Request body is required");
        }
        String actor = user != null ? user.getUsername() : "system";
        return RunResponse.from(benchmarkCommandUseCase.submitVerdict(mapper.toSubmitVerdictCommand(runId, request, actor)));
    }

    // --- Exception handlers ---
    // --- Records ---

    public record CreateCaseRequest(
            @JsonProperty("instruction") String instruction,
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("name") String name,
            @JsonProperty("artifact_type") String artifactType,
            @JsonProperty("artifact_id") String artifactId,
            @JsonProperty("artifact_type_b") String artifactTypeB,
            @JsonProperty("artifact_id_b") String artifactIdB
    ) {}

    public record StartRunRequest(
            @JsonProperty("case_id") UUID caseId,
            @JsonProperty("instruction_override") String instructionOverride,
            @JsonProperty("project_id_override") UUID projectIdOverride,
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("artifact_version_id_override") UUID artifactVersionIdOverride,
            @JsonProperty("artifact_version_id_b_override") UUID artifactVersionIdBOverride
    ) {}

    public record RerunRequest(
            @JsonProperty("instruction_override") String instructionOverride,
            @JsonProperty("project_id_override") UUID projectIdOverride,
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("artifact_version_id_override") UUID artifactVersionIdOverride,
            @JsonProperty("artifact_version_id_b_override") UUID artifactVersionIdBOverride
    ) {}

    public record VerdictRequest(
            @JsonProperty("verdict") String verdict,
            @JsonProperty("review_comment") String reviewComment,
            @JsonProperty("line_comments_json") String lineCommentsJson,
            @JsonProperty("decision_scores_json") String decisionScoresJson
    ) {}

    public record FileComparisonResponse(
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("files") List<FileComparisonItemResponse> files
    ) {}

    public record FileComparisonItemResponse(
            @JsonProperty("path") String path,
            @JsonProperty("status_a") String statusA,
            @JsonProperty("status_b") String statusB,
            @JsonProperty("content_a") String contentA,
            @JsonProperty("content_b") String contentB,
            @JsonProperty("exists_a") boolean existsA,
            @JsonProperty("exists_b") boolean existsB,
            @JsonProperty("binary_a") boolean binaryA,
            @JsonProperty("binary_b") boolean binaryB,
            @JsonProperty("truncated_a") boolean truncatedA,
            @JsonProperty("truncated_b") boolean truncatedB,
            @JsonProperty("size_bytes_a") long sizeBytesA,
            @JsonProperty("size_bytes_b") long sizeBytesB
    ) {
        static FileComparisonItemResponse from(BenchmarkDiffService.FileComparisonEntry entry) {
            return new FileComparisonItemResponse(
                    entry.path(),
                    entry.statusA(),
                    entry.statusB(),
                    entry.contentA(),
                    entry.contentB(),
                    entry.existsA(),
                    entry.existsB(),
                    entry.binaryA(),
                    entry.binaryB(),
                    entry.truncatedA(),
                    entry.truncatedB(),
                    entry.sizeBytesA(),
                    entry.sizeBytesB()
            );
        }
    }

    public record CaseResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("name") String name,
            @JsonProperty("instruction") String instruction,
            @JsonProperty("project_id") UUID projectId,
            @JsonProperty("artifact_type") String artifactType,
            @JsonProperty("artifact_id") String artifactId,
            @JsonProperty("artifact_type_b") String artifactTypeB,
            @JsonProperty("artifact_id_b") String artifactIdB,
            @JsonProperty("created_by") String createdBy,
            @JsonProperty("created_at") Instant createdAt
    ) {
        static CaseResponse from(BenchmarkCaseEntity e) {
            return new CaseResponse(e.getId(), e.getName(), e.getInstruction(), e.getProjectId(),
                    e.getArtifactType(), e.getArtifactId(), e.getArtifactBType(), e.getArtifactBId(),
                    e.getCreatedBy(), e.getCreatedAt());
        }
    }

    public record RunResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("case_id") UUID caseId,
            @JsonProperty("artifact_type") String artifactType,
            @JsonProperty("artifact_id") String artifactId,
            @JsonProperty("artifact_version_id") UUID artifactVersionId,
            @JsonProperty("artifact_type_b") String artifactTypeB,
            @JsonProperty("artifact_id_b") String artifactIdB,
            @JsonProperty("artifact_version_id_b") UUID artifactVersionIdB,
            @JsonProperty("coding_agent") String codingAgent,
            @JsonProperty("run_a_id") UUID runAId,
            @JsonProperty("run_b_id") UUID runBId,
            @JsonProperty("status") String status,
            @JsonProperty("human_verdict") String humanVerdict,
            @JsonProperty("review_comment") String reviewComment,
            @JsonProperty("line_comments_json") String lineCommentsJson,
            @JsonProperty("decision_scores_json") String decisionScoresJson,
            @JsonProperty("diff_a") String diffA,
            @JsonProperty("diff_b") String diffB,
            @JsonProperty("diff_of_diffs") String diffOfDiffs,
            @JsonProperty("created_by") String createdBy,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("completed_at") Instant completedAt,
            @JsonProperty("source_run_id") UUID sourceRunId,
            @JsonProperty("resource_version") long resourceVersion
    ) {
        static RunResponse from(BenchmarkRunEntity e) {
            return new RunResponse(
                    e.getId(),
                    e.getCaseId(),
                    e.getArtifactType() != null ? e.getArtifactType().name() : null,
                    e.getArtifactId(),
                    e.getArtifactVersionId(),
                    e.getArtifactBType() != null ? e.getArtifactBType().name() : null,
                    e.getArtifactBId(),
                    e.getArtifactBVersionId(),
                    e.getCodingAgent(),
                    e.getRunAId(),
                    e.getRunBId(),
                    e.getStatus() != null ? e.getStatus().name() : null,
                    e.getHumanVerdict() != null ? e.getHumanVerdict().name() : null,
                    e.getReviewComment(),
                    e.getLineCommentsJson(),
                    e.getDecisionScoresJson(),
                    e.getDiffA(),
                    e.getDiffB(),
                    e.getDiffOfDiffs(),
                    e.getCreatedBy(),
                    e.getCreatedAt(),
                    e.getCompletedAt(),
                    e.getSourceRunId(),
                    e.getResourceVersion()
            );
        }
    }
}
