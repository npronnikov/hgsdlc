package ru.hgd.sdlc.application.publication.port.out;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;

public interface ScmPrService {

    /**
     * Запуск, ради которого платформа обращается к хранилищу исходников: вызов относится к нему в журнале
     * действий. {@link #UNSCOPED} — вызов вне запуска (публикация каталога). {@code destination} — имя
     * провайдера в настройках: провайдеры одного типа различаются только им; пусто — адресатом остаётся
     * тип провайдера.
     */
    record CallScope(UUID runId, UUID projectId, String destination) {
        public static final CallScope UNSCOPED = new CallScope(null, null, null);

        public CallScope(UUID runId, UUID projectId) {
            this(runId, projectId, null);
        }
    }

    PrCoordinates parsePrUrl(String prUrl);

    PrResult createOrFindPullRequest(
            CallScope scope,
            String repoUrl,
            String defaultBranch,
            String scmProvider,
            String scmApiBaseUrl,
            String scmApiToken,
            String gitUsername,
            String branchName,
            String title,
            String body
    );

    /** A read-only lookup across PR states. Failure is distinct from confirmed absence. */
    default Optional<PrResult> findExistingPullRequest(String repoUrl, String targetBranch, String provider,
                                                       String apiBaseUrl, String token, String gitUsername,
                                                       String sourceBranch) throws InterruptedException {
        throw new ru.hgd.sdlc.domain.shared.ConflictException("SCM pull request lookup is unavailable");
    }

    PrState fetchPrState(
            PrCoordinates pr,
            String token,
            String provider,
            String apiBaseUrl,
            String gitUsername
    ) throws IOException, InterruptedException;
}
