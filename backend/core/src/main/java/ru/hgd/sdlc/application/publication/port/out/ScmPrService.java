package ru.hgd.sdlc.application.publication.port.out;

import java.io.IOException;
import java.util.Optional;

public interface ScmPrService {

    PrCoordinates parsePrUrl(String prUrl);

    PrResult createOrFindPullRequest(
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

    /** A read-only lookup. An empty result may also mean that the provider could not confirm a match. */
    default Optional<PrResult> findExistingPullRequest(String repoUrl, String targetBranch, String provider,
                                                       String apiBaseUrl, String token, String gitUsername,
                                                       String sourceBranch) throws InterruptedException {
        return Optional.empty();
    }

    PrState fetchPrState(
            PrCoordinates pr,
            String token,
            String provider,
            String apiBaseUrl,
            String gitUsername
    ) throws IOException, InterruptedException;
}
