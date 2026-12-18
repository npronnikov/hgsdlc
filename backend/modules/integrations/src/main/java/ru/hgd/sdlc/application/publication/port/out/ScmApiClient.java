package ru.hgd.sdlc.application.publication.port.out;

import java.io.IOException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public interface ScmApiClient {

    String provider();

    String displayName();

    boolean isDefaultProvider();

    String defaultApiBaseUrl();

    Pattern pullRequestPathPattern();

    Pattern apiPullRequestPathPattern();

    PrCoordinates pullRequestCoordinates(Matcher matcher, String path);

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

    /** A read-only lookup across PR states. An unsupported or unconfirmed lookup fails closed. */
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
