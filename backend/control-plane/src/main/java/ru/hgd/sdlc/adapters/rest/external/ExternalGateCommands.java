package ru.hgd.sdlc.adapters.rest.external;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.UUID;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.port.in.GateCommandUseCase;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.ValidationException;

public class ExternalGateCommands {
    private final ExternalGateQueryService gates;
    private final GateCommandUseCase admission;

    public ExternalGateCommands(ExternalGateQueryService gates, GateCommandUseCase admission) {
        this.gates = gates;
        this.admission = admission;
    }

    public OperationGateway.Response<AcceptedGateReply> submitInput(ExternalActor actor, UUID gateId,
            ExternalGateCommandController.SubmitInputRequest request, OperationGateway.Request<AcceptedGateReply> receipt) {
        var user = actor.requireUser();
        var gate = gates.requireGateView(actor, gateId);
        if (gate.gateKind() != GateKind.HUMAN_INPUT) throw new ValidationException("Expected a human_input gate");
        if (request.expectedGateVersion() == null || request.expectedGateVersion() < 0
                || request.artifacts() == null || request.artifacts().isEmpty()) {
            throw new ValidationException("Expected gate version and nonempty artifacts are required");
        }
        var keys = new HashSet<String>();
        var paths = new HashSet<String>();
        var submitted = request.artifacts().stream().map(file -> {
            if (file == null || file.artifactKey() == null || file.artifactKey().isBlank()
                    || !"run".equals(file.scope()) || !relative(file.path())) {
                throw new ValidationException("Expected an artifact key, relative path and run scope");
            }
            if (!keys.add(file.artifactKey().trim()) || !paths.add(file.path())) {
                throw new ValidationException("Duplicate input artifact");
            }
            return new SubmittedArtifact(file.artifactKey(), file.path(), file.scope(), file.contentBase64());
        }).toList();
        return admission.acceptInput(gateId,
                new SubmitInputCommand(request.expectedGateVersion(), submitted, request.comment()), receipt, user);
    }

    private boolean relative(String path) {
        if (path == null || path.isBlank() || path.contains("\\") || path.contains(":")) return false;
        try {
            var candidate = Path.of(path);
            return !candidate.isAbsolute() && !candidate.startsWith("..") && candidate.normalize().equals(candidate)
                    && candidate.toString().equals(path);
        } catch (InvalidPathException invalid) {
            return false;
        }
    }
}
