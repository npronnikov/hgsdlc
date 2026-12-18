package ru.hgd.sdlc.application.publication;

import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

final class PublicationProgress {
    static final String PUSH_BRANCH = "push_branch";
    static final String CREATE_PR = "create_pr";
    private static final String DESTINATION_PREFIX = "catalog-destination-v1:";

    private PublicationProgress() {}

    static boolean matchesDestination(String recorded, String repoUrl, String branch, String provider, String apiBase) {
        return recorded != null && recorded.lines().findFirst()
                .filter(destinationFingerprint(repoUrl, branch, provider, apiBase)::equals).isPresent();
    }

    static String destinationFingerprint(String repoUrl, String branch, String provider, String apiBase) {
        return DESTINATION_PREFIX + ChecksumUtil.sha256(String.join("\n", repoUrl, branch, provider, apiBase));
    }

    static boolean hasDestinationBinding(PublicationJob job) {
        return job.getLogExcerpt() != null && job.getLogExcerpt().startsWith(DESTINATION_PREFIX);
    }

    static boolean remoteMutationMayHaveStarted(PublicationJob job) {
        return PUSH_BRANCH.equals(job.getStep()) || CREATE_PR.equals(job.getStep());
    }
}
