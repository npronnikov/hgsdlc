package ru.hgd.sdlc.application.publication;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.CatalogOwnerUnavailableException;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class PublicationPrPollService {
    private static final Logger log = LoggerFactory.getLogger(PublicationPrPollService.class);

    private final PublicationRepository publicationRepository;
    private final CatalogScmProviderResolver catalogScmProviderResolver;
    private final SettingsRepository systemSettingRepository;
    private final CatalogGitClient catalogGitClient;
    private final ScmProviderRegistry scmProviderRegistry;
    private final ScmPrService scmPrService;
    private final PublicationTxService publicationTxService;
    private final CatalogMirrorAccess mirrorAccess;

    @Scheduled(
            fixedDelayString = "${publication.pr-poll-interval-ms:60000}",
            initialDelayString = "${publication.pr-poll-initial-delay-ms:15000}"
    )
    public void pollPrMergeStatus() {
        Optional<CatalogMirrorAccess.Lease> lease;
        try {
            lease = mirrorAccess.tryAcquire(null);
        } catch (CatalogOwnerUnavailableException unavailable) {
            return;
        }
        if (lease.isEmpty()) {
            return;
        }
        try (var mirror = lease.get()) {
            pollPrMergeStatusOnOwner(mirror.workspaceRoot());
        }
    }

    private void pollPrMergeStatusOnOwner(String workspaceRoot) {
        List<PublicationRequest> publishing = publicationRepository.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PUBLISHING);
        if (publishing.isEmpty()) {
            return;
        }

        ScmProviderConfig providerConfig = catalogScmProviderResolver.resolveRequired();
        String provider = scmProviderRegistry.normalizeScmProvider(providerConfig.getScmProvider());
        String apiBaseUrl = scmProviderRegistry.normalizeScmApiBaseUrl(
                provider,
                providerConfig.getApiBaseUrl()
        );
        String token = providerConfig.getApiToken() == null ? "" : providerConfig.getApiToken();
        String defaultBranch = valueOrDefault(SettingsService.CATALOG_DEFAULT_BRANCH_KEY, "");
        String gitUsername = providerConfig.getUsername();
        String repoUrl = valueOrDefault(SettingsService.CATALOG_REPO_URL_KEY, "");
        boolean anyMerged = false;
        for (PublicationRequest request : publishing) {
            var job = latestPrJob(request.getId()).orElse(null);
            if (job == null || mirrorAccess.managedCleanup() && !PublicationPipeline.matchesDestination(job.getLogExcerpt(),
                    repoUrl, defaultBranch, provider, providerConfig.getApiBaseUrl().trim())) {
                // A request from a previous destination stays pending until independently confirmed.
                continue;
            }
            PrCoordinates pr = scmPrService.parsePrUrl(job.getPrUrl());
            if (pr == null) {
                continue;
            }
            try {
                PrState state = scmPrService.fetchPrState(pr, token, provider, apiBaseUrl, gitUsername);
                if (state == null) {
                    continue;
                }
                if (state.merged()) {
                    publicationTxService.completePrMerge(request, defaultBranch, state.mergeCommitSha());
                    anyMerged = true;
                } else if (state.closed()) {
                    publicationTxService.failPrMerge(request, "PR closed without merge");
                }
            } catch (Exception ex) {
                log.error("pr_poll_failed request_id={}", request.getId(), ex);
            }
        }
        // Git-sync is minutes-long (fetch/pull with 5-min timeouts): it used to run inside
        // the per-request loop, delaying every later iteration. One sync after the loop is
        // enough — it only updates the local clone, not the state above.
        if (anyMerged) {
            syncLocalCatalogRepo(defaultBranch, workspaceRoot);
        }
    }

    private Optional<PublicationJob> latestPrJob(java.util.UUID requestId) {
        return publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(requestId).stream()
                .filter(job -> job.getPrUrl() != null && !job.getPrUrl().isBlank())
                .findFirst();
    }

    private String valueOrDefault(String key, String fallback) {
        Optional<SystemSetting> setting = systemSettingRepository.findById(key);
        String value = setting.map(SystemSetting::getSettingValue).orElse(null);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim();
    }

    /**
     * Best-effort, never-throws sync of the local catalog clone (review fix #5): the settings
     * reads and {@link CatalogMirrorAccess#resolvePath} can throw unchecked exceptions
     * (InvalidPathException, DataAccessException) that used to escape the whole
     * {@code @Scheduled} method once the call moved out of the per-request catch.
     *
     * Known trade-off (review finding #4): the sync runs once after the loop — if the process
     * dies between the PUBLISHED commits and this sync, the local clone stays pre-merge until
     * the next merged request or a manual catalog repair; finalized requests are never
     * re-polled, so nothing retries the sync automatically.
     */
    private void syncLocalCatalogRepo(String defaultBranch, String workspaceRoot) {
        try {
            if (defaultBranch == null || defaultBranch.isBlank()) {
                return;
            }
            String repoUrl = valueOrDefault(SettingsService.CATALOG_REPO_URL_KEY, "");
            if (repoUrl.isBlank()) {
                return;
            }
            mirrorAccess.requireWritable(workspaceRoot, repoUrl);
            Path repoPath = CatalogMirrorAccess.resolvePath(workspaceRoot, repoUrl);
            if (!Files.isDirectory(repoPath.resolve(".git"))) {
                return;
            }
            catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "remote", "set-url", "origin", repoUrl));
            catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "fetch", "--prune", "--tags", "origin"));
            try {
                catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "checkout", defaultBranch));
            } catch (Exception ex) {
                catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "checkout", "-B", defaultBranch, "origin/" + defaultBranch));
            }
            catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "pull", "--ff-only", "origin", defaultBranch));
        } catch (Exception ex) {
            log.warn("Failed to sync local catalog clone after PR merge: {}", ex.getMessage());
        }
    }
}
