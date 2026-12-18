package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.RunCreationUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunCreationPreparation;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.project.port.in.ProjectTransactionQueries;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

@RequiredArgsConstructor
public class RunCreationService implements RunCreationUseCase {
    private final RunCreationPreparation preparation;
    private final OperationGateway operations;
    private final ProjectTransactionQueries projects;

    @Override
    public <T> T createWithReceipt(OperationGateway.Request<T> receipt, UUID projectId, User actor,
            Runnable requireAccess, Supplier<CreateRunCommand> command, Function<RunEntity, T> response) {
        return operations.acceptPreparedAndWake(receipt, requireAccess,
                () -> preparation.prepareRun(command.get(), actor),
                () -> projects.lockById(projectId)
                        .orElseThrow(() -> new NotFoundException("Project not found: " + projectId)),
                (project, prepared) -> {
                    RunEntity run = prepared.persist();
                    return new OperationGateway.Acceptance<>(run.getId(),
                            new OperationGateway.Response<>(201, response.apply(run)));
                }, PreparedRunCreation::close).body();
    }
}
