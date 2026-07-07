package ru.hgd.sdlc.application.publication;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.domain.catalog.rule.RuleApprovalStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleStatus;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentApprovalStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.settings.SystemSetting;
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
    private final RuleRepository ruleRepository;
    private final WorkflowRepository workflowRepository;
    private final SettingsRepository systemSettingRepository;
    private final CatalogGitClient catalogGitClient;
    private final ScmApiClient scmApiClient;

    public PublicationPrPollService(
            PublicationRepository publicationRepository,
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            RuleRepository ruleRepository,
            WorkflowRepository workflowRepository,
            SettingsRepository systemSettingRepository,
            CatalogGitClient catalogGitClient,
            ScmApiClient scmApiClient
    ) {
        this.publicationRepository = publicationRepository;
        this.skillRepository = skillRepository;
        this.subagentRepository = subagentRepository;
        this.ruleRepository = ruleRepository;
        this.workflowRepository = workflowRepository;
        this.systemSettingRepository = systemSettingRepository;
        this.catalogGitClient = catalogGitClient;
        this.scmApiClient = scmApiClient;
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

        String provider = scmApiClient.normalizeScmProvider(valueOrDefault(SettingsService.CATALOG_SCM_PROVIDER_KEY, ScmApiClient.SCM_PROVIDER_GITHUB));
        String apiBaseUrl = scmApiClient.normalizeScmApiBaseUrl(
                provider,
                valueOrDefault(
                        SettingsService.CATALOG_SCM_API_BASE_URL_KEY,
                        ScmApiClient.SCM_PROVIDER_GITHUB.equals(provider) ? ScmApiClient.DEFAULT_GITHUB_API_BASE_URL : ""
                )
        );
        String token = valueOrDefault(SettingsService.CATALOG_SCM_API_TOKEN_KEY, "");
        String defaultBranch = valueOrDefault(SettingsService.CATALOG_DEFAULT_BRANCH_KEY, "");
        for (PublicationRequest request : publishing) {
            Optional<String> prUrlOpt = latestPrUrl(request.getId());
            if (prUrlOpt.isEmpty()) {
                continue;
            }
            ScmApiClient.PrCoordinates pr = scmApiClient.parsePrUrl(prUrlOpt.get());
            if (pr == null) {
                continue;
            }
            try {
                ScmApiClient.PrState state = scmApiClient.fetchPrState(pr, token, provider, apiBaseUrl);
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
            case RULE -> {
                RuleVersion rule = ruleRepository.findFirstByRuleIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion()).orElse(null);
                if (rule == null) {
                    return;
                }
                rule.setStatus(RuleStatus.PUBLISHED);
                rule.setApprovalStatus(RuleApprovalStatus.PUBLISHED);
                rule.setPublicationStatus(PublicationStatus.PUBLISHED);
                rule.setPublishedAt(rule.getPublishedAt() == null ? Instant.now() : rule.getPublishedAt());
                rule.setSourceRef(defaultBranch);
                rule.setSourcePath("rules/" + rule.getRuleId() + "/" + rule.getVersion());
                if (mergeCommitSha != null && !mergeCommitSha.isBlank()) {
                    rule.setPublishedCommitSha(mergeCommitSha);
                }
                rule.setChecksum(ChecksumUtil.sha256(rule.getRuleMarkdown()));
                ruleRepository.save(rule);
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
            case RULE -> ruleRepository.findFirstByRuleIdAndVersionOrderBySavedAtDesc(request.getEntityId(), request.getVersion())
                    .ifPresent((rule) -> {
                        rule.setPublicationStatus(PublicationStatus.FAILED);
                        rule.setLastPublishError(error);
                        ruleRepository.save(rule);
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
