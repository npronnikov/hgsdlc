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
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class PublicationPrPollService {
    private static final Logger log = LoggerFactory.getLogger(PublicationPrPollService.class);
    private static final String UNVERIFIED_DESTINATION = "The saved publication pull request destination could not be verified";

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

        String defaultBranch = valueOrDefault(SettingsService.CATALOG_DEFAULT_BRANCH_KEY, "");
        String repoUrl = valueOrDefault(SettingsService.CATALOG_REPO_URL_KEY, "");
        boolean syncCurrentMirror = false;
        for (PublicationRequest request : publishing) {
            var job = latestPrJob(request.getId()).orElse(null);
            if (job == null) {
                continue;
            }
            try {
                syncCurrentMirror |= pollSavedPr(request, job, repoUrl, defaultBranch);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ex) {
                log.error("pr_poll_failed request_id={}", request.getId(), ex);
            }
        }
        // A single sync keeps Git I/O out of the per-request loop.
        if (syncCurrentMirror) {
            syncLocalCatalogRepo(defaultBranch, repoUrl, workspaceRoot);
        }
    }

    private boolean pollSavedPr(PublicationRequest request, PublicationJob job, String repoUrl, String defaultBranch)
            throws IOException, InterruptedException {
        CatalogPrTarget saved;
        ScmProviderConfig config;
        try {
            saved = CatalogPrTarget.read(job.getLogExcerpt()).orElse(null);
            config = saved == null ? catalogScmProviderResolver.resolveRequired()
                    : catalogScmProviderResolver.resolveRequired(saved.providerId());
        } catch (NotFoundException | ValidationException invalid) {
            publicationTxService.recordPrPollError(request, UNVERIFIED_DESTINATION);
            return false;
        }
        String provider = scmProviderRegistry.normalizeScmProvider(config.getScmProvider());
        String rawApiBase = config.getApiBaseUrl().trim();
        String apiBase = scmProviderRegistry.normalizeScmApiBaseUrl(provider, rawApiBase);
        boolean matchesCurrentCatalog = PublicationPipeline.matchesDestination(job.getLogExcerpt(),
                repoUrl, defaultBranch, provider, rawApiBase);
        PrCoordinates pr = scmPrService.parsePrUrl(job.getPrUrl());
        boolean legacy = saved == null && !matchesCurrentCatalog;
        if (pr == null || pr.number() <= 0 || job.getPrNumber() != null && job.getPrNumber() != pr.number()
                || saved != null && !saved.matchesEndpoint(provider, rawApiBase)
                || legacy && (job.getBranchName() == null || !matchesLegacyOrigin(job.getPrUrl(), apiBase, provider))) {
            publicationTxService.recordPrPollError(request, UNVERIFIED_DESTINATION);
            return false;
        }

        PrState state = scmPrService.fetchPrState(pr, config.getApiToken(), provider, apiBase, config.getUsername());
        if (state == null) {
            publicationTxService.recordPrPollError(request, "SCM did not return the saved publication pull request");
            return false;
        }
        String targetBranch = saved == null ? defaultBranch : saved.branch();
        if (legacy) {
            // The persisted PR URL, configured SCM origin and remote source branch bind a legacy receipt.
            targetBranch = state.targetBranch();
            if (!job.getBranchName().equals(state.sourceBranch()) || targetBranch == null || targetBranch.isBlank()) {
                publicationTxService.recordPrPollError(request, UNVERIFIED_DESTINATION);
                return false;
            }
        } else if (state.targetBranch() != null && !targetBranch.equals(state.targetBranch())) {
            publicationTxService.recordPrPollError(request, UNVERIFIED_DESTINATION);
            return false;
        }
        if (state.merged()) {
            publicationTxService.completePrMerge(request, targetBranch, state.mergeCommitSha());
            return matchesCurrentCatalog || legacy && targetBranch.equals(defaultBranch)
                    && matchesLegacyRepository(job.getPrUrl(), repoUrl, pr);
        }
        if (state.closed()) {
            publicationTxService.failPrMerge(request, job);
        } else {
            publicationTxService.recordPrPollError(request, null);
        }
        return false;
    }

    private boolean matchesLegacyOrigin(String prUrl, String apiBase, String provider) {
        try {
            URI pr = URI.create(prUrl);
            URI api = URI.create(apiBase);
            if (pr.getHost() == null || api.getHost() == null || !api.getScheme().equalsIgnoreCase(pr.getScheme())
                    || port(pr) != port(api)) {
                return false;
            }
            if (pr.getHost().equalsIgnoreCase(api.getHost())) {
                return true;
            }
            if (port(api) != 443 || !"https".equalsIgnoreCase(api.getScheme())) {
                return false;
            }
            String hostedUi = switch (provider) {
                case "github" -> "github.com";
                case "gitverse" -> "gitverse.ru";
                case "bitbucket-cloud" -> "bitbucket.org";
                default -> "";
            };
            return hostedUi.equalsIgnoreCase(pr.getHost()) && ("api." + hostedUi).equalsIgnoreCase(api.getHost());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private int port(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private boolean matchesLegacyRepository(String prUrl, String repoUrl, PrCoordinates pr) {
        try {
            URI repo = URI.create(repoUrl);
            URI receipt = URI.create(prUrl);
            return repo.getHost() != null && repo.getHost().equalsIgnoreCase(receipt.getHost())
                    && port(repo) == port(receipt)
                    && ("/" + pr.owner() + "/" + pr.repo()).equals(repo.getPath().replaceFirst("\\.git$", ""));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private Optional<PublicationJob> latestPrJob(java.util.UUID requestId) {
        return publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(requestId).stream()
                .findFirst()
                .filter(job -> !PublicationJob.PR_CLOSED_STEP.equals(job.getStep())
                        && job.getPrUrl() != null && !job.getPrUrl().isBlank());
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
    private void syncLocalCatalogRepo(String defaultBranch, String repoUrl, String workspaceRoot) {
        try {
            if (defaultBranch == null || defaultBranch.isBlank()) {
                return;
            }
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
