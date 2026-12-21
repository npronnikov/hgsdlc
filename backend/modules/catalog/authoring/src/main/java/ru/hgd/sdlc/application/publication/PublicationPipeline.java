package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.settings.CatalogOperations;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService.CallScope;
import ru.hgd.sdlc.application.settings.port.out.CatalogScmProviderLookup;
import ru.hgd.sdlc.application.settings.port.out.CatalogRuntimeSettingsReader;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.application.publication.port.out.CatalogPublicationExecution;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Locale;
import java.util.UUID;

import static ru.hgd.sdlc.application.publication.PublicationProgress.CREATE_PR;
import static ru.hgd.sdlc.application.publication.PublicationProgress.PUSH_BRANCH;

@Component
public class PublicationPipeline implements CatalogPublicationExecution {


    private final PublicationRepository publicationRepository;
    private final CatalogYamlWriter catalogYamlWriter;
    private final CatalogGitClient catalogGitClient;
    private final ScmPrService scmPrService;
    private final CatalogRuntimeSettingsReader runtimeSettings;
    private final CatalogScmProviderLookup catalogScmProviderResolver;
    private final CatalogOperations operations;
    private final SkillRepository skills;
    private final SubagentRepository subagents;
    private final WorkflowRepository workflows;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final PublicationTxService publicationTxService;

    public PublicationPipeline(
            PublicationRepository publicationRepository,
            CatalogYamlWriter catalogYamlWriter,
            CatalogGitClient catalogGitClient,
            ScmPrService scmPrService,
            CatalogRuntimeSettingsReader runtimeSettings,
            CatalogScmProviderLookup catalogScmProviderResolver,
            CatalogOperations operations,
            PublicationTxService publicationTxService,
            SkillRepository skills, SubagentRepository subagents, WorkflowRepository workflows
    ) {
        this.publicationRepository = publicationRepository;
        this.catalogYamlWriter = catalogYamlWriter;
        this.catalogGitClient = catalogGitClient;
        this.scmPrService = scmPrService;
        this.runtimeSettings = runtimeSettings;
        this.catalogScmProviderResolver = catalogScmProviderResolver;
        this.operations = operations;
        this.skills = skills;
        this.subagents = subagents;
        this.workflows = workflows;
        this.publicationTxService = publicationTxService;
    }

    @Override
    public PublishResult publishSkill(SkillVersion skill, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(skill.getScope())) {
            job.beginDatabaseFinalize();
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, PublicationJob.DB_SOURCE_REF, false);
        }
        return publishWithGitPipeline(job, loadCatalogGitSettings(), skill.getCanonicalName());
    }

    @Override
    public PublishResult publishSubagent(SubagentVersion subagent, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(subagent.getScope())) {
            job.beginDatabaseFinalize();
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, PublicationJob.DB_SOURCE_REF, false);
        }
        return publishWithGitPipeline(job, loadCatalogGitSettings(), subagent.getCanonicalName());
    }

    @Override
    public PublishResult publishFlow(FlowVersion flow, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(flow.getScope())) {
            job.beginDatabaseFinalize();
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, PublicationJob.DB_SOURCE_REF, false);
        }
        return publishWithGitPipeline(job, loadCatalogGitSettings(), flow.getCanonicalName());
    }

    private PublishResult publishWithGitPipeline(PublicationJob job, CatalogGitSettings settings, String canonicalName)
            throws IOException, InterruptedException {
        String branchName = "publish/" + job.getEntityType().name().toLowerCase(Locale.ROOT) + "/" + job.getId();
        job.setStep("git_prepare");
        job.setBranchName(branchName);
        job.setLogExcerpt(settings.destinationFingerprint() + "\n"
                + CatalogPrTarget.record(settings.providerId(), settings.scmProvider(), settings.scmApiBaseUrl(), settings.defaultBranch()));
        publicationTxService.saveProgress(job);
        try (var checkout = catalogGitClient.checkout(settings.repoUrl(), settings.defaultBranch(), settings.gitUsername(), settings.scmApiToken())) {
            Path path = checkout.path();
            catalogGitClient.configureGitIdentity(path);
            var preparation = new GitPreparation(git(path, "rev-parse", "HEAD").trim(),
                    git(path, "config", "user.name").trim(), git(path, "config", "user.email").trim(),
                    Instant.now().getEpochSecond(), "publish(" + job.getEntityType().name().toLowerCase(Locale.ROOT) + "): " + canonicalName);
            job.setGitPreparationJson(JSON.writeValueAsString(preparation));
            job.setStep("git_commit");
            publicationTxService.saveProgress(job);
            job.setCommitSha(createCommit(path, job, settings, preparation));
            job.setStep(PUSH_BRANCH);
            publicationTxService.saveProgress(job);
            operations.checkCurrent();
            catalogGitClient.pushBranch(path, settings.repoUrl(), settings.gitUsername(), settings.scmApiToken(), branchName);
        }
        return createPullRequest(job, settings, canonicalName);
    }

    private String createCommit(Path path, PublicationJob job, CatalogGitSettings settings, GitPreparation preparation)
            throws IOException, InterruptedException {
        git(path, "checkout", "-B", job.getBranchName(), preparation.baseSha());
        String sourceDir = switch (job.getEntityType()) {
            case SKILL -> "skills/";
            case SUBAGENT -> "subagents/";
            case FLOW -> "flows/";
        } + job.getEntityId() + "/" + job.getVersion();
        if (!git(path, "ls-tree", "--name-only", preparation.baseSha(), "--", sourceDir).isBlank()) {
            throw new ConflictException("Catalog version already exists in Git: " + job.getEntityId() + "@" + job.getVersion());
        }
        switch (job.getEntityType()) {
            case SKILL -> catalogYamlWriter.writeSkillFiles(path, sourceDir,
                    skills.findFirstBySkillIdAndVersionOrderBySavedAtDesc(job.getEntityId(), job.getVersion()).orElseThrow(), settings.defaultBranch());
            case SUBAGENT -> catalogYamlWriter.writeSubagentFiles(path, sourceDir,
                    subagents.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(job.getEntityId(), job.getVersion()).orElseThrow(), settings.defaultBranch());
            case FLOW -> catalogYamlWriter.writeFlowFiles(path, sourceDir,
                    workflows.findFirstByFlowIdAndVersionOrderBySavedAtDesc(job.getEntityId(), job.getVersion()).orElseThrow(), settings.defaultBranch());
        }
        git(path, "add", "--", sourceDir);
        String date = preparation.epochSecond() + " +0000";
        catalogGitClient.runGitWithOutput(List.of("git", "-C", path.toString(), "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null", "commit", "-m", preparation.message()),
                Map.of("GIT_AUTHOR_NAME", preparation.name(), "GIT_AUTHOR_EMAIL", preparation.email(), "GIT_AUTHOR_DATE", date,
                        "GIT_COMMITTER_NAME", preparation.name(), "GIT_COMMITTER_EMAIL", preparation.email(), "GIT_COMMITTER_DATE", date));
        return git(path, "rev-parse", "HEAD").trim();
    }

    private String git(Path path, String... args) throws IOException, InterruptedException {
        var command = new java.util.ArrayList<>(List.of("git", "-C", path.toString()));
        command.addAll(List.of(args));
        return catalogGitClient.runGitWithOutput(command);
    }

    private record GitPreparation(String baseSha, String name, String email, long epochSecond, String message) {}

    @Override
    public PublishResult reconcile(PublicationJob job, String canonicalName) {
        return reconcile(job, canonicalName, null, false);
    }

    @Override
    public PublishResult reconcile(PublicationJob job, String canonicalName, String prUrl, boolean resumeCreatePr) {
        try {
            var settings = loadCatalogGitSettings();
            if (!settings.matchesDestination(job.getLogExcerpt()) || job.getBranchName() == null || job.getCommitSha() == null
                    || CatalogPrTarget.read(job.getLogExcerpt()).filter(target -> !target.providerId().equals(settings.providerId())).isPresent()) {
                throw new ConflictException("The saved publication destination or commit could not be verified");
            }
            String knownPr = prUrl == null ? job.getPrUrl() : prUrl;
            if (knownPr != null && !knownPr.isBlank()) {
                var pr = verifyReceipt(settings, job, knownPr);
                return prResult(job, pr);
            }
            // Look up before inspecting the branch: an already merged PR may have had its branch removed.
            if (CREATE_PR.equals(job.getStep())) {
                var existing = scmPrService.findExistingPullRequest(settings.repoUrl(), settings.defaultBranch(),
                        settings.scmProvider(), settings.scmApiBaseUrl(), settings.scmApiToken(), settings.gitUsername(), job.getBranchName());
                if (existing.isPresent()) {
                    return prResult(job, verifyReceipt(settings, job, existing.get().url()));
                }
                if (!resumeCreatePr) {
                    throw new ConflictException("The existing publication pull request could not be confirmed");
                }
            }
            Optional<String> remote = catalogGitClient.remoteBranchCommit(settings.repoUrl(), settings.gitUsername(), settings.scmApiToken(), job.getBranchName());
            if (remote.isEmpty() && PUSH_BRANCH.equals(job.getStep()) && job.getGitPreparationJson() != null) {
                var preparation = JSON.readValue(job.getGitPreparationJson(), GitPreparation.class);
                try (var checkout = catalogGitClient.checkout(settings.repoUrl(), settings.defaultBranch(), settings.gitUsername(), settings.scmApiToken())) {
                    Path path = checkout.path();
                    catalogGitClient.fetchCommit(path, settings.repoUrl(), settings.gitUsername(), settings.scmApiToken(), preparation.baseSha());
                    if (!job.getCommitSha().equals(createCommit(path, job, settings, preparation))) {
                        throw new ConflictException("The saved publication commit could not be reproduced");
                    }
                    operations.checkCurrent();
                    catalogGitClient.pushBranch(path, settings.repoUrl(), settings.gitUsername(), settings.scmApiToken(), job.getBranchName());
                }
            } else if (remote.filter(job.getCommitSha()::equals).isEmpty()) {
                throw new ConflictException("The existing publication branch does not match the saved commit");
            }
            return createPullRequest(job, settings, canonicalName);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new ConflictException("Catalog publication reconciliation was interrupted");
        } catch (IOException unavailable) {
            throw new ConflictException("The existing publication outcome could not be read");
        }
    }

    private PrResult verifyReceipt(CatalogGitSettings settings, PublicationJob job, String url) throws IOException, InterruptedException {
        var coordinates = scmPrService.parsePrUrl(url);
        if (coordinates == null || coordinates.number() <= 0
                || job.getPrNumber() != null && job.getPrNumber() != coordinates.number()) {
            throw new ConflictException("Invalid publication pull request URL");
        }
        String repositoryUrl = settings.repoUrl();
        if (repositoryUrl.startsWith("git@")) {
            int colon = repositoryUrl.indexOf(':');
            if (colon < 0) throw new ConflictException("Invalid catalog repository URL");
            repositoryUrl = "ssh://" + repositoryUrl.substring(0, colon) + "/" + repositoryUrl.substring(colon + 1);
        }
        var repositoryUri = java.net.URI.create(repositoryUrl);
        var receiptUri = java.net.URI.create(url);
        var apiUri = java.net.URI.create(settings.scmApiBaseUrl());
        String repositoryPath = repositoryUri.getPath();
        boolean knownHost = receiptUri.getHost() != null && (receiptUri.getHost().equalsIgnoreCase(repositoryUri.getHost())
                || receiptUri.getHost().equalsIgnoreCase(apiUri.getHost()));
        if (!knownHost || !("https".equalsIgnoreCase(receiptUri.getScheme()) || "http".equalsIgnoreCase(receiptUri.getScheme()))
                || receiptUri.getUserInfo() != null || receiptUri.getQuery() != null
                || receiptUri.getFragment() != null || repositoryPath == null
                || !repositoryPath.replaceFirst("/+$", "").replaceFirst("\\.git$", "").endsWith("/" + coordinates.owner() + "/" + coordinates.repo())) {
            throw new ConflictException("The publication pull request belongs to a different repository");
        }
        var state = scmPrService.fetchPrState(coordinates, settings.scmApiToken(), settings.scmProvider(), settings.scmApiBaseUrl(), settings.gitUsername());
        if (state == null || !job.getBranchName().equals(state.sourceBranch()) || !settings.defaultBranch().equals(state.targetBranch())) {
            throw new ConflictException("The saved publication pull request could not be verified");
        }
        return new PrResult(url, coordinates.number());
    }

    private PublishResult createPullRequest(PublicationJob job, CatalogGitSettings settings, String canonicalName) {
        String previousStep = job.getStep();
        job.setStep(CREATE_PR);
        try {
            publicationTxService.saveProgress(job);
        } catch (RuntimeException failure) {
            job.setStep(previousStep);
            throw failure;
        }
        operations.checkCurrent();
        PrResult result = scmPrService.createOrFindPullRequest(
                new CallScope(null, null, settings.providerName()), settings.repoUrl(),
                settings.defaultBranch(), settings.scmProvider(), settings.scmApiBaseUrl(), settings.scmApiToken(),
                settings.gitUsername(), job.getBranchName(), "Publish " + canonicalName,
                "Automated publication from SDLC");
        if (!hasPullRequestUrl(result)) {
            throw new ConflictException("SCM did not confirm the publication pull request");
        }
        job.setPrUrl(result.url());
        job.setPrNumber(result.number());
        publicationTxService.saveProgress(job);
        return prResult(job, result);
    }

    private boolean hasPullRequestUrl(PrResult result) {
        return result != null && result.url() != null && !result.url().isBlank();
    }

    private PublishResult prResult(PublicationJob job, PrResult pr) {
        return new PublishResult(job.getCommitSha(), pr.url(), pr.number(), job.getBranchName(), true);
    }

    private CatalogGitSettings loadCatalogGitSettings() {
        CatalogRuntimeSettingsReader.View settings = runtimeSettings.getRuntimeSettings();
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
        return new CatalogGitSettings(
                repoUrl,
                branch,
                gitUsername,
                normalizedProvider,
                provider.getId(),
                provider.getName(),
                scmApiBaseUrl,
                scmApiToken
        );
    }

    static boolean isTeamScope(String scope) {
        return PublicationRequestService.isTeamScope(scope);
    }

    private String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private record CatalogGitSettings(
            String repoUrl,
            String defaultBranch,
            String gitUsername,
            String scmProvider,
            UUID providerId,
            String providerName,
            String scmApiBaseUrl,
            String scmApiToken
    ) {
        // Persists a destination binding in the existing job log metadata. Provider
        // access credentials can rotate without changing the saved operation.
        boolean matchesDestination(String recorded) {
            return PublicationProgress.matchesDestination(recorded, repoUrl, defaultBranch, scmProvider, scmApiBaseUrl);
        }

        String destinationFingerprint() {
            return PublicationProgress.destinationFingerprint(repoUrl, defaultBranch, scmProvider, scmApiBaseUrl);
        }
    }
}
