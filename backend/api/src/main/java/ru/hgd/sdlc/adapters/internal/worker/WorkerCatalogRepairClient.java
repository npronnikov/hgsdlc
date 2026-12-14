package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.CatalogRepairMode;
import ru.hgd.sdlc.application.settings.CatalogRepairResult;
import ru.hgd.sdlc.application.settings.command.RepairCatalogCommand;
import ru.hgd.sdlc.application.settings.port.in.CatalogRepairUseCase;
import ru.hgd.sdlc.domain.shared.ValidationException;

@Component
@Primary
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
public class WorkerCatalogRepairClient implements CatalogRepairUseCase {
    private final CatalogOwnerHttp http;

    WorkerCatalogRepairClient(CatalogOwnerHttp http) {
        this.http = http;
    }

    @Override
    public CatalogRepairResult repairCatalog(RepairCatalogCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        String mode = CatalogRepairMode.from(command.mode()).apiValue();
        return http.post(WorkerCatalogRepairRequest.PATH,
                identity -> new WorkerCatalogRepairRequest(identity.workerId(), identity.incarnationId(), mode),
                CatalogRepairResult.class);
    }
}
