package ru.hgd.sdlc.worker.http;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.worker.application.result.RunActionResult;
import ru.hgd.sdlc.worker.application.result.FileView;
import ru.hgd.sdlc.worker.application.command.CreateRunCommand;
import ru.hgd.sdlc.worker.application.port.in.ExecutionCommandPort;
import ru.hgd.sdlc.worker.application.port.in.ExecutionQueryPort;
import ru.hgd.sdlc.worker.application.port.in.WorkerLifecyclePort;
import ru.hgd.sdlc.worker.domain.GateReview;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Decision;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Submission;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.LabRunEntity.Flow;
import ru.hgd.sdlc.worker.domain.LabRunEntity.SessionMode;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;
import ru.hgd.sdlc.worker.infrastructure.LabBarriersAdapter;
import ru.hgd.sdlc.worker.application.port.out.ExecutionCheckpointPort.Point;

/**
 * REST response boundary. LabException is mapped by LabErrorHandlerAdapter.lab, invalid paths by
 * LabErrorHandlerAdapter.invalidPath. Spring MVC handles request-binding failures as HTTP 400.
 * Other unhandled failures reach Spring Boot's default HTTP 500 error response.
 */
@RestController
public class RunWorkerControllerAdapter {
    private final ExecutionCommandPort commands;
    private final ExecutionQueryPort queries;
    private final WorkerLifecyclePort lifecycle;
    private final LabBarriersAdapter barriers;
    private final RuntimeRestMapper mapper;

    public RunWorkerControllerAdapter(ExecutionCommandPort commands, ExecutionQueryPort queries,
                               WorkerLifecyclePort lifecycle,
                               LabBarriersAdapter barriers, RuntimeRestMapper mapper) {
        this.commands = commands;
        this.queries = queries;
        this.lifecycle = lifecycle;
        this.barriers = barriers;
        this.mapper = mapper;
    }

    /** Startup is reported by LabErrorHandlerAdapter.lab as HTTP 503 with an error message. */
    @GetMapping("/api/worker")
    WorkerStatusResponse worker() {
        var status = lifecycle.status();
        return new WorkerStatusResponse(status.workerId(), status.incarnation(), status.occupied());
    }

    /** A database failure reaches Spring Boot's default error handling and produces HTTP 500. */
    @GetMapping("/api/runs")
    List<RunResponse> list(@RequestParam(name = "limit", defaultValue = "20") int limit,
                           @RequestParam(name = "page", defaultValue = "0") int page,
                           @RequestParam(name = "size", required = false) Integer size,
                           @RequestParam(name = "project_id", required = false) UUID projectId,
                           @RequestParam(name = "created_by", required = false) String createdBy,
                           @RequestParam(name = "status", required = false) String status,
                           @RequestParam(name = "search", required = false) String search,
                           @RequestParam(name = "debug_mode", defaultValue = "false") boolean debugMode) {
        if (debugMode) return List.of();
        int pageSize = Math.clamp(size == null ? limit : size, 1, 200);
        String normalizedStatus = status == null || status.isBlank() ? null : status.strip().toUpperCase(Locale.ROOT);
        return queries.listRuns(projectId, createdBy, normalizedStatus, search, pageSize, (long) Math.max(page, 0) * pageSize)
                .stream().map(this::runResponse).toList();
    }

    /** A missing Run reaches LabErrorHandlerAdapter.lab and becomes HTTP 404 with an error message. */
    @GetMapping("/api/runs/{id}")
    RunResponse run(@PathVariable("id") UUID id) { return runResponse(queries.findRun(id)); }

    @GetMapping("/api/runs/{id}/gates/current")
    GateSummaryResponse currentGate(@PathVariable("id") UUID id) { return currentGate(queries.findRun(id)); }

    @GetMapping("/api/runs/{id}/gates")
    List<GateSummaryResponse> gates(@PathVariable("id") UUID id) {
        return queries.findRunGates(id).stream().map(mapper::toGateSummaryResponse).toList();
    }

    private RunResponse runResponse(LabRunEntity run) {
        return mapper.toRunResponse(run, currentGate(run));
    }

    private GateSummaryResponse currentGate(LabRunEntity run) {
        if (run.status() != LabRunEntity.Status.WAITING_GATE || run.gateId() == null) return null;
        return mapper.toGateSummaryResponse(queries.findGate(run.gateId()));
    }

    /**
     * LabErrorHandlerAdapter.lab возвращает HTTP 400 при ошибке валидации, 409 при конфликте ключей и 503 при отсутствии доступных воркеров.
     * При ошибке внутри транзакции запись Run и сохранение ответа откатываются. Сигнал воркеру отправляется после COMMIT.
     * При обрыве связи во время COMMIT исход может быть неизвестен. Повторите запрос с тем же ключом, чтобы прочитать сохранённый ответ.
     * Если сигнал потеряется, планировщик воркера-владельца подберёт Run из очереди.
     */
    @PostMapping({"/api/runs", "/api/projects/{projectId}/runs"})
    @ResponseStatus(HttpStatus.CREATED)
    RunCreateResponse create(@RequestHeader("X-Lab-Actor") String operatorName, @RequestHeader("Idempotency-Key") UUID key,
                             @PathVariable(name = "projectId", required = false) UUID projectId,
                             @RequestBody CreateRunRequest request) {
        if (request.publishMode() != null && !"branch".equals(request.publishMode())) {
            throw new LabException(400, "The lab supports publish_mode=branch");
        }
        if (request.gateMode() != null && !"require_all_gates".equals(request.gateMode())) {
            throw new LabException(400, "The lab supports gate_mode=require_all_gates");
        }
        if (Boolean.TRUE.equals(request.debugMode())) throw new LabException(400, "Debug Runs are unavailable in the lab");
        var command = new CreateRunCommand(projectId == null ? request.projectId() : projectId,
                request.featureRequest(), mapper.toSessionMode(request.aiSessionMode()), Flow.fromCanonicalName(request.flowCanonicalName()));
        RunActionResult created = commands.createRun(command, operatorName, key);
        if (created.status() == LabRunEntity.Status.CREATED) commands.dispatchStartRun(created.runId());
        return mapper.toRunCreateResponse(created, command);
    }

    /** A missing Run becomes HTTP 404 through LabErrorHandlerAdapter.lab. Delivery failures are retried by owner scans. */
    @PostMapping("/api/runs/{id}/wake")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void wake(@PathVariable("id") UUID id) {
        commands.requestWake(id);
    }

    /** Errors inside tx.stop trigger rollback. A missing Run returns HTTP 404. */
    @PostMapping("/api/runs/{id}/cancel")
    RunResponse stop(@PathVariable("id") UUID id, @RequestHeader("X-Lab-Actor") String operatorName) {
        return runResponse(commands.stop(id, operatorName));
    }

    /** Invalid states return HTTP 409. Each command returns the saved Run before the worker processes the wake. */
    @PostMapping("/api/runs/{id}/retry")
    RunResponse retry(@PathVariable("id") UUID id, @RequestHeader("X-Lab-Actor") String operatorName) {
        return runResponse(commands.retry(id, operatorName));
    }

    @PostMapping("/api/runs/{id}/recover")
    RunResponse recover(@PathVariable("id") UUID id, @RequestHeader("X-Lab-Actor") String operatorName) {
        return runResponse(commands.recover(id, operatorName));
    }

    @PostMapping("/api/runs/{id}/publish/retry")
    RunResponse retryPublish(@PathVariable("id") UUID id, @RequestHeader("X-Lab-Actor") String operatorName) {
        return runResponse(commands.retryPublish(id, operatorName));
    }

    /** A missing Gate becomes HTTP 404 through LabErrorHandlerAdapter.lab. */
    @GetMapping("/api/gates/{id}")
    GateSummaryResponse gate(@PathVariable("id") UUID id) { return mapper.toGateSummaryResponse(queries.findGate(id)); }

    /** Validation/version/key failures roll back and become HTTP 400/404/409 through LabErrorHandlerAdapter.lab. */
    @PostMapping("/api/gates/{id}/submit-input")
    GateActionResponse submitInput(@PathVariable("id") UUID id, @RequestHeader("X-Lab-Actor") String operatorName,
                                   @RequestHeader(name = "Idempotency-Key", required = false) UUID key,
                                   @RequestBody GateSubmitInputRequest request) {
        return decide(id, operatorName, key, mapper.toSubmitInput(request));
    }

    @PostMapping({"/api/gates/{id}/approve", "/api/runtime/gates/{id}/approve"})
    GateActionResponse approve(@PathVariable("id") UUID id, @RequestHeader("X-Lab-Actor") String operatorName,
                               @RequestHeader("Idempotency-Key") String key, @RequestBody GateApproveRequest request) {
        return decide(id, operatorName, mapper.canonicalKey(key), mapper.toApprove(request));
    }

    @PostMapping({"/api/gates/{id}/request-rework", "/api/runtime/gates/{id}/request-rework"})
    GateActionResponse requestRework(@PathVariable("id") UUID id, @RequestHeader("X-Lab-Actor") String operatorName,
                                     @RequestHeader("Idempotency-Key") String key, @RequestBody GateReworkRequest request) {
        return decide(id, operatorName, mapper.canonicalKey(key), mapper.toRework(request));
    }

    private GateActionResponse decide(UUID id, String operatorName, UUID key, Submission input) {
        return mapper.toGateActionResponse(commands.decide(id, operatorName, key, input), input.decision());
    }

    /** A missing Gate returns HTTP 404. Database errors use Spring Boot's HTTP 500 handling. */
    @GetMapping("/api/runtime/gates/{id}/review-comments")
    List<GateCommentResponse> comments(@PathVariable("id") UUID id) {
        return queries.findGateComments(id).stream().map(message -> mapper.toGateCommentResponse(id, message)).toList();
    }

    /** Invalid text or a closed/stale Gate rolls back and becomes HTTP 400/404/409 through LabErrorHandlerAdapter.lab. */
    @PostMapping("/api/runtime/gates/{id}/review-comments")
    GateCommentResponse comment(@PathVariable("id") UUID id, @RequestHeader("X-Lab-Actor") String operatorName,
                                @RequestHeader(name = "Idempotency-Key", required = false) String header,
                                @RequestBody ReviewCommentRequest input) {
        UUID key = mapper.reviewKey(input.clientRequestId(), header);
        if (input.repositoryAlias() != null || input.filePath() != null || input.range() != null || input.diffSide() != null
                || input.baseSha() != null || input.headSha() != null || input.selectedText() != null) {
            throw new LabException(400, "Only general discussion comments are available in the lab");
        }
        return mapper.toGateCommentResponse(id, commands.comment(id, operatorName, key, input.body()));
    }

    /** Stale Gate versions roll back and become HTTP 409 through LabErrorHandlerAdapter.lab. Missing Gate returns 404. */
    @PostMapping("/api/runtime/gates/{id}/start-review")
    GateReviewResponse startReview(@PathVariable("id") UUID id, @RequestHeader("X-Lab-Actor") String operatorName,
                                   @RequestHeader(name = "Idempotency-Key", required = false) String header,
                                   @RequestBody StartReviewRequest request) {
        UUID key = mapper.reviewKey(request.clientRequestId(), header);
        return mapper.toGateReviewResponse(commands.startReview(id, operatorName, key, mapper.toReviewStart(request)));
    }

    /** A missing Gate becomes HTTP 404 through LabErrorHandlerAdapter.lab. */
    @GetMapping("/api/runtime/gates/{id}/review")
    GateReviewResponse review(@PathVariable("id") UUID id) { return mapper.toGateReviewResponse(queries.findGateReview(id)); }

    /** Invalid/stale votes roll back and become HTTP 400/404/409 through LabErrorHandlerAdapter.lab, including the final transition. */
    @PostMapping("/api/runtime/gates/{id}/review-decision")
    GateReviewResponse vote(@PathVariable("id") UUID id, @RequestHeader("X-Lab-Actor") String operatorName,
                            @RequestHeader(name = "Idempotency-Key", required = false) String header,
                            @RequestBody ReviewDecisionRequest request) {
        UUID key = mapper.reviewKey(request.clientRequestId(), header);
        return mapper.toGateReviewResponse(commands.vote(id, operatorName, key, mapper.toReviewVerdict(request)).review());
    }

    /**
     * Missing/unsafe/oversized files and stale/unavailable owners reach LabErrorHandlerAdapter as HTTP 400/404/413/409/503.
     * Local IOException reaches Spring Boot's HTTP 500 handling. A remote HTTP 5xx is translated to HTTP 503.
     */
    @GetMapping("/api/runs/{id}/file")
    RunFileContentResponse file(@PathVariable("id") UUID id, @RequestParam("path") String path) throws IOException {
        return mapper.toRunFileContentResponse(id, queries.findRunFile(id, path));
    }

    @GetMapping("/api/runs/{id}/file/raw")
    ResponseEntity<byte[]> rawFile(@PathVariable("id") UUID id, @RequestParam("path") String path) throws IOException {
        FileView file = queries.findRunFile(id, path);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).body(file.bytes());
    }

    /** A stale assignment becomes HTTP 409 through LabErrorHandlerAdapter.lab. The sender's scheduler can deliver another wake. */
    @PostMapping("/internal/worker/runs/{id}/wake")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void receive(@PathVariable("id") UUID id, @RequestBody Assignment expected) { commands.receiveWake(id, expected); }

    /** The same path errors as file() apply. The calling API translates an owner HTTP 5xx to HTTP 503. */
    @PostMapping("/internal/worker/runs/{id}/file")
    FileView read(@PathVariable("id") UUID id, @RequestBody ReadRequest request) throws IOException {
        return queries.receiveRead(id, request.assignment(), request.path());
    }

    /** An already armed barrier becomes HTTP 409 through LabErrorHandlerAdapter.lab. */
    @PostMapping("/internal/lab/barriers/{point}")
    void arm(@PathVariable("point") Point point) { barriers.arm(point); }

    /** An invalid Point name is rejected by Spring MVC as HTTP 400 before this method. */
    @GetMapping("/internal/lab/barriers/{point}")
    BarrierStatusResponse at(@PathVariable("point") Point point) {
        Map<String, Object> status = barriers.status(point);
        return new BarrierStatusResponse((String) status.get("status"), (LabBarriersAdapter.Reached) status.get("reached"));
    }

    /** Releasing an absent barrier succeeds. An invalid Point is rejected by Spring MVC as HTTP 400. */
    @DeleteMapping("/internal/lab/barriers/{point}")
    void release(@PathVariable("point") Point point) { barriers.release(point); }

    public record ReadRequest(Assignment assignment, String path) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateRunRequest(UUID projectId, String flowCanonicalName, String featureRequest, String aiSessionMode,
                                   String publishMode, String gateMode, Boolean debugMode) {}

    public record WorkerStatusResponse(String workerId, UUID incarnation, int occupied) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RunCreateResponse(UUID runId, String status, String flowCanonicalName, String aiSessionMode,
                                    UUID runSessionId, long resourceVersion, List<?> warnings, Object modelResolution) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RunResponse(UUID runId, UUID projectId, String status, String flowCanonicalName, String aiSessionMode,
                              UUID runSessionId, long resourceVersion, String featureRequest, String createdBy,
                              Instant createdAt, String errorMessage, boolean debugMode, GateSummaryResponse currentGate,
                              String publishMode, String publishStatus, String currentNodeId) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record GateSummaryResponse(UUID gateId, UUID runId, UUID nodeExecutionId, String gateKind, String status,
                                      String assigneeRole, Map<String, Object> payload, long resourceVersion,
                                      long discussionVersion) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record GateActionResponse(UUID gateId, String status, long resourceVersion, String nextRunStatus,
                                     String transition, String completionMode) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record GateSubmitInputRequest(Long expectedGateVersion, List<SubmittedArtifact> artifacts, String comment) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record SubmittedArtifact(String artifactKey, String path, String scope, String contentBase64) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record GateApproveRequest(Long expectedGateVersion, String comment, List<UUID> reviewedArtifactVersionIds) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record GateReworkRequest(Long expectedGateVersion, String comment, String instruction, Boolean keepChanges,
                                    String sessionPolicy, List<UUID> reviewedArtifactVersionIds, Boolean reviewCommentsIncluded,
                                    Long expectedDiscussionVersion) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record StartReviewRequest(Long expectedGateVersion, Decision initialVerdict, String comment,
                                     GateReworkRequest rework, String clientRequestId) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReviewDecisionRequest(Long expectedCycleVersion, String reviewerRole, Decision verdict,
                                        String comment, String clientRequestId) {
        @JsonAnySetter
        public void rejectUnknown(String field, Object value) {
            throw new LabException(400, "Unsupported reviewer field: " + field);
        }
    }
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReviewCommentRequest(String body, String clientRequestId, String repositoryAlias, String filePath,
                                       String diffSide, String baseSha, String headSha, Map<String, Object> range, String selectedText) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record GateCommentResponse(UUID id, UUID gateId, String authorUsername, String body, String contextType) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record GateReviewResponse(UUID gateId, UUID runId, String phase, long gateVersion, String assigneeRole,
                                     Decision initialVerdict, Map<String, Object> initialDecisionPayload,
                                     GateReviewCycleResponse cycle, List<GateReviewSlotResponse> slots) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record GateReviewCycleResponse(UUID id, Decision initialVerdict, Map<String, Object> initialDecisionPayload,
                                         String status, long version) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record GateReviewSlotResponse(UUID id, String reviewerRole, String reviewerUsername, String status,
                                        String decisionComment, long version) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RunFileContentResponse(UUID runId, String path, String content, long sizeBytes,
                                         @JsonProperty("is_binary") boolean binary, boolean tooLarge, String language,
                                         String hash) {}
    public record BarrierStatusResponse(String status, @JsonInclude(JsonInclude.Include.NON_NULL) LabBarriersAdapter.Reached reached) {}
}
