package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

public interface RunCreationUseCase extends RunCreationViews {
    <T> T createWithReceipt(OperationGateway.Request<T> receipt, UUID projectId, User actor,
            Runnable requireAccess, Supplier<CreateRunCommand> command, Function<RunEntity, T> response);

    default <T> T createWithViewReceipt(OperationGateway.Request<T> receipt, UUID projectId, User actor,
            Runnable requireAccess, Supplier<CreateRunCommand> command, Function<RunView, T> response) {
        return createWithReceipt(receipt, projectId, actor, requireAccess, command,
                run -> response.apply(RuntimeViewMapper.run(run)));
    }
}
