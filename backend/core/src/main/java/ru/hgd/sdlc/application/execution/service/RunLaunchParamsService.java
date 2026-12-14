package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.RunLaunchParams;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.RunFlowSnapshot;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunLaunchSnapshot;
import ru.hgd.sdlc.application.execution.support.RunUserFileManifest;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RunLaunchParamsService {

    private static final Logger log = LoggerFactory.getLogger(RunLaunchParamsService.class);

    private final ExecutionRunRepository runRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final WebhookRepository webhookRepository;
    private final ProjectRepositoryRefRepository projectRepositoryRefRepository;
    private final WorkflowRepository workflowRepository;
    private final JsonPayloads jsonPayloads;
    private final CreateRunValidator createRunValidator;
    private final ObjectMapper objectMapper;
    private final ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository runExternalGateBindingRepository;

    @Transactional(readOnly = true)
    public RunLaunchParams buildLaunchParams(UUID runId) {
        RunEntity run = runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        if (run.getLaunchParamsJson() != null) {
            try {
                return fromSnapshot(run, jsonPayloads.parse(run.getLaunchParamsJson(), RunLaunchSnapshot.class));
            } catch (RuntimeException ex) {
                log.warn("Invalid launch_params_json for run {}, falling back to reconstruction", runId, ex);
            }
        }
        return reconstruct(run, runId);
    }

    private RunLaunchParams fromSnapshot(RunEntity run, RunLaunchSnapshot snapshot) {
        return new RunLaunchParams(
                run.getId(),
                run.getProjectId(),
                run.getFlowCanonicalName(),
                resolveFlowId(run.getFlowCanonicalName()),
                snapshot.featureRequest(),
                snapshot.aiSessionMode(),
                snapshot.publishMode(),
                snapshot.gateMode(),
                snapshot.debugMode(),
                snapshot.env() == null ? Map.of() : snapshot.env(),
                snapshot.outboundHookIds() == null ? List.of() : snapshot.outboundHookIds(),
                snapshot.repositoryAliases() == null ? List.of() : snapshot.repositoryAliases(),
                snapshot.flowRepositoryAlias(),
                snapshot.repositoryBranchOverrides() == null ? Map.of() : snapshot.repositoryBranchOverrides(),
                snapshot.repositoryAliasMapping(),
                snapshot.runModel(),
                snapshot.externalGateBindings() == null ? Map.of() : snapshot.externalGateBindings(),
                RunUserFileManifest.parseUserFileEntries(run.getContextFileManifestJson())
        );
    }

    private RunLaunchParams reconstruct(RunEntity run, UUID runId) {
        List<RunRepositoryEntity> runRepos = runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);
        Map<String, ProjectRepositoryEntity> currentByAlias = projectRepositoryRefRepository
                .findByProjectIdOrderByAliasAsc(run.getProjectId())
                .stream()
                .collect(Collectors.toMap(ProjectRepositoryEntity::getAlias, Function.identity(), (first, second) -> first));

        List<String> repositoryAliases = new ArrayList<>();
        Map<String, String> branchOverrides = new LinkedHashMap<>();
        for (RunRepositoryEntity runRepo : runRepos) {
            ProjectRepositoryEntity currentRepo = currentByAlias.get(runRepo.getAlias());
            if (currentRepo == null) {
                continue;
            }
            repositoryAliases.add(runRepo.getAlias());
            String runBranch = createRunValidator.normalizeBranch(runRepo.getTargetBranch());
            String defaultBranch = createRunValidator.normalizeBranch(currentRepo.getDefaultBranch());
            if (!runBranch.equals(defaultBranch)) {
                branchOverrides.put(runRepo.getAlias(), runBranch);
            }
        }

        List<UUID> outboundHookIds = webhookRepository.findRunOutboundHooks(runId)
                .stream()
                .map(hook -> hook.getHookId())
                .toList();

        return new RunLaunchParams(
                run.getId(),
                run.getProjectId(),
                run.getFlowCanonicalName(),
                resolveFlowId(run.getFlowCanonicalName()),
                run.getFeatureRequest(),
                run.getAiSessionMode() == null ? null : run.getAiSessionMode().apiValue(),
                run.getPublishMode() == null ? null : run.getPublishMode().name().toLowerCase(Locale.ROOT),
                run.getGateMode() == null ? null : run.getGateMode().name().toLowerCase(Locale.ROOT),
                run.isDebugMode(),
                jsonPayloads.parseMap(run.getEnvironmentJson()),
                outboundHookIds,
                repositoryAliases,
                resolveFlowRepositoryAlias(run, runRepos),
                branchOverrides,
                null,
                null,
                // Биндинги внешних гейтов берём из рана: они авторитетны даже когда
                // launch_params_json невалиден (старые раны до появления поля)
                runExternalGateBindingRepository.findByRunId(runId).stream()
                        .collect(java.util.stream.Collectors.toMap(
                                ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity::getNodeId,
                                ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity::getAdapterId,
                                (left, right) -> right)),
                RunUserFileManifest.parseUserFileEntries(run.getContextFileManifestJson())
        );
    }

    private String resolveFlowId(String canonicalName) {
        String flowId = workflowRepository.findFirstByCanonicalName(canonicalName)
                .map(FlowVersion::getFlowId)
                .orElse(null);
        if (flowId != null) {
            return flowId;
        }
        int atIndex = canonicalName.indexOf('@');
        return atIndex > 0 ? canonicalName.substring(0, atIndex) : canonicalName;
    }

    private String resolveFlowRepositoryAlias(RunEntity run, List<RunRepositoryEntity> runRepos) {
        if (RunFlowSnapshot.parse(objectMapper, run).isMultirepositoryEnabled()) {
            return null;
        }
        if (runRepos.size() == 1) {
            return runRepos.getFirst().getAlias();
        }
        // artifacts-репозиторий не сохраняется; run.target_branch == эффективная ветка flow-репозитория
        String runTargetBranch = createRunValidator.normalizeBranch(run.getTargetBranch());
        List<String> candidates = runRepos.stream()
                .filter(repo -> runTargetBranch.equals(createRunValidator.normalizeBranch(repo.getTargetBranch())))
                .map(RunRepositoryEntity::getAlias)
                .toList();
        return candidates.size() == 1 ? candidates.getFirst() : null;
    }
}
