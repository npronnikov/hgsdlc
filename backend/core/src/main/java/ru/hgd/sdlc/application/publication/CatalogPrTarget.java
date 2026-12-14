package ru.hgd.sdlc.application.publication;

import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.Optional;
import java.util.UUID;

import static ru.hgd.sdlc.domain.publication.PublicationJob.CATALOG_PR_TARGET_PREFIX;

/** The PR URL carries repository coordinates. This binding supplies the original API and base branch. */
record CatalogPrTarget(UUID providerId, String endpointDigest, String branch) {
    static String record(UUID providerId, String provider, String apiBase, String branch) {
        return CATALOG_PR_TARGET_PREFIX + providerId + ":" + digest(provider, apiBase) + ":" + branch;
    }

    static Optional<CatalogPrTarget> read(String logExcerpt) {
        if (logExcerpt == null) {
            return Optional.empty();
        }
        return logExcerpt.lines().filter(line -> line.startsWith(CATALOG_PR_TARGET_PREFIX)).findFirst().map(line -> {
            String[] parts = line.substring(CATALOG_PR_TARGET_PREFIX.length()).split(":", 3);
            try {
                if (parts.length == 3 && !parts[2].isBlank()) {
                    return new CatalogPrTarget(UUID.fromString(parts[0]), parts[1], parts[2]);
                }
            } catch (IllegalArgumentException invalid) {
                throw new ValidationException("Invalid saved publication pull request destination");
            }
            throw new ValidationException("Invalid saved publication pull request destination");
        });
    }

    boolean matchesEndpoint(String provider, String apiBase) {
        return endpointDigest.equals(digest(provider, apiBase));
    }

    private static String digest(String provider, String apiBase) {
        return ChecksumUtil.sha256(provider + "\n" + apiBase);
    }
}
