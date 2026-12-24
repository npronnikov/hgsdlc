package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.result.VisualReviewContext;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand.ArtifactContext;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand.SelectionRange;
import ru.hgd.sdlc.application.execution.result.RunArtifactContext;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class GateReviewCommentContextSnapshot {
    public static final String PAYLOAD_KEY = "confirmed_comment_contexts";
    private final JsonPayloads json;

    public boolean hasSelection(CreateGateReviewCommentCommand command) {
        return command.repositoryAlias() != null || command.filePath() != null || command.diffSide() != null
                || command.baseSha() != null || command.headSha() != null || command.range() != null
                || command.selectedText() != null || command.artifactContext() != null || command.contextSignature() != null
                || command.visualContext() != null;
    }

    public ConfirmedSelection confirm(UUID gateId, UUID actorId, CreateGateReviewCommentCommand command,
            String contentSha, RunArtifactContext artifact) {
        return new ConfirmedSelection(binding(gateId, actorId, command), contentSha, artifact);
    }

    public ConfirmedSelection confirmVisual(UUID gateId, UUID actorId, CreateGateReviewCommentCommand command,
            RunArtifactContext artifact, VisualReviewContext confirmed, RunWork owner) {
        return new ConfirmedSelection(binding(gateId, actorId, command), confirmed.fileSha256(), artifact, confirmed, owner);
    }

    public String serializeVisual(VisualReviewContext context) { return json.toJson(context); }

    public String signature(ConfirmedSelection proof) {
        return ChecksumUtil.sha256(json.toJson(proof));
    }

    public RunArtifactContext requireConfirmed(GateInstanceEntity gate, UUID actorId, CreateGateReviewCommentCommand command) {
        ConfirmedSelection proof = requireConfirmedSelection(gate, actorId, command);
        return proof == null ? null : proof.artifact();
    }

    public ConfirmedSelection requireConfirmedSelection(GateInstanceEntity gate, UUID actorId, CreateGateReviewCommentCommand command) {
        if (!hasSelection(command)) return null;
        boolean visual = command.visualContext() != null;
        if (visual && (command.range() != null || command.selectedText() != null)) {
            throw new ValidationException("Mixed visual and line selection context");
        }
        if (!visual && (command.range() == null || command.selectedText() == null
                || (command.artifactContext() == null && (command.repositoryAlias() == null || command.filePath() == null
                    || command.diffSide() == null || command.baseSha() == null || command.headSha() == null)))) {
            throw new ValidationException("A complete file selection is required");
        }
        String signature = command.contextSignature();
        Object snapshots = json.parseMap(gate.getPayloadJson()).get(PAYLOAD_KEY);
        if (signature == null || !signature.matches("[0-9a-f]{64}")
                || !(snapshots instanceof Map<?, ?> confirmed) || !confirmed.containsKey(signature)) {
            throw new ConflictException("The selected file context has not been confirmed");
        }
        var proof = json.parse(json.toJson(confirmed.get(signature)), ConfirmedSelection.class);
        if (!binding(gate.getId(), actorId, command).equals(proof.binding()) || !signature.equals(signature(proof))) {
            throw new ConflictException("The selection differs from the confirmed file context");
        }
        if (visual && (proof.visualContext() == null || proof.owner() == null
                || !Objects.equals(gate.getRunId(), proof.owner().runId()) || !Objects.equals(gate.getNodeExecutionId(), proof.owner().attemptId())
                || !Objects.equals(command.visualContext().fileSha256(), proof.contentSha()))) {
            throw new ConflictException("The selected visual context has not been confirmed");
        }
        return proof;
    }

    private Binding binding(UUID gateId, UUID actorId, CreateGateReviewCommentCommand command) {
        String quoteSha = command.selectedText() == null ? null : ChecksumUtil.sha256(command.selectedText());
        return new Binding(gateId, actorId, command.repositoryAlias(), command.filePath(), command.diffSide(),
                command.baseSha(), command.headSha(), command.range(), quoteSha, command.artifactContext(), command.visualContext());
    }

    public record ConfirmedSelection(Binding binding, String contentSha, RunArtifactContext artifact,
            @JsonInclude(JsonInclude.Include.NON_NULL) VisualReviewContext visualContext,
            @JsonInclude(JsonInclude.Include.NON_NULL) RunWork owner) {
        public ConfirmedSelection(Binding binding, String contentSha, RunArtifactContext artifact) {
            this(binding, contentSha, artifact, null, null);
        }
    }

    public record Binding(UUID gateId, UUID actorId, String repositoryAlias, String filePath, String side,
                          String baseSha, String headSha, SelectionRange range, String quoteSha, ArtifactContext artifact,
                          @JsonInclude(JsonInclude.Include.NON_NULL) VisualReviewContext visualContext) {}
}
