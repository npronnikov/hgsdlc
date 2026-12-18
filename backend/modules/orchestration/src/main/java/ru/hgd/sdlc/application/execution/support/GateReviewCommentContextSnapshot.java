package ru.hgd.sdlc.application.execution.support;

import lombok.RequiredArgsConstructor;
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
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class GateReviewCommentContextSnapshot {
    public static final String PAYLOAD_KEY = "confirmed_comment_contexts";
    private final JsonPayloads json;

    public boolean hasSelection(CreateGateReviewCommentCommand command) {
        return command.repositoryAlias() != null || command.filePath() != null || command.diffSide() != null
                || command.baseSha() != null || command.headSha() != null || command.range() != null
                || command.selectedText() != null || command.artifactContext() != null || command.contextSignature() != null;
    }

    public ConfirmedSelection confirm(UUID gateId, UUID actorId, CreateGateReviewCommentCommand command,
            String contentSha, RunArtifactContext artifact) {
        return new ConfirmedSelection(binding(gateId, actorId, command), contentSha, artifact);
    }

    public String signature(ConfirmedSelection proof) {
        return ChecksumUtil.sha256(json.toJson(proof));
    }

    public RunArtifactContext requireConfirmed(GateInstanceEntity gate, UUID actorId, CreateGateReviewCommentCommand command) {
        if (!hasSelection(command)) return null;
        if (command.range() == null || command.selectedText() == null
                || (command.artifactContext() == null && (command.repositoryAlias() == null || command.filePath() == null
                    || command.diffSide() == null || command.baseSha() == null || command.headSha() == null))) {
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
        return proof.artifact();
    }

    private Binding binding(UUID gateId, UUID actorId, CreateGateReviewCommentCommand command) {
        String quoteSha = command.selectedText() == null ? null : ChecksumUtil.sha256(command.selectedText());
        return new Binding(gateId, actorId, command.repositoryAlias(), command.filePath(), command.diffSide(),
                command.baseSha(), command.headSha(), command.range(), quoteSha, command.artifactContext());
    }

    public record ConfirmedSelection(Binding binding, String contentSha, RunArtifactContext artifact) {}

    public record Binding(UUID gateId, UUID actorId, String repositoryAlias, String filePath, String side,
                          String baseSha, String headSha, SelectionRange range, String quoteSha, ArtifactContext artifact) {}
}
