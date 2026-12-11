package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.CatalogOwnerUnavailableException;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationJobStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Component
public class PublicationPipeline {

    private static final String TEAM_SCOPE = "team";
    private static final String DB_SOURCE_REF = "db";
    private static final String PUSH_BRANCH = "push_branch";
    static final String CREATE_PR = "create_pr";
    private static final String DESTINATION_PREFIX = "catalog-destination-v1:";

    private final PublicationRepository publicationRepository;
    private final CatalogYamlWriter catalogYamlWriter;
    private final CatalogGitClient catalogGitClient;
    private final ScmPrService scmPrService;
    private final SettingsService settingsService;
    private final CatalogScmProviderResolver catalogScmProviderResolver;
    private final CatalogMirrorAccess mirrorAccess;
    private final PublicationTxService publicationTxService;

    public PublicationPipeline(
            PublicationRepository publicationRepository,
            CatalogYamlWriter catalogYamlWriter,
            CatalogGitClient catalogGitClient,
            ScmPrService scmPrService,
            SettingsService settingsService,
            CatalogScmProviderResolver catalogScmProviderResolver,
            CatalogMirrorAccess mirrorAccess,
            PublicationTxService publicationTxService
    ) {
        this.publicationRepository = publicationRepository;
        this.catalogYamlWriter = catalogYamlWriter;
        this.catalogGitClient = catalogGitClient;
        this.scmPrService = scmPrService;
        this.settingsService = settingsService;
        this.catalogScmProviderResolver = catalogScmProviderResolver;
        this.mirrorAccess = mirrorAccess;
        this.publicationTxService = publicationTxService;
    }

    CatalogMirrorAccess.Lease reserveMirror(String scope) {
        return isTeamScope(scope) ? null : requireMirror();
    }

    CatalogMirrorAccess.Lease requireMirror(Identity addressed) {
        return mirrorAccess.tryAcquire(addressed).orElseThrow(CatalogOwnerUnavailableException::new);
    }

    private CatalogMirrorAccess.Lease requireMirror() {
        return requireMirror(null);
    }

    public PublishResult publishSkill(SkillVersion skill, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(skill.getScope())) {
            job.setStep("db_finalize");
            job.setBranchName(null);
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, DB_SOURCE_REF, false);
        }
        try (var mirror = requireMirror()) {
            CatalogGitSettings settings = loadCatalogGitSettings(mirror.workspaceRoot());
            String sourceDir = "skills/" + skill.getSkillId() + "/" + skill.getVersion();
            String branchPrefix = "publish/skill/" + skill.getSkillId() + "/" + skill.getVersion().replace('.', '-');
            String commitMessage = "publish(skill): " + skill.getCanonicalName();
            return publishWithGitPipeline(job, settings, sourceDir, branchPrefix, commitMessage, skill.getCanonicalName(),
                    (repoPath) -> catalogYamlWriter.writeSkillFiles(repoPath, sourceDir, skill, settings.defaultBranch()));
        }
    }

    public PublishResult publishSubagent(SubagentVersion subagent, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(subagent.getScope())) {
            job.setStep("db_finalize");
            job.setBranchName(null);
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, DB_SOURCE_REF, false);
        }
        try (var mirror = requireMirror()) {
            CatalogGitSettings settings = loadCatalogGitSettings(mirror.workspaceRoot());
            String sourceDir = "subagents/" + subagent.getSubagentId() + "/" + subagent.getVersion();
            String branchPrefix = "publish/subagent/" + subagent.getSubagentId() + "/" + subagent.getVersion().replace('.', '-');
            String commitMessage = "publish(subagent): " + subagent.getCanonicalName();
            return publishWithGitPipeline(job, settings, sourceDir, branchPrefix, commitMessage, subagent.getCanonicalName(),
                    (repoPath) -> catalogYamlWriter.writeSubagentFiles(repoPath, sourceDir, subagent, settings.defaultBranch()));
        }
    }
    public PublishResult publishFlow(FlowVersion flow, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(flow.getScope())) {
            job.setStep("db_finalize");
            job.setBranchName(null);
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, DB_SOURCE_REF, false);
        }
        try (var mirror = requireMirror()) {
            CatalogGitSettings settings = loadCatalogGitSettings(mirror.workspaceRoot());
            String sourceDir = "flows/" + flow.getFlowId() + "/" + flow.getVersion();
            String branchPrefix = "publish/flow/" + flow.getFlowId() + "/" + flow.getVersion().replace('.', '-');
            String commitMessage = "publish(flow): " + flow.getCanonicalName();
            return publishWithGitPipeline(job, settings, sourceDir, branchPrefix, commitMessage, flow.getCanonicalName(),
                    (repoPath) -> catalogYamlWriter.writeFlowFiles(repoPath, sourceDir, flow, settings.defaultBranch()));
        }
    }

    private PublishResult publishWithGitPipeline(
            PublicationJob job,
            CatalogGitSettings settings,
            String sourceDir,
            String branchPrefix,
            String commitMessage,
            String prTitleCanonicalName,
            CatalogWriteAction writeAction
    ) throws IOException, InterruptedException {
        mirrorAccess.requireWritable(settings.workspaceRoot(), settings.repoUrl());
        Path repoPath = CatalogMirrorAccess.resolvePath(settings.workspaceRoot(), settings.repoUrl());
        catalogGitClient.syncMirror(settings.repoUrl(), settings.defaultBranch(), repoPath);

        String branchName = branchPrefix + "/" + Instant.now().toEpochMilli();
        job.setStep("git_prepare");
        job.setBranchName(branchName);
        job.setLogExcerpt(settings.destinationFingerprint() + "\n"
                + CatalogMirrorAccess.publicationMirrorBinding(CatalogMirrorAccess.repoKey(settings.repoUrl())) + "\n"
                + CatalogPrTarget.record(settings.providerId(), settings.scmProvider(), settings.scmApiBaseUrl(), settings.defaultBranch()));
        publicationRepository.saveJob(job);

        catalogGitClient.runGitWithOutput(
                List.of("git", "-C", repoPath.toString(), "checkout", "-B", branchName, "origin/" + settings.defaultBranch()));
        catalogGitClient.configureGitIdentity(repoPath);
        writeAction.write(repoPath);

        job.setStep("git_commit");
        publicationRepository.saveJob(job);
        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "add", sourceDir));
        catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "commit", "-m", commitMessage));
        String commitSha = catalogGitClient.runGitWithOutput(List.of("git", "-C", repoPath.toString(), "rev-parse", "HEAD")).trim();

        job.setStep(PUSH_BRANCH);
        job.setCommitSha(commitSha);
        publicationRepository.saveJob(job);
        catalogGitClient.pushBranch(repoPath, settings.repoUrl(), settings.gitUsername(), settings.scmApiToken(), branchName);

        PublishResult result = createPullRequest(job, settings, prTitleCanonicalName);
        catalogGitClient.checkoutOrCreateBranch(repoPath, settings.defaultBranch());
        return result;
    }

    static boolean matchesDestination(String recorded, String repoUrl, String branch, String provider, String apiBase) {
        return recorded != null && recorded.lines().findFirst()
                .filter(destinationFingerprint(repoUrl, branch, provider, apiBase)::equals).isPresent();
    }

    private static String destinationFingerprint(String repoUrl, String branch, String provider, String apiBase) {
        return DESTINATION_PREFIX + ChecksumUtil.sha256(String.join("\n", repoUrl, branch, provider, apiBase));
    }

    static boolean hasDestinationBinding(PublicationJob job) {
        return job.getLogExcerpt() != null && job.getLogExcerpt().startsWith(DESTINATION_PREFIX);
    }

    static boolean remoteMutationMayHaveStarted(PublicationJob job) {
        return PUSH_BRANCH.equals(job.getStep()) || CREATE_PR.equals(job.getStep());
    }

    PublishResult reconcile(PublicationJob job, String canonicalName) {
        try (var mirror = requireMirror()) {
            var settings = loadCatalogGitSettings(mirror.workspaceRoot());
            if (!settings.matchesDestination(job.getLogExcerpt())
                    || job.getBranchName() == null || job.getCommitSha() == null) {
                throw new ConflictException("The saved publication destination or commit could not be verified");
            }
            if (job.getPrUrl() != null && !job.getPrUrl().isBlank()) {
                return prResult(job, new PrResult(job.getPrUrl(), job.getPrNumber()));
            }
            requireMatchingRemoteBranch(job, settings);
            if (PUSH_BRANCH.equals(job.getStep())) {
                // The verified branch contains this job's exact commit. The durable PR
                // intent has not been written, so no PR request could have been sent.
                return createPullRequest(job, settings, canonicalName);
            }
            PrResult pr = scmPrService.findExistingPullRequest(settings.repoUrl(), settings.defaultBranch(),
                    settings.scmProvider(), settings.scmApiBaseUrl(), settings.scmApiToken(),
                    settings.gitUsername(), job.getBranchName())
                    .filter(this::hasPullRequestUrl)
                    .orElseThrow(() -> new ConflictException("The existing publication pull request could not be confirmed"));
            return prResult(job, pr);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new ConflictException("Catalog publication reconciliation was interrupted");
        }
    }

    private void requireMatchingRemoteBranch(PublicationJob job, CatalogGitSettings settings)
            throws InterruptedException {
        boolean matches;
        try {
            matches = catalogGitClient.remoteBranchHasCommit(settings.repoUrl(), settings.gitUsername(),
                    settings.scmApiToken(), job.getBranchName(), job.getCommitSha());
        } catch (IOException | ValidationException unavailable) {
            throw new ConflictException("The existing publication branch could not be read");
        }
        if (!matches) {
            throw new ConflictException("The existing publication branch does not match the saved commit");
        }
    }

    private PublishResult createPullRequest(PublicationJob job, CatalogGitSettings settings, String canonicalName) {
        if (job.getStatus() == PublicationJobStatus.FAILED) {
            publicationTxService.reservePrIntentAfterFailedPush(job, settings.providerId());
        } else {
            job.setStep(CREATE_PR);
            publicationRepository.saveJob(job);
        }
        PrResult result = scmPrService.createOrFindPullRequest(settings.repoUrl(), settings.defaultBranch(),
                settings.scmProvider(), settings.scmApiBaseUrl(), settings.scmApiToken(), settings.gitUsername(),
                job.getBranchName(), "Publish " + canonicalName, "Automated publication from SDLC");
        if (!hasPullRequestUrl(result)) {
            throw new ConflictException("SCM did not confirm the publication pull request");
        }
        job.setPrUrl(result.url());
        job.setPrNumber(result.number());
        publicationRepository.saveJob(job);
        return prResult(job, result);
    }

    private boolean hasPullRequestUrl(PrResult result) {
        return result != null && result.url() != null && !result.url().isBlank();
    }

    private PublishResult prResult(PublicationJob job, PrResult pr) {
        return new PublishResult(job.getCommitSha(), pr.url(), pr.number(), job.getBranchName(), true);
    }

    private CatalogGitSettings loadCatalogGitSettings(String workspaceRoot) {
        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        String repoUrl = trimToEmpty(settings.catalogRepoUrl());
        String branch = trimToEmpty(settings.catalogDefaultBranch());
        ScmProviderConfig provider = catalogScmProviderResolver.resolveRequired();
        String gitUsername = trimToEmpty(provider.getUsername());
        String scmProvider = trimToEmpty(provider.getScmProvider());
        String scmApiBaseUrl = trimToEmpty(provider.getApiBaseUrl());
        String scmApiToken = trimToEmpty(provider.getApiToken());

        if (repoUrl.isBlank()) {
            throw new ValidationException("catalog_repo_url is required");
        }
        if (branch.isBlank()) {
            throw new ValidationException("catalog_default_branch is required");
        }
        String normalizedProvider = scmProvider.toLowerCase(Locale.ROOT);
        if (scmApiBaseUrl.isBlank()) {
            throw new ValidationException("scm_api_base_url is required for PR mode");
        }
        if (scmApiToken.isBlank()) {
            throw new ValidationException("scm_api_token is required for PR mode");
        }
        if (workspaceRoot.isBlank()) {
            throw new ValidationException("workspace_root is required");
        }
        return new CatalogGitSettings(
                repoUrl,
                branch,
                gitUsername,
                normalizedProvider,
                provider.getId(),
                scmApiBaseUrl,
                scmApiToken,
                workspaceRoot
        );
    }

    static boolean isTeamScope(String scope) {
        if (scope == null || scope.isBlank()) {
            return false;
        }
        return TEAM_SCOPE.equals(scope.trim().toLowerCase(Locale.ROOT));
    }

    private String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    @FunctionalInterface
    private interface CatalogWriteAction {
        void write(Path repoPath) throws IOException;
    }

    private record CatalogGitSettings(
            String repoUrl,
            String defaultBranch,
            String gitUsername,
            String scmProvider,
            UUID providerId,
            String scmApiBaseUrl,
            String scmApiToken,
            String workspaceRoot
    ) {
        // Persists a destination binding in the existing job log metadata. Provider
        // access credentials can rotate without changing the saved operation.
        boolean matchesDestination(String recorded) {
            return PublicationPipeline.matchesDestination(recorded, repoUrl, defaultBranch, scmProvider, scmApiBaseUrl);
        }

        String destinationFingerprint() {
            return PublicationPipeline.destinationFingerprint(repoUrl, defaultBranch, scmProvider, scmApiBaseUrl);
        }
    }

    public record PublishResult(
            String commitSha,
            String prUrl,
            Integer prNumber,
            String sourceRef,
            boolean awaitingMerge
    ) {
    }
}
