package ru.hgd.sdlc.application.publication;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.CatalogOperations;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind;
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
import java.util.List;
import java.util.Optional;

@Service
public class PublicationPrPollService {
    private static final Logger log = LoggerFactory.getLogger(PublicationPrPollService.class);
    private static final String UNVERIFIED_DESTINATION = "The saved publication pull request destination could not be verified";

    private final PublicationRepository publicationRepository;
    private final CatalogScmProviderResolver catalogScmProviderResolver;
    private final SettingsRepository systemSettingRepository;
    private final ScmProviderRegistry scmProviderRegistry;
    private final ScmPrService scmPrService;
    private final PublicationTxService publicationTxService;
    private final CatalogOperations operations;
    private final PublicationService publicationService;

    public PublicationPrPollService(PublicationRepository publicationRepository,
            CatalogScmProviderResolver catalogScmProviderResolver, SettingsRepository systemSettingRepository,
            ScmProviderRegistry scmProviderRegistry, ScmPrService scmPrService,
            PublicationTxService publicationTxService, CatalogOperations operations, PublicationService publicationService) {
        this.publicationRepository = publicationRepository;
        this.catalogScmProviderResolver = catalogScmProviderResolver;
        this.systemSettingRepository = systemSettingRepository;
        this.scmProviderRegistry = scmProviderRegistry;
        this.scmPrService = scmPrService;
        this.publicationTxService = publicationTxService;
        this.operations = operations;
        this.publicationService = publicationService;
    }

    public int pollPrMergeStatus() {
        var lease = operations.tryAcquire(Kind.POLL);
        if (lease.isEmpty()) return 0;
        int processed = 0;
        try (var ignored = lease.get()) {
            publicationService.recoverInterruptedPublications();
            String defaultBranch = valueOrDefault(SettingsService.CATALOG_DEFAULT_BRANCH_KEY, "");
            String repoUrl = valueOrDefault(SettingsService.CATALOG_REPO_URL_KEY, "");
            var publishing = publicationRepository.findRequestsByStatusOrderByCreatedAtDesc(PublicationStatus.PUBLISHING);
            for (PublicationRequest request : publishing) {
                var job = latestPrJob(request.getId()).orElse(null);
                if (job == null) continue;
                try {
                    operations.checkCurrent();
                    pollSavedPr(request, job, repoUrl, defaultBranch);
                    processed++;
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    return processed;
                } catch (Exception ex) {
                    log.error("pr_poll_failed request_id={}", request.getId(), ex);
                }
            }
        }
        return processed;
    }

    private void pollSavedPr(PublicationRequest request, PublicationJob job, String repoUrl, String defaultBranch)
            throws IOException, InterruptedException {
        CatalogPrTarget saved;
        ScmProviderConfig config;
        try {
            saved = CatalogPrTarget.read(job.getLogExcerpt()).orElse(null);
            config = saved == null ? catalogScmProviderResolver.resolveRequired()
                    : catalogScmProviderResolver.resolveRequired(saved.providerId());
        } catch (NotFoundException | ValidationException invalid) {
            publicationTxService.recordPrPollError(request, job, UNVERIFIED_DESTINATION);
            return;
        }
        String provider = scmProviderRegistry.normalizeScmProvider(config.getScmProvider());
        String rawApiBase = config.getApiBaseUrl().trim();
        String apiBase = scmProviderRegistry.normalizeScmApiBaseUrl(provider, rawApiBase);
        boolean matchesCurrentCatalog = PublicationProgress.matchesDestination(job.getLogExcerpt(),
                repoUrl, defaultBranch, provider, rawApiBase);
        PrCoordinates pr = scmPrService.parsePrUrl(job.getPrUrl());
        boolean legacy = saved == null && !matchesCurrentCatalog;
        if (pr == null || pr.number() <= 0 || job.getPrNumber() != null && job.getPrNumber() != pr.number()
                || saved != null && !saved.matchesEndpoint(provider, rawApiBase)
                || legacy && (job.getBranchName() == null || !matchesLegacyOrigin(job.getPrUrl(), apiBase, provider))) {
            publicationTxService.recordPrPollError(request, job, UNVERIFIED_DESTINATION);
            return;
        }

        PrState state = scmPrService.fetchPrState(pr, config.getApiToken(), provider, apiBase, config.getUsername());
        if (state == null) {
            publicationTxService.recordPrPollError(request, job, "SCM did not return the saved publication pull request");
            return;
        }
        String targetBranch = saved == null ? defaultBranch : saved.branch();
        if (legacy) {
            // The persisted PR URL, configured SCM origin and remote source branch bind a legacy receipt.
            targetBranch = state.targetBranch();
            if (!job.getBranchName().equals(state.sourceBranch()) || targetBranch == null || targetBranch.isBlank()) {
                publicationTxService.recordPrPollError(request, job, UNVERIFIED_DESTINATION);
                return;
            }
        } else if (state.targetBranch() != null && !targetBranch.equals(state.targetBranch())) {
            publicationTxService.recordPrPollError(request, job, UNVERIFIED_DESTINATION);
            return;
        }
        if (job.getBranchName() != null && state.sourceBranch() != null && !job.getBranchName().equals(state.sourceBranch())) {
            publicationTxService.recordPrPollError(request, job, UNVERIFIED_DESTINATION);
            return;
        }
        if (state.merged()) {
            if (job.getCommitSha() != null && !job.getCommitSha().isBlank()) {
                if (state.sourceCommitSha() == null || state.sourceCommitSha().isBlank()) {
                    publicationTxService.recordPrPollError(request, job, "SCM did not return the source commit of the merged pull request");
                    return;
                }
                if (!job.getCommitSha().equalsIgnoreCase(state.sourceCommitSha())) {
                    publicationTxService.failPrMerge(request, job, PublicationJob.PR_COMMIT_MISMATCH_STEP,
                            "PR source commit changed: expected " + job.getCommitSha() + ", actual " + state.sourceCommitSha());
                    return;
                }
            } else {
                log.warn("legacy_catalog_publication_source_sha_missing request_id={} job_id={}", request.getId(), job.getId());
            }
            publicationTxService.completePrMerge(request, job, targetBranch, state.mergeCommitSha());
            return;
        }
        if (state.closed()) {
            publicationTxService.failPrMerge(request, job, PublicationJob.PR_CLOSED_STEP, PublicationJob.PR_CLOSED_ERROR);
        } else {
            publicationTxService.recordPrPollError(request, job, null);
        }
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

}
