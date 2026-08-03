package ru.hgd.sdlc.application.publication;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.CatalogScmProviderResolver;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentApprovalStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class PublicationPrPollService {
    private static final Logger log = LoggerFactory.getLogger(PublicationPrPollService.class);

    private final PublicationRepository publicationRepository;
    private final SkillRepository skillRepository;
    private final SubagentRepository subagentRepository;
    private final WorkflowRepository workflowRepository;
    private final CatalogScmProviderResolver catalogScmProviderResolver;
    private final SettingsRepository systemSettingRepository;
    private final CatalogGitClient catalogGitClient;
    private final ScmProviderRegistry scmProviderRegistry;
    private final ScmPrService scmPrService;

    public PublicationPrPollService(
            PublicationRepository publicationRepository,
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            WorkflowRepository workflowRepository,
            CatalogScmProviderResolver catalogScmProviderResolver,
            SettingsRepository systemSettingRepository,
            CatalogGitClient catalogGitClient,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService
    ) {
        this.publicationRepository = publicationRepository;
        this.skillRepository = skillRepository;
        this.subagentRepository = subagentRepository;
        this.workflowRepository = workflowRepository;
        this.catalogScmProviderResolver = catalogScmProviderResolver;
        this.systemSettingRepository = systemSettingRepository;
        this.catalogGitClient = catalogGitClient;
        this.scmProviderRegistry = scmProviderRegistry;
        this.scmPrService = scmPrService;
    }

    @Scheduled(
            fixedDelayString = "${publication.pr-poll-interval-ms:60000}",
            initialDelayString = "${publication.pr-poll-initial-delay-ms:15000}"
    )
    @Transactional
    public void pollPrMergeStatus() {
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
        for (PublicationRequest request : publishing) {
            Optional<String> prUrlOpt = latestPrUrl(request.getId());
            if (prUrlOpt.isEmpty()) {
                continue;
            }
            PrCoordinates pr = scmPrService.parsePrUrl(prUrlOpt.get());
            if (pr == null) {
                continue;
            }
            try {
                PrState state = scmPrService.fetchPrState(pr, token, provider, apiBaseUrl, gitUsername);
                if (state == null) {
                    continue;
                }
                if (state.merged()) {
                    markPublished(request, defaultBranch, state.mergeCommitSha());
                } else if (state.closed()) {
                    markFailed(request, "PR closed without merge");
                }
            } catch (Exception ex) {
                log.error("pr_poll_failed request_id={}", request.getId(), ex);
            }
        }
    }

    private Optional<String> latestPrUrl(java.util.UUID requestId) {
        return publicationRepository.findJobsByRequestIdOrderByCreatedAtDesc(requestId).stream()
                .map((job) -> job.getPrUrl())
                .filter((url) -> url != null && !url.isBlank())
                .findFirst();
    }

    private void markPublished(PublicationRequest request, String defaultBranch, String mergeCommitSha) {
        request.setStatus(PublicationStatus.PUBLISHED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(null);
        publicationRepository.saveRequest(request);

        switch (request.getEntityType()) {
            case SKILL -> {
                SkillVersion skill = skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion()).orElse(null);
                if (skill == null) {
                    return;
                }
                skill.setStatus(SkillStatus.PUBLISHED);
                skill.setApprovalStatus(SkillApprovalStatus.PUBLISHED);
                skill.setPublicationStatus(PublicationStatus.PUBLISHED);
                skill.setPublishedAt(skill.getPublishedAt() == null ? Instant.now() : skill.getPublishedAt());
                skill.setSourceRef(defaultBranch);
                skill.setSourcePath("skills/" + skill.getSkillId() + "/" + skill.getVersion());
                if (mergeCommitSha != null && !mergeCommitSha.isBlank()) {
                    skill.setPublishedCommitSha(mergeCommitSha);
                }
                String checksum = skill.getChecksum();
                if (checksum == null || checksum.isBlank()) {
                    checksum = ChecksumUtil.sha256(skill.getSkillMarkdown());
                }
                skill.setChecksum(checksum);
                skillRepository.save(skill);
            }
            case SUBAGENT -> {
                SubagentVersion subagent = subagentRepository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion()).orElse(null);
                if (subagent == null) {
                    return;
                }
                subagent.setStatus(SubagentStatus.PUBLISHED);
                subagent.setApprovalStatus(SubagentApprovalStatus.PUBLISHED);
                subagent.setPublicationStatus(PublicationStatus.PUBLISHED);
                subagent.setPublishedAt(subagent.getPublishedAt() == null ? Instant.now() : subagent.getPublishedAt());
                subagent.setSourceRef(defaultBranch);
                subagent.setSourcePath("subagents/" + subagent.getSubagentId() + "/" + subagent.getVersion());
                if (mergeCommitSha != null && !mergeCommitSha.isBlank()) {
                    subagent.setPublishedCommitSha(mergeCommitSha);
                }
                String checksum = subagent.getChecksum();
                if (checksum == null || checksum.isBlank()) {
                    checksum = ChecksumUtil.sha256(subagent.getDefinitionContent());
                }
                subagent.setChecksum(checksum);
                subagentRepository.save(subagent);
            }
            case FLOW -> {
                FlowVersion flow = workflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion()).orElse(null);
                if (flow == null) {
                    return;
                }
                flow.setStatus(FlowStatus.PUBLISHED);
                flow.setApprovalStatus(FlowApprovalStatus.PUBLISHED);
                flow.setPublicationStatus(PublicationStatus.PUBLISHED);
                flow.setPublishedAt(flow.getPublishedAt() == null ? Instant.now() : flow.getPublishedAt());
                flow.setSourceRef(defaultBranch);
                flow.setSourcePath("flows/" + flow.getFlowId() + "/" + flow.getVersion());
                if (mergeCommitSha != null && !mergeCommitSha.isBlank()) {
                    flow.setPublishedCommitSha(mergeCommitSha);
                }
                flow.setChecksum(ChecksumUtil.sha256(flow.getFlowYaml()));
                workflowRepository.save(flow);
            }
        }
        syncLocalCatalogRepo(defaultBranch);
    }

    private void markFailed(PublicationRequest request, String error) {
        request.setStatus(PublicationStatus.FAILED);
        request.setUpdatedAt(Instant.now());
        request.setLastError(error);
        publicationRepository.saveRequest(request);
        switch (request.getEntityType()) {
            case SKILL -> skillRepository.findFirstBySkillIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion())
                    .ifPresent((skill) -> {
                        skill.setPublicationStatus(PublicationStatus.FAILED);
                        skill.setLastPublishError(error);
                        skillRepository.save(skill);
                    });
            case SUBAGENT -> subagentRepository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion())
                    .ifPresent((subagent) -> {
                        subagent.setPublicationStatus(PublicationStatus.FAILED);
                        subagent.setLastPublishError(error);
                        subagentRepository.save(subagent);
                    });
            case FLOW -> workflowRepository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion())
                    .ifPresent((flow) -> {
                        flow.setPublicationStatus(PublicationStatus.FAILED);
                        flow.setLastPublishError(error);
                        workflowRepository.save(flow);
                    });
        }
    }

    private String valueOrDefault(String key, String fallback) {
        Optional<SystemSetting> setting = systemSettingRepository.findById(key);
        String value = setting.map(SystemSetting::getSettingValue).orElse(null);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim();
    }

    private void syncLocalCatalogRepo(String defaultBranch) {
        if (defaultBranch == null || defaultBranch.isBlank()) {
            return;
        }
        String repoUrl = valueOrDefault(SettingsService.CATALOG_REPO_URL_KEY, "");
        if (repoUrl.isBlank()) {
            return;
        }
        String workspaceRoot = valueOrDefault(SettingsService.WORKSPACE_ROOT_KEY, "/tmp/workspace");
        Path repoPath = CatalogGitClient.resolveCatalogRepoPath(workspaceRoot, repoUrl);
        if (!Files.isDirectory(repoPath.resolve(".git"))) {
            return;
        }
        try {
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
