package ru.hgd.sdlc.application.publication.port.out;

import java.io.IOException;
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

    PrState fetchPrState(
            PrCoordinates pr,
            String token,
            String provider,
            String apiBaseUrl,
            String gitUsername
    ) throws IOException, InterruptedException;
}
