package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LocalRunPrStateReader;
import ru.hgd.sdlc.application.execution.port.out.RunPrMergeTransitions;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.execution.support.RunPrObservationIdentity;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Живое состояние PR-группы рана: мёрдж выполняют люди в SCM-хосте (GitVerse), платформа
 * только наблюдает. Шедулер опрашивает AWAITING_MERGE-раны: завершает ран (COMPLETED),
 * как только все PR группы смёрджены, а PR, закрытый без мёрджа, разваливает группу —
 * ран уходит в PUBLISH_FAILED с retry (retry откроет свежий PR); тот же fetch кормит
 * GET /runs/{runId}/pr-states.
 */
@Service
@RequiredArgsConstructor
public class RunPrStateService implements LocalRunPrStateReader {
    private static final Logger log = LoggerFactory.getLogger(RunPrStateService.class);
    private static final int MERGE_PAGE_SIZE = 50;

    private final ExecutionRunRepository runRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final ProjectQueries projectRepository;
    private final ScmProviderConfigReader scmProviderConfigReader;
    private final ScmProviderRegistry scmProviderRegistry;
    private final ScmPrService scmPrService;

    public void pollAwaitingMergeRuns(WorkerRegistrationSession registration, RunWorkerQueueRepository workerQueue,
            RunPrMergeTransitions transitions) {
        if (!registration.canAccessOwnedWorkspace()) {
            return;
        }
        var owner = registration.identity();
        UUID after = null;
        List<RunWork> page;
        do {
            page = workerQueue.findOwnedAwaitingMerge(owner, after, MERGE_PAGE_SIZE);
            for (RunWork work : page) {
                WorkerSchedulerFence.nextItem();
                if (!registration.canAccessOwnedWorkspace() || Thread.currentThread().isInterrupted()) {
                    return;
                }
                try {
                    var current = workerQueue.findOwnedRun(owner, work.runId()).orElse(null);
                    if (current != null && current.status() == RunStatus.AWAITING_MERGE && current.fence().equals(work)) {
                        transitions.observeOwnedMerge(work, fetchPrStates(work.runId()));
                    }
                } catch (SchedulerLeaseLostException stale) {
                    throw stale;
                } catch (Exception ex) {
                    log.warn("run_pr_state_poll_failed run_id={} error={}", work.runId(), ex.getMessage());
                }
                after = work.runId();
            }
        } while (page.size() == MERGE_PAGE_SIZE);
    }

    /** Живое состояние PR по репо-строкам рана; сбой fetch по репозиторию → unavailable=true. */
    @Override
    public List<RunPrStateView> fetchPrStates(UUID runId) {
        RunEntity run = runRepository.findById(runId).orElse(null);
        if (run == null) {
            return List.of();
        }
        List<RunRepositoryEntity> repositories = runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);
        if (repositories.isEmpty()) {
            return List.of();
        }
        ScmProviderConfig providerConfig = resolveScmProvider(run);
        String token = providerConfig == null ? null : TextUtil.trimToNull(providerConfig.getApiToken());
        String provider = providerConfig == null ? null : scmProviderRegistry.normalizeScmProvider(providerConfig.getScmProvider());
        String apiBaseUrl = providerConfig == null ? null
                : scmProviderRegistry.normalizeScmApiBaseUrl(provider, providerConfig.getApiBaseUrl());
        String gitUsername = providerConfig == null ? null : providerConfig.getUsername();
        List<RunPrStateView> states = new ArrayList<>(repositories.size());
        for (RunRepositoryEntity repository : repositories) {
            if (repository.getPrStatus() == RunPublishStatus.SKIPPED) {
                continue;
            }
            if (TextUtil.trimToNull(repository.getPrUrl()) == null || token == null
                    || apiBaseUrl == null || apiBaseUrl.isBlank()) {
                states.add(RunPrObservationIdentity.unavailable(repository));
                continue;
            }
            try {
                PrCoordinates coordinates = scmPrService.parsePrUrl(repository.getPrUrl());
                PrState state = coordinates == null
                        ? null
                        : scmPrService.fetchPrState(coordinates, token, provider, apiBaseUrl, gitUsername);
                if (state == null) {
                    states.add(RunPrObservationIdentity.unavailable(repository));
                } else {
                    states.add(new RunPrStateView(
                            repository.getAlias(),
                            repository.getPrUrl(),
                            repository.getPrNumber(),
                            state.merged(),
                            state.closed(),
                            state.mergeCommitSha(),
                            false
                    ));
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                states.add(RunPrObservationIdentity.unavailable(repository));
            } catch (Exception ex) {
                states.add(RunPrObservationIdentity.unavailable(repository));
            }
        }
        return states;
    }

    /** Резолв SCM-провайдера проекта рана; null/сбой → все статусы unavailable (ран не трогаем). */
    private ScmProviderConfig resolveScmProvider(RunEntity run) {
        try {
            return projectRepository.findById(run.getProjectId())
                    .filter((project) -> project.getScmProviderId() != null)
                    .map((project) -> scmProviderConfigReader.getRequired(project.getScmProviderId()))
                    .orElse(null);
        } catch (Exception ex) {
            log.debug("run_pr_state_provider_unresolved run_id={} error={}", run.getId(), ex.getMessage());
            return null;
        }
    }
}
