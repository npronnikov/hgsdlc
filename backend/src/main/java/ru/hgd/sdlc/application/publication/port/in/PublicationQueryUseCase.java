package ru.hgd.sdlc.application.publication.port.in;

import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;

import java.util.List;
import java.util.UUID;

public interface PublicationQueryUseCase {
    List<PublicationRequest> listRequests(String statusRaw);

    List<PublicationJob> listJobs(String statusRaw);

    List<PublicationJob> jobsByRequest(UUID requestId);
}
