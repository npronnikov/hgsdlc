package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

public interface RunCreationUseCase {
    <T> T createWithReceipt(OperationGateway.Request<T> receipt, UUID projectId, User actor,
            Runnable requireAccess, Supplier<CreateRunCommand> command, Function<RunEntity, T> response);
}
