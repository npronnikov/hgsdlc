package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import org.springframework.http.server.PathContainer;
import ru.hgd.sdlc.adapters.rest.runtime.GateReviewController;
import ru.hgd.sdlc.adapters.rest.runtime.GateReviewRestMapper;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.service.GateReviewCommentResultAssembler;
import ru.hgd.sdlc.application.execution.service.GateReviewStateResultAssembler;
import ru.hgd.sdlc.application.execution.support.GateReviewPolicyService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.execution.GateReviewReplyEntity;
import ru.hgd.sdlc.domain.shared.*;

import java.io.IOException;
import java.util.*;
import static ru.hgd.sdlc.lab.runtime.OperationGateway.Policy.*;

/** HTTP bindings only. Policies and native command DTOs are explicit; execution stays in existing services. */
@Component
public class OperationHttpAdapter {
    public enum Target { RUN, GATE, PROJECT, NONE }
    private record Definition(String name, String method, PathPattern path, OperationGateway.Policy policy,
                              Target target, String receipt) {}
    public record Call(String name, OperationGateway.Policy policy, Target target, UUID targetId,
                       String receipt, UUID rootId) {}
    private final List<Definition> definitions = new ArrayList<>();
    private final ObjectMapper json;
    private final OperationGateway gateway;
    private final ExecutionGateInstanceRepository gates;
    private final AuthorizationService authorization;
    private final GateReviewPolicyService review;
    private final GateReviewRestMapper views;
    private final GateReviewCommentResultAssembler comments;
    private final GateReviewStateResultAssembler states;
    private final ClusterGateService acceptedGates;

    public OperationHttpAdapter(ObjectMapper json, OperationGateway gateway, ExecutionGateInstanceRepository gates,
                                AuthorizationService authorization, GateReviewPolicyService review, GateReviewRestMapper views,
                                GateReviewCommentResultAssembler comments, GateReviewStateResultAssembler states, ClusterGateService acceptedGates) {
        this.json=json; this.gateway=gateway; this.gates=gates; this.authorization=authorization; this.review=review;
        this.views=views; this.comments=comments; this.states=states; this.acceptedGates=acceptedGates;
        add("run.create.v1", "POST", "/api/runs", DB_COMMAND, Target.NONE, null);
        add("run.create.v1", "POST", "/api/projects/{projectId}/runs", DB_COMMAND, Target.PROJECT, null);
        for (String endpoint : List.of("file", "file/raw", "tree", "diff", "changes", "artifacts/{artifactId}/content",
                "nodes/{nodeId}/log", "debug-continuation/options")) {
            add("run."+endpoint+".v1", "GET", "/api/runs/{runId}/"+endpoint, OWNER_IO, Target.RUN, null);
        }
        add("run.file.save.v1", "PUT", "/api/runs/{runId}/file", OWNER_IO, Target.RUN, null);
        for (String endpoint : List.of("retry", "resume", "recover", "publish/retry", "debug-continuations",
                "debug-continuations/{operationId}/retry", "failure-snapshots", "failure-snapshots/{operationId}/retry-push")) {
            add("run."+endpoint+".v1", "POST", "/api/runs/{runId}/"+endpoint, OWNER_IO, Target.RUN, null);
        }
        add("run.stop.v1", "POST", "/api/runs/{runId}/cancel", ACCEPT_AND_WAKE, Target.RUN, null);
        add("run.read.v1", "GET", "/api/runs/{runId}", DB_READ, Target.RUN, null);
        for (String prefix : List.of("/api/gates/{gateId}/", "/api/runtime/gates/{gateId}/")) {
            for (String endpoint : List.of("changes", "diff", "chat", "chat/models"))
                add("gate."+endpoint+".v1", "GET", prefix+endpoint, OWNER_IO, Target.GATE, null);
            for (String endpoint : List.of("takeover/start", "takeover/continue", "ask", "ask/stream"))
                add("gate."+endpoint+".v1", "POST", prefix+endpoint, OWNER_IO, Target.GATE, null);
            for (String endpoint : List.of("answer", "submit-input", "approve", "request-rework"))
                add("gate."+endpoint+".v1", "POST", prefix+endpoint, ACCEPT_AND_WAKE, Target.GATE, null);
        }
        String gate="/api/runtime/gates/{gateId}/";
        add("gate.review.start.v1", "POST", gate+"start-review", OWNER_IO, Target.GATE, "start_review");
        add("gate.review.vote.v1", "POST", gate+"review-decision", DB_COMMAND, Target.GATE, "decision");
        add("gate.comment.v1", "POST", gate+"review-comments", OWNER_IO, Target.GATE, "comment");
        add("gate.reply.v1", "POST", gate+"review-comments/{commentId}/replies", OWNER_IO, Target.GATE, "reply");
        add("gate.comments.v1", "GET", gate+"review-comments", DB_READ, Target.GATE, null);
        add("gate.review.v1", "GET", gate+"review", DB_READ, Target.GATE, null);
    }
    private void add(String name,String method,String path,OperationGateway.Policy policy,Target target,String receipt) {
        definitions.add(new Definition(name,method,PathPatternParser.defaultInstance.parse(path),policy,target,receipt));
    }
    public Call match(String method,String path) {
        var container=PathContainer.parsePath(path);
        for (var definition:definitions) {
            if (!definition.method().equals(method)) continue;
            var match=definition.path().matchAndExtract(container);
            if (match==null) continue;
            try {
                var vars=match.getUriVariables();
                String id=vars.get(definition.target()==Target.GATE?"gateId":definition.target()==Target.RUN?"runId":"projectId");
                return new Call(definition.name(),definition.policy(),definition.target(),id==null?null:UUID.fromString(id),
                        definition.receipt(),vars.containsKey("commentId")?UUID.fromString(vars.get("commentId")):null);
            } catch (IllegalArgumentException notUuid) { return null; }
        }
        return null;
    }
    public record Replay(int status, Object body) {}
    public Replay enter(Call call, HttpServletRequest request, byte[] body, User actor) throws IOException {
        OperationGateway.Reply[] receipt={null};
        Object[] command={null};
        // Decode inside the authorized entry: no receipt lookup or body disclosure precedes access.
        var reply=gateway.enter(new OperationGateway.Context(call.name(),call.policy(),actor.getId(),call.targetId(),request.getHeader("Idempotency-Key")),
                () -> authorize(call,actor), () -> {
                    if (call.receipt()==null) return null;
                    try { command[0]=reviewCommand(call,request,body); }
                    catch (IOException malformed) { throw new ValidationException("Invalid operation JSON body"); }
                    UUID key=commandKey(command[0]);
                    String scope="gate_review:"+call.receipt()+":"+call.targetId()+":"+actor.getId();
                    receipt[0]=gateway.completed(scope,key.toString(),gateway.hash(command[0]),200);
                    return receipt[0];
                });
        if (reply==null) {
            if (call.policy()!=ACCEPT_AND_WAKE || call.target()!=Target.GATE) return null;
            String endpoint=call.name().substring(5,call.name().length()-3);
            ClusterGateService.Action action=switch(endpoint) {
                case "answer" -> ClusterGateService.Action.ANSWER;
                case "submit-input" -> ClusterGateService.Action.INPUT;
                case "approve" -> ClusterGateService.Action.APPROVE;
                case "request-rework" -> ClusterGateService.Action.REWORK;
                default -> throw new ValidationException("Unknown accepted Gate command");
            };
            Class<?> type=switch(action) {
                case ANSWER -> ClusterGateService.Answer.class;
                case INPUT -> ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.GateSubmitInputRequest.class;
                case APPROVE -> ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.GateApproveRequest.class;
                default -> ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.GateReworkRequest.class;
            };
            var value=acceptedGates.completed(call.targetId(),key(request.getHeader("Idempotency-Key"),null),action,json.readValue(body,type),actor);
            return value==null?null:new Replay(202,value);
        }
        Object saved=switch(call.receipt()) {
            case "comment" -> views.comment(comments.comment(json.readValue(reply.body(),GateReviewCommentEntity.class)));
            case "reply" -> views.reply(comments.reply(json.readValue(reply.body(),GateReviewReplyEntity.class)));
            default -> views.state(states.project(json.readValue(reply.body(),ru.hgd.sdlc.application.execution.result.GateReviewStateResult.class)));
        };
        return new Replay(reply.status(),saved);
    }
    private void authorize(Call call,User actor) {
        authorization.requireAuthenticated(actor,"Authentication is required");
        if (!actor.isEnabled()) throw new ForbiddenException("Active account is required");
        if (call.target()==Target.GATE) {
            var gate=gates.findById(call.targetId()).orElseThrow(()->new NotFoundException("Gate not found"));
            if (call.receipt()!=null) review.requireMutationAccess(gate.getRunId(),actor);
            else if (call.policy()==ACCEPT_AND_WAKE) {
                if (gate.getGateKind()==ru.hgd.sdlc.domain.execution.GateKind.HUMAN_APPROVAL) review.requireAssignee(gate,actor);
                else authorization.requireGateRespond(call.targetId(),actor);
            } else authorization.requireRunView(gate.getRunId(),actor);
        } else if (call.target()==Target.RUN) authorization.requireRunView(call.targetId(),actor);
        else if (call.target()==Target.PROJECT) authorization.requireProjectView(call.targetId(),actor);
    }
    public record ReplyCommand(UUID rootCommentId,CreateGateReviewReplyCommand command) {}
    private UUID commandKey(Object command) {
        if (command instanceof CreateGateReviewCommentCommand c) return c.clientRequestId();
        if (command instanceof ReplyCommand c) return c.command().clientRequestId();
        if (command instanceof StartGateReviewCommand c) return c.clientRequestId();
        return ((SubmitGateReviewDecisionCommand)command).clientRequestId();
    }
    private UUID key(String body,String header) {
        try {
            UUID key=UUID.fromString(body);
            if (!key.toString().equalsIgnoreCase(body) || (header!=null && !key.equals(UUID.fromString(header)))) throw new IllegalArgumentException();
            return key;
        } catch (IllegalArgumentException|NullPointerException invalid) { throw new ValidationException("Matching UUID client_request_id and Idempotency-Key are required"); }
    }
    private Object reviewCommand(Call call,HttpServletRequest request,byte[] bytes) throws IOException {
        String header=request.getHeader("Idempotency-Key");
        return switch(call.receipt()) {
            case "comment" -> {
                var c=json.readValue(bytes,GateReviewController.CommentRequest.class); var r=c.range();
                yield new CreateGateReviewCommentCommand(c.expectedSlotVersion(),c.reviewerRole(),c.repositoryAlias(),c.filePath(),
                        c.diffSide(),c.baseSha(),c.headSha(),r==null?null:new CreateGateReviewCommentCommand.SelectionRange(r.startLine(),r.startColumn(),r.endLine(),r.endColumn()),
                        c.selectedText(),c.body(),key(c.clientRequestId(),header));
            }
            case "reply" -> {
                var c=json.readValue(bytes,GateReviewController.ReplyRequest.class);
                yield new ReplyCommand(call.rootId(),new CreateGateReviewReplyCommand(c.body(),key(c.clientRequestId(),header)));
            }
            case "start_review" -> {
                var c=json.readValue(bytes,GateReviewController.StartRequest.class);var r=c.rework();
                yield new StartGateReviewCommand(c.expectedGateVersion(),c.initialVerdict(),c.comment(),r==null?null:
                        new ReworkGateCommand(c.expectedGateVersion(),c.comment(),r.instruction(),r.keepChanges(),r.sessionPolicy(),r.reviewedArtifactVersionIds(),r.reviewCommentsIncluded()),key(c.clientRequestId(),header));
            }
            default -> {
                var c=json.readValue(bytes,GateReviewController.DecisionRequest.class);
                yield new SubmitGateReviewDecisionCommand(c.expectedCycleVersion(),c.reviewerRole(),c.verdict(),c.comment(),key(c.clientRequestId(),header));
            }
        };
    }
}
