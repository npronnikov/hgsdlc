package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.publication.command.CatalogPublicationCommand;
import ru.hgd.sdlc.application.publication.port.out.CatalogPublicationOwner;

@Component
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
public class WorkerCatalogPublicationClient implements CatalogPublicationOwner {
    private final CatalogOwnerHttp http;

    WorkerCatalogPublicationClient(CatalogOwnerHttp http) {
        this.http = http;
    }

    @Override
    public <T> T execute(CatalogPublicationCommand command, Class<T> resultType) {
        return http.post(WorkerCatalogPublicationRequest.PATH,
                identity -> new WorkerCatalogPublicationRequest(identity, command), resultType);
    }
}
