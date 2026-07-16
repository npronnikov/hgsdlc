package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

@Component
public class PublicationPipeline {

    private static final String TEAM_SCOPE = "team";
    private static final String DB_SOURCE_REF = "db";

    private final PublicationRepository publicationRepository;
    private final CatalogYamlWriter catalogYamlWriter;
    private final CatalogGitClient catalogGitClient;
    private final ScmPrService scmPrService;
    private final SettingsService settingsService;
    private final ScmProviderConfigService scmProviderConfigService;

    public PublicationPipeline(
            PublicationRepository publicationRepository,
            CatalogYamlWriter catalogYamlWriter,
            CatalogGitClient catalogGitClient,
            ScmPrService scmPrService,
            SettingsService settingsService,
            ScmProviderConfigService scmProviderConfigService
    ) {
        this.publicationRepository = publicationRepository;
        this.catalogYamlWriter = catalogYamlWriter;
        this.catalogGitClient = catalogGitClient;
        this.scmPrService = scmPrService;
        this.settingsService = settingsService;
        this.scmProviderConfigService = scmProviderConfigService;
    }

    public PublishResult publishSkill(SkillVersion skill, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(skill.getScope())) {
            job.setStep("db_finalize");
            job.setBranchName(null);
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, DB_SOURCE_REF, false);
        }
        CatalogGitSettings settings = loadCatalogGitSettings();
        String sourceDir = "skills/" + skill.getSkillId() + "/" + skill.getVersion();
        String branchPrefix = "publish/skill/" + skill.getSkillId() + "/" + skill.getVersion().replace('.', '-');
        String commitMessage = "publish(skill): " + skill.getCanonicalName();
        return publishWithGitPipeline(job, settings, sourceDir, branchPrefix, commitMessage, skill.getCanonicalName(),
                (repoPath) -> catalogYamlWriter.writeSkillFiles(repoPath, sourceDir, skill, settings.defaultBranch()));
    }

    public PublishResult publishSubagent(SubagentVersion subagent, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(subagent.getScope())) {
            job.setStep("db_finalize");
            job.setBranchName(null);
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, DB_SOURCE_REF, false);
        }
        CatalogGitSettings settings = loadCatalogGitSettings();
        String sourceDir = "subagents/" + subagent.getSubagentId() + "/" + subagent.getVersion();
        String branchPrefix = "publish/subagent/" + subagent.getSubagentId() + "/" + subagent.getVersion().replace('.', '-');
        String commitMessage = "publish(subagent): " + subagent.getCanonicalName();
        return publishWithGitPipeline(job, settings, sourceDir, branchPrefix, commitMessage, subagent.getCanonicalName(),
                (repoPath) -> catalogYamlWriter.writeSubagentFiles(repoPath, sourceDir, subagent, settings.defaultBranch()));
    }
    public PublishResult publishFlow(FlowVersion flow, PublicationJob job) throws IOException, InterruptedException {
        if (isTeamScope(flow.getScope())) {
            job.setStep("db_finalize");
            job.setBranchName(null);
            publicationRepository.saveJob(job);
            return new PublishResult(null, null, null, DB_SOURCE_REF, false);
        }
        CatalogGitSettings settings = loadCatalogGitSettings();
        String sourceDir = "flows/" + flow.getFlowId() + "/" + flow.getVersion();
        String branchPrefix = "publish/flow/" + flow.getFlowId() + "/" + flow.getVersion().replace('.', '-');
        String commitMessage = "publish(flow): " + flow.getCanonicalName();
        return publishWithGitPipeline(job, settings, sourceDir, branchPrefix, commitMessage, flow.getCanonicalName(),
                (repoPath) -> catalogYamlWriter.writeFlowFiles(repoPath, sourceDir, flow, settings.defaultBranch()));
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
        Path repoPath = CatalogGitClient.resolveCatalogRepoPath(settings.workspaceRoot(), settings.repoUrl());
        catalogGitClient.syncMirror(settings.repoUrl(), settings.defaultBranch(), repoPath);

        String branchName = branchPrefix + "/" + Instant.now().toEpochMilli();
        job.setStep("git_prepare");
        job.setBranchName(branchName);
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

        catalogGitClient.pushBranch(repoPath, settings.repoUrl(), settings.gitUsername(), settings.scmApiToken(), branchName);

        job.setStep("create_pr");
        publicationRepository.saveJob(job);
        PrResult prResult = scmPrService.createOrFindPullRequest(
                settings.repoUrl(),
                settings.defaultBranch(),
                settings.scmProvider(),
                settings.scmApiBaseUrl(),
                settings.scmApiToken(),
                settings.gitUsername(),
                branchName,
                "Publish " + prTitleCanonicalName,
                "Automated publication from SDLC"
        );
        catalogGitClient.checkoutOrCreateBranch(repoPath, settings.defaultBranch());
        return new PublishResult(commitSha, prResult.url(), prResult.number(), branchName, true);
    }

    private CatalogGitSettings loadCatalogGitSettings() {
        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        String repoUrl = trimToEmpty(settings.catalogRepoUrl());
        String branch = trimToEmpty(settings.catalogDefaultBranch());
        String gitUsername = trimToEmpty(settings.gitUsername());
        String scmProvider = trimToEmpty(settings.scmProvider());
        String scmApiBaseUrl = trimToEmpty(settings.scmApiBaseUrl());
        String scmApiToken = trimToEmpty(settings.scmApiToken());
        if (settings.catalogScmProviderId() != null) {
            ScmProviderConfig provider = scmProviderConfigService.getRequired(settings.catalogScmProviderId());
            gitUsername = trimToEmpty(provider.getUsername());
            scmProvider = trimToEmpty(provider.getScmProvider());
            scmApiBaseUrl = trimToEmpty(provider.getApiBaseUrl());
            scmApiToken = trimToEmpty(provider.getApiToken());
        }
        String workspaceRoot = trimToEmpty(settings.workspaceRoot());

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
                scmApiBaseUrl,
                scmApiToken,
                workspaceRoot
        );
    }

    private boolean isTeamScope(String scope) {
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
            String scmApiBaseUrl,
            String scmApiToken,
            String workspaceRoot
    ) {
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
