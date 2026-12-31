package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import ru.hgd.sdlc.application.execution.port.in.ExecutionClarificationUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.port.in.GateReadViews;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerDataQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

public class ExternalGateQueryService {
    private final ExternalApiAccess access;
    private final ExternalProjectQuery projects;
    private final GateReadViews gates;
    private final ExecutionClarificationUseCase clarifications;
    private final ExecutionGateReviewUseCase reviews;
    private final RunOwnerDataQueryUseCase owner;
    private final ObjectMapper mapper;

    public ExternalGateQueryService(ExternalApiAccess access, ExternalProjectQuery projects, GateReadViews gates,
            ExecutionClarificationUseCase clarifications, ExecutionGateReviewUseCase reviews,
            RunOwnerDataQueryUseCase owner, ObjectMapper mapper) {
        this.access = access;
        this.projects = projects;
        this.gates = gates;
        this.clarifications = clarifications;
        this.reviews = reviews;
        this.owner = owner;
        this.mapper = mapper;
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Summary(UUID gateId, UUID runId, UUID projectId, String gateKind, long gateVersion, String state,
                          String nodeId, UUID nodeExecutionId, String assignedRole, Instant openedAt) {
        private String order() {
            return String.format(java.util.Locale.ROOT, "%019d/%09d/%s", openedAt.getEpochSecond(), openedAt.getNano(), gateId);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Card(@JsonUnwrapped Summary summary, List<String> allowedActions, Instant closedAt, String outcome,
                       List<File> artifacts, Input input, Clarification clarification, Approval approval) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record File(UUID artifactVersionId, UUID nodeExecutionId, String artifactKey, String filename, Long sizeBytes) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Contract(String artifactKey, String path, String scope, boolean required) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record InputPermissions(boolean canViewCode, boolean canSubmit, boolean canRework, boolean canComment) {}

    public record Input(String phase, List<Contract> contracts, InputPermissions permissions) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Clarification(Integer turnNo, Integer formVersion, JsonNode originalForm, JsonNode filledForm, boolean canAnswer) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Slot(UUID slotId, String reviewerRole, long slotVersion, String status) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Review(long cycleVersion, String status, String initialVerdict, List<Slot> slots) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ApprovalPermissions(boolean canApprove, boolean canRework, boolean canStartReview, boolean canComment,
                                      boolean canReviewDecide, String reviewerRole, Long reviewerSlotVersion) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record FinalDecision(String verdict, Instant decidedAt) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Approval(String phase, List<File> artifacts, String discussionVersion, Review review,
                           ApprovalPermissions permissions, FinalDecision finalDecision) {}

    public ExternalPage<Summary> inbox(ExternalActor actor, UUID projectId, int limit, String cursor) {
        var user = actor.requireUser();
        if (projectId != null) access.requireProject(actor, projectId);
        var visible = projects.visibleProjects(actor).stream().map(project -> project.getId())
                .filter(id -> projectId == null || projectId.equals(id)).collect(Collectors.toSet());
        var tasks = new ArrayList<Summary>();
        for (var gate : gates.findGateInboxViews(user)) {
            try {
                var run = access.requireRun(actor, gate.runId());
                if (visible.contains(run.projectId())) tasks.add(summary(gate, run.projectId()));
            } catch (NotFoundException | ForbiddenException hidden) {
                // A gate assigned to the user may be outside the current key.
            }
        }
        tasks.sort(Comparator.comparing(Summary::order));
        return ExternalPage.of(mapper, actor, "inbox", String.valueOf(projectId), limit, cursor, tasks, Summary::order);
    }

    private Summary summary(GateView gate, UUID projectId) {
        return new Summary(gate.id(), gate.runId(), projectId, gate.gateKind().name(), gate.resourceVersion(),
                gate.status().name(), gate.nodeId(), gate.nodeExecutionId(), gate.assigneeRole(), gate.openedAt());
    }

    public GateView requireGateView(ExternalActor actor, UUID gateId) {
        var gate = access.requireGate(actor, gateId);
        var runId = owner.requireDownloadRun(gateId, actor.requireUser());
        if (!gate.runId().equals(runId)) throw new NotFoundException("Gate not found");
        return gate;
    }

    public GateView requireCodeView(ExternalActor actor, UUID gateId) {
        var gate = requireGateView(actor, gateId);
        switch (gate.gateKind()) {
            case HUMAN_INPUT -> {
                if (!gates.findInputGatePermissions(gateId, actor.requireUser()).permissions().canViewCode()) {
                    throw new ForbiddenException("The assigned input role is required to read code");
                }
            }
            case HUMAN_APPROVAL -> reviews.getReview(gateId, actor.requireUser());
            default -> throw new ForbiddenException("Code review is unavailable for this gate");
        }
        return gate;
    }

    public Card read(ExternalActor actor, UUID gateId) {
        var user = actor.requireUser();
        GateView gate = requireGateView(actor, gateId);
        var run = access.requireRun(actor, gate.runId());
        var summary = summary(gate, run.projectId());
        boolean current = gate.closedAt() == null && run.clearedAt() == null
                && (run.status() == RunStatus.WAITING_GATE || run.status() == RunStatus.HUMAN_TAKEOVER)
                && gate.nodeId().equals(run.currentNodeId())
                && gates.findCurrentGateView(run.id()).filter(active -> active.id().equals(gateId)).isPresent();
        List<String> actions = new ArrayList<>();
        return switch (gate.gateKind()) {
            case HUMAN_INPUT -> input(summary, gate, current, user, actions);
            case HUMAN_APPROVAL -> approval(summary, gate, current, user, actions);
            case AI_CLARIFICATION -> clarification(summary, gate, current, user, actions);
        };
    }

    private Card input(Summary summary, GateView gate, boolean current, User user, List<String> actions) {
        var permissions = gates.findInputGatePermissions(gate.id(), user).permissions();
        boolean view = permissions.canViewCode();
        var contracts = new ArrayList<Contract>();
        var artifacts = view && current ? visible(gate, user) : List.<File>of();
        if (view && current) {
            var definitions = parsePayload(gate).path("human_input_artifacts");
            if (definitions.isArray()) {
                for (var entry : definitions) {
                    contracts.add(new Contract(entry.path("artifact_key").asText(), entry.path("path").asText(),
                            entry.path("scope").asText(), entry.path("required").asBoolean()));
                }
            }
            if (permissions.canSubmit()) actions.add("submit_input");
            if (permissions.canRework()) actions.add("request_rework");
            if (permissions.canComment()) actions.add("add_review_comment");
            if (!artifacts.isEmpty()) actions.add("get_artifact");
            actions.addAll(List.of("list_gate_changes", "get_gate_diff", "list_review_comments"));
        }
        var allowed = new InputPermissions(view, current && permissions.canSubmit(),
                current && permissions.canRework(), current && permissions.canComment());
        return card(summary, gate, actions, artifacts, new Input(summary.state(), contracts, allowed), null, null);
    }

    private JsonNode parsePayload(GateView gate) {
        try {
            return mapper.readTree(gate.payloadJson());
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid gate input contract");
        }
    }

    private Card clarification(Summary summary, GateView gate, boolean current, User user, List<String> actions) {
        var form = clarifications.read(gate.id(), user);
        boolean answer = current && form.canAnswer();
        if (answer) actions.add("answer_clarification");
        var artifacts = answer ? visible(gate, user) : List.<File>of();
        if (!artifacts.isEmpty()) actions.add("get_artifact");
        var details = new Clarification(gate.clarificationTurn(), gate.clarificationTurn(),
                form.originalForm(), form.filledForm(), answer);
        return card(summary, gate, actions, artifacts, null, details, null);
    }

    private Card approval(Summary summary, GateView gate, boolean current, User user, List<String> actions) {
        var result = reviews.getReview(gate.id(), user);
        var state = result.state().state();
        var rights = result.permissions();
        var artifacts = current ? visible(gate, user) : List.<File>of();
        var discussion = reviews.readDiscussion(gate.id(), user);
        if (current) {
            actions.addAll(List.of("list_gate_changes", "get_gate_diff", "list_review_comments"));
            if (!artifacts.isEmpty()) actions.add("get_artifact");
            if (rights.canApprove()) actions.add("approve");
            if (rights.canRework()) actions.add("request_rework");
            if (rights.canStartReview()) actions.add("start_review");
            if (rights.canComment()) actions.add("add_review_comment");
            if (rights.canReviewDecide()) actions.add("submit_review_decision");
        }
        var permissions = new ApprovalPermissions(current && rights.canApprove(), current && rights.canRework(),
                current && rights.canStartReview(), current && rights.canComment(), current && rights.canReviewDecide(),
                current ? name(rights.reviewerRole()) : null, current ? rights.reviewerSlotVersion() : null);
        var cycle = state.cycle();
        var review = cycle == null ? null : new Review(cycle.version(), cycle.status().name(), name(cycle.initialVerdict()),
                state.slots().stream().map(slot -> new Slot(slot.id(), slot.reviewerRole().name(),
                        slot.version(), slot.status().name())).toList());
        var decision = result.finalDecision();
        var visibleDecision = decision == null ? null : new FinalDecision(decision.verdict().name(), decision.decidedAt());
        var approval = new Approval(summary.state(), artifacts, discussion.discussionVersion(), review, permissions,
                visibleDecision);
        return card(summary, gate, actions, List.of(), null, null, approval);
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private Card card(Summary summary, GateView gate, List<String> actions, List<File> artifacts, Input input,
                      Clarification clarification, Approval approval) {
        return new Card(summary, actions, gate.closedAt(), gate.closedAt() == null ? null : summary.state(),
                artifacts, input, clarification, approval);
    }

    private List<File> visible(GateView gate, User user) {
        try {
            return owner.visibleGateArtifacts(gate.runId(), gate.id(), gate.resourceVersion(), user).stream()
                    .map(file -> new File(file.artifactVersionId(), file.nodeExecutionId(), file.artifactKey(),
                            file.filename(), file.sizeBytes())).toList();
        } catch (ArtifactDownload.Failure stale) {
            throw new ru.hgd.sdlc.domain.shared.ConflictException(stale.reason().name());
        }
    }
}
