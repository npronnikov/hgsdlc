package ru.hgd.sdlc.worker.http;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.worker.application.command.CreateRunCommand;
import ru.hgd.sdlc.worker.application.port.out.GateRepositoryPort.Message;
import ru.hgd.sdlc.worker.application.result.FileView;
import ru.hgd.sdlc.worker.application.result.RunActionResult;
import ru.hgd.sdlc.worker.domain.GateReview;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Decision;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Gate;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Kind;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator.Submission;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.LabRunEntity.SessionMode;
import ru.hgd.sdlc.worker.http.RunWorkerControllerAdapter.*;

/** Maps the public API without changing the engine's worker-to-worker contracts. */
@Component
public class RuntimeRestMapper {
    static final String REQUIREMENTS_KEY = "requirements";
    static final String REQUIREMENTS_PATH = "requirements.md";

    public SessionMode toSessionMode(String value) {
        return switch (value == null ? "" : value.strip()) {
            case "shared_run_session" -> SessionMode.SHARED_RUN_SESSION;
            case "isolated_attempt_sessions" -> SessionMode.ISOLATED_ATTEMPT_SESSIONS;
            default -> throw new LabException(400, "ai_session_mode must be shared_run_session or isolated_attempt_sessions");
        };
    }

    public RunCreateResponse toRunCreateResponse(RunActionResult result, CreateRunCommand command) {
        return new RunCreateResponse(result.runId(), apiValue(result.status()), command.flow().canonicalName(),
                apiValue(command.sessionMode()), null, 0, List.of(), null);
    }

    public RunResponse toRunResponse(LabRunEntity run, GateSummaryResponse currentGate) {
        String publishStatus = switch (run.status()) {
            case WAITING_PUBLISH -> "running";
            case PUBLISH_FAILED -> "failed";
            case COMPLETED -> "succeeded";
            default -> "pending";
        };
        var currentNode = run.position() == LabRunEntity.Position.PUBLISH ? LabRunEntity.Position.COMMAND : run.position();
        return new RunResponse(run.id(), run.projectId(), apiValue(run.status()), run.flow().canonicalName(),
                apiValue(run.sessionMode()), run.sharedSession(), run.resourceVersion(), run.feature(), run.createdBy(),
                run.createdAt(), run.error(), false, currentGate, "branch", publishStatus, currentNode.name());
    }

    public GateSummaryResponse toGateSummaryResponse(Gate gate) {
        Map<String, Object> payload = gate.kind() == Kind.HUMAN_INPUT
                ? Map.of("prompt", gate.prompt(), "human_input_artifacts", List.of(Map.of(
                        "artifact_key", REQUIREMENTS_KEY, "path", REQUIREMENTS_PATH, "workspace_path", REQUIREMENTS_PATH,
                        "scope", "run", "required", true)))
                : Map.of("prompt", gate.prompt());
        return new GateSummaryResponse(gate.id(), gate.runId(), gate.executionId(), apiValue(gate.kind()),
                gatePhase(gate).toLowerCase(Locale.ROOT), gate.kind() == Kind.HUMAN_APPROVAL ? "DEV" : null,
                payload, gate.version(), gate.discussionVersion());
    }

    public GateActionResponse toGateActionResponse(RunActionResult result, Decision decision) {
        String transition = switch (decision) {
            case ANSWER, SUBMIT_INPUT -> "on_submit";
            case APPROVE -> "on_approve";
            case REWORK -> "on_rework";
        };
        return new GateActionResponse(result.gateId(), acceptedPhase(decision).toLowerCase(Locale.ROOT), result.gateVersion(),
                apiValue(result.status()), transition, null);
    }

    public Submission toSubmitInput(GateSubmitInputRequest request) {
        long version = requiredVersion(request.expectedGateVersion(), "expected_gate_version");
        List<SubmittedArtifact> artifacts = request.artifacts();
        if (artifacts == null || artifacts.isEmpty()) {
            return new Submission(version, null, Decision.ANSWER, request.comment(), false, null);
        }
        if (artifacts.size() != 1) throw new LabException(400, "The lab expects one requirements artifact");
        SubmittedArtifact artifact = artifacts.getFirst();
        if (artifact == null || !REQUIREMENTS_KEY.equals(artifact.artifactKey()) || !REQUIREMENTS_PATH.equals(artifact.path())
                || !"run".equals(artifact.scope()) || artifact.contentBase64() == null) {
            throw new LabException(400, "Expected the requirements artifact for requirements.md in run scope");
        }
        String text;
        try {
            text = decodeUtf8(Base64.getDecoder().decode(artifact.contentBase64()));
        } catch (IllegalArgumentException | CharacterCodingException failure) {
            throw new LabException(400, "Expected UTF-8 content_base64 for the requirements artifact");
        }
        return new Submission(version, null, Decision.SUBMIT_INPUT, text, false, request.comment());
    }

    public Submission toApprove(GateApproveRequest request) {
        requireNoArtifactVersions(request.reviewedArtifactVersionIds());
        return new Submission(requiredVersion(request.expectedGateVersion(), "expected_gate_version"), null,
                Decision.APPROVE, request.comment(), false, null);
    }

    public Submission toRework(GateReworkRequest request) {
        requireSupportedRework(request);
        return new Submission(requiredVersion(request.expectedGateVersion(), "expected_gate_version"),
                request.expectedDiscussionVersion(), Decision.REWORK, request.instruction(),
                Boolean.TRUE.equals(request.reviewCommentsIncluded()), request.comment());
    }

    public GateReview.Start toReviewStart(StartReviewRequest request) {
        long version = requiredVersion(request.expectedGateVersion(), "expected_gate_version");
        GateReworkRequest rework = request.rework();
        if ((request.initialVerdict() == Decision.REWORK) != (rework != null)) {
            throw new LabException(400, "rework is required only for an initial REWORK verdict");
        }
        if (rework != null) requireSupportedRework(rework);
        return new GateReview.Start(version, request.initialVerdict(), request.comment(),
                rework == null ? null : rework.instruction(), rework != null && Boolean.TRUE.equals(rework.reviewCommentsIncluded()));
    }

    public GateReview.Verdict toReviewVerdict(ReviewDecisionRequest request) {
        GateReview.Role role = switch (request.reviewerRole() == null ? "" : request.reviewerRole()) {
            case "PRODUCT_OWNER" -> GateReview.Role.OWNER;
            case "QA" -> GateReview.Role.QA;
            default -> throw new LabException(400, "reviewer_role must be PRODUCT_OWNER or QA in the lab");
        };
        return new GateReview.Verdict(requiredVersion(request.expectedCycleVersion(), "expected_cycle_version"),
                role, request.verdict(), request.comment());
    }

    public UUID reviewKey(String requestId, String header) {
        UUID key = canonicalKey(requestId);
        if (header != null && !key.equals(canonicalKey(header))) {
            throw new LabException(400, "Idempotency-Key must match client_request_id");
        }
        return key;
    }

    public UUID canonicalKey(String value) {
        try {
            UUID key = UUID.fromString(value);
            if (key.toString().equalsIgnoreCase(value)) return key;
        } catch (IllegalArgumentException | NullPointerException ignored) {
            // The product contract requires the canonical UUID spelling.
        }
        throw new LabException(400, "A canonical UUID request key is required");
    }

    public GateCommentResponse toGateCommentResponse(UUID gateId, Message message) {
        return new GateCommentResponse(message.id(), gateId, message.actor(), message.body(), "GENERAL");
    }

    public GateReviewResponse toGateReviewResponse(GateReview review) {
        Gate gate = review.gate();
        Map<String, Object> payload = null;
        GateReviewCycleResponse cycle = null;
        List<GateReviewSlotResponse> slots = List.of();
        if (review.id() != null) {
            if (review.initialVerdict() != null) {
                payload = new LinkedHashMap<>();
                if (review.comment() != null) payload.put("comment", review.comment());
                if (review.initialVerdict() == Decision.REWORK) {
                    payload.put("instruction", review.instruction());
                    payload.put("keep_changes", true);
                    payload.put("session_policy", "resume_previous_session");
                    payload.put("review_comments_included", review.reviewCommentsIncluded());
                }
            }
            String status = switch (review.state()) {
                case "OPEN" -> "IN_PROGRESS";
                case "COMPLETED" -> "COMPLETED_UNANIMOUS";
                default -> review.state();
            };
            cycle = new GateReviewCycleResponse(review.id(), review.initialVerdict(), payload, status, review.version());
            slots = List.of(reviewSlot(review, GateReview.Role.OWNER), reviewSlot(review, GateReview.Role.QA));
        }
        return new GateReviewResponse(gate.id(), gate.runId(), gatePhase(gate), gate.version(), "DEV",
                review.initialVerdict(), payload, cycle, slots);
    }

    public RunFileContentResponse toRunFileContentResponse(UUID runId, FileView file) {
        String text = null;
        try {
            String decoded = decodeUtf8(file.bytes());
            if (decoded.indexOf(0) < 0) text = decoded;
        } catch (CharacterCodingException binary) {
            // Binary data is available through the raw file route.
        }
        String language = switch (file.path().substring(file.path().lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
            case "md" -> "markdown";
            case "json" -> "json";
            case "java" -> "java";
            case "js" -> "javascript";
            case "ts" -> "typescript";
            case "yaml", "yml" -> "yaml";
            default -> "plaintext";
        };
        return new RunFileContentResponse(runId, file.path(), text, file.bytes().length, text == null, false, language,
                text == null ? null : file.sha256());
    }

    private static GateReviewSlotResponse reviewSlot(GateReview review, GateReview.Role role) {
        String roleName = role == GateReview.Role.OWNER ? "PRODUCT_OWNER" : role.name();
        UUID slotId = UUID.nameUUIDFromBytes((review.id() + "/" + roleName).getBytes(StandardCharsets.UTF_8));
        GateReview.Vote vote = review.votes().stream().filter(item -> item.role() == role).findFirst().orElse(null);
        if (vote == null) return new GateReviewSlotResponse(slotId, roleName, null, "PENDING", null, 0);
        return new GateReviewSlotResponse(slotId, roleName, vote.actor(), acceptedPhase(vote.decision()), vote.reason(), 1);
    }

    private static String gatePhase(Gate gate) {
        return switch (gate.status()) {
            case "OPEN" -> gate.kind() == Kind.HUMAN_APPROVAL ? "AWAITING_ASSIGNEE_DECISION" : "AWAITING_INPUT";
            case "REVIEW" -> "REVIEW_IN_PROGRESS";
            case "FINAL_DECISION" -> "AWAITING_FINAL_ASSIGNEE_DECISION";
            case "ACCEPTED", "APPLIED" -> acceptedPhase(gate.decision());
            default -> gate.status();
        };
    }

    private static String acceptedPhase(Decision decision) {
        return switch (decision) {
            case ANSWER, SUBMIT_INPUT -> "SUBMITTED";
            case APPROVE -> "APPROVED";
            case REWORK -> "REWORK_REQUESTED";
        };
    }

    private static long requiredVersion(Long value, String field) {
        if (value == null || value < 0) throw new LabException(400, field + " is required and must be non-negative");
        return value;
    }

    private static void requireSupportedRework(GateReworkRequest request) {
        requireNoArtifactVersions(request.reviewedArtifactVersionIds());
        if (Boolean.FALSE.equals(request.keepChanges())
                || (request.sessionPolicy() != null && !"resume_previous_session".equals(request.sessionPolicy()))) {
            throw new LabException(400, "Lab rework keeps workspace changes and uses the Run's configured session mode");
        }
    }

    private static void requireNoArtifactVersions(List<UUID> versions) {
        if (versions != null && !versions.isEmpty()) {
            throw new LabException(400, "The lab approval Gate has no reviewable artifact versions");
        }
    }

    private static String decodeUtf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static String apiValue(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
