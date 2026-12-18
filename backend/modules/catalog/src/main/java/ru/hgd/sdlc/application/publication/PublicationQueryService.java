package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class PublicationQueryService implements PublicationQueryUseCase {
    private final PublicationRepository publicationRepository;

    public PublicationQueryService(PublicationRepository publicationRepository) {
        this.publicationRepository = publicationRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PublicationRequest> listRequests(String statusRaw) {
        if (statusRaw == null || statusRaw.isBlank()) {
            return publicationRepository.findAllRequestsByOrderByCreatedAtDesc();
        }
        PublicationStatus status = PublicationStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        return publicationRepository.findRequestsByStatusOrderByCreatedAtDesc(status);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PublicationJob> listJobs(String statusRaw) {
        if (statusRaw == null || statusRaw.isBlank()) {
            return publicationRepository.findAllJobsByOrderByCreatedAtDesc();
        }
        PublicationJobStatus status = PublicationJobStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
        return publicationRepository.findJobsByStatusOrderByCreatedAtDesc(status);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PublicationJob> jobsByRequest(UUID requestId) {
        return publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(requestId);
    }
}
