package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LocalRunPrStateReader;
import ru.hgd.sdlc.application.execution.port.out.RunPrMergeTransitions;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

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
    private static final String PR_OPEN = "open";
    private static final String PR_MERGED = "merged";
    private static final String PR_CLOSED = "closed";

    private final ExecutionRunRepository runRepository;
    private final RunRepositoryRepository runRepositoryRepository;
    private final ProjectRepository projectRepository;
    private final ScmProviderConfigReader scmProviderConfigReader;
    private final ScmProviderRegistry scmProviderRegistry;
    private final ScmPrService scmPrService;
    private final Optional<RunPrMergeTransitions> mergeTransitions;

    private RunWorkerQueueRepository workerQueue;
    private WorkerRegistrationSession registration;
    private boolean standalone = true;

    /** Журнал действий: необязательная зависимость — сервис собирается вручную в тестах. */
    @Autowired(required = false)
    private IntegrationCallRecorder integrationCalls;

    /** Последнее наблюдённое состояние PR-группы запуска: событие журнала пишется только когда оно изменилось. */
    private final Map<UUID, Map<String, String>> observedPrStates = new ConcurrentHashMap<>();

    @Autowired
    void configurePolling(RunWorkerQueueRepository workerQueue, Optional<WorkerRegistrationSession> registration,
            @Value("${hgsdlc.application.role:standalone}") String role) {
        this.workerQueue = workerQueue;
        this.registration = registration.orElse(null);
        this.standalone = "standalone".equalsIgnoreCase(role.trim());
    }

    public void pollAwaitingMergeRuns() {
        if (registration != null) {
            if (registration.canAccessOwnedWorkspace()) {
                pollOwnedAwaitingMergeRuns(registration.identity(), requireMergeTransitions());
            }
            return;
        }
        if (!standalone) {
            return;
        }
        var transitions = requireMergeTransitions();
        List<RunEntity> awaiting = runRepository.findByStatusInOrderByCreatedAtAsc(List.of(RunStatus.AWAITING_MERGE));
        for (RunEntity run : awaiting) {
            try {
                finalizeIfAllPrsMerged(run.getId(), null, transitions);
            } catch (Exception ex) {
                log.warn("run_pr_state_poll_failed run_id={} error={}", run.getId(), ex.getMessage());
            }
        }
        // запуски, покинувшие AWAITING_MERGE, больше не опрашиваются
        observedPrStates.keySet().retainAll(awaiting.stream().map(RunEntity::getId).toList());
    }

    private RunPrMergeTransitions requireMergeTransitions() {
        return mergeTransitions.orElseThrow(() -> new IllegalStateException("PR merge polling requires a transition service"));
    }

    private void pollOwnedAwaitingMergeRuns(Identity owner, RunPrMergeTransitions transitions) {
        UUID after = null;
        List<RunWork> page;
        Set<UUID> polled = new HashSet<>();
        do {
            page = workerQueue.findOwnedAwaitingMerge(owner, after, MERGE_PAGE_SIZE);
            for (RunWork work : page) {
                if (!registration.canAccessOwnedWorkspace() || Thread.currentThread().isInterrupted()) {
                    return;
                }
                polled.add(work.runId());
                try {
                    var current = workerQueue.findOwnedRun(owner, work.runId()).orElse(null);
                    if (current != null && current.status() == RunStatus.AWAITING_MERGE && current.fence().equals(work)) {
                        finalizeIfAllPrsMerged(work.runId(), work, transitions);
                    }
                } catch (Exception ex) {
                    log.warn("run_pr_state_poll_failed run_id={} error={}", work.runId(), ex.getMessage());
                }
                after = work.runId();
            }
        } while (page.size() == MERGE_PAGE_SIZE);
        observedPrStates.keySet().retainAll(polled);
    }

    /**
     * Барьер «все PR группы смёрджены» → ран завершается; PR, закрытый без мёрджа,
     * разваливает группу → ран уходит в PUBLISH_FAILED (PR_CLOSED_WITHOUT_MERGE, доступен
     * retry-publish — он не переиспользует закрытый PR). Группа из открытых PR просто ждёт,
     * недоступное состояние пропускает тик. Событие-причина и финальный статус идут одной
     * транзакцией (markPublish* с cause) — при конкурентном cancel не пишется ни того,
     * ни другого.
     */
    void finalizeIfAllPrsMerged(RunEntity run) {
        finalizeIfAllPrsMerged(run.getId(), null, requireMergeTransitions());
    }

    private void finalizeIfAllPrsMerged(UUID runId, RunWork work, RunPrMergeTransitions transitions) {
        RunEntity run = runRepository.findById(runId).orElse(null);
        if (run == null) {
            return;
        }
        List<RunPrStateView> states = fetchPrStates(run);
        if (states.isEmpty() || states.stream().anyMatch(RunPrStateView::unavailable)) {
            return;
        }
        journalObservedChange(run, states);
        if (states.stream().allMatch((state) -> Boolean.TRUE.equals(state.merged()))) {
            List<String> repositories = states.stream().map(RunPrStateView::alias).sorted().toList();
            if (work == null) {
                transitions.markPublishCompleted(runId, "publish_pr_group_merged", Map.of("repositories", repositories));
            } else {
                transitions.completeOwnedMerge(work, repositories);
            }
            return;
        }
        List<String> rejectedAliases = states.stream()
                .filter((state) -> Boolean.TRUE.equals(state.closed()) && !Boolean.TRUE.equals(state.merged()))
                .map(RunPrStateView::alias)
                .toList();
        if (!rejectedAliases.isEmpty()) {
            if (work == null) {
                transitions.markPublishPrRejected(runId, rejectedAliases, states.size());
            } else {
                transitions.rejectOwnedMerge(work, rejectedAliases, states.size());
            }
        }
    }

    /**
     * Опрос состояния PR — исходящий вызов к хранилищу исходников. Событие журнала пишется только когда
     * наблюдённое состояние изменилось: пока группа в прежнем состоянии (PR открыты с момента создания),
     * каждый тик опроса оставался бы в журнале отдельной строкой.
     */
    private void journalObservedChange(RunEntity run, List<RunPrStateView> states) {
        Map<String, String> observed = new TreeMap<>();
        for (RunPrStateView state : states) {
            observed.put(state.alias(), Boolean.TRUE.equals(state.merged()) ? PR_MERGED
                    : Boolean.TRUE.equals(state.closed()) ? PR_CLOSED : PR_OPEN);
        }
        Map<String, String> previous = observedPrStates.getOrDefault(run.getId(), Map.of());
        observedPrStates.put(run.getId(), Map.copyOf(observed));
        if (integrationCalls == null) {
            return;
        }
        List<String> changed = observed.entrySet().stream()
                .filter((state) -> !state.getValue().equals(previous.getOrDefault(state.getKey(), PR_OPEN)))
                .map(Map.Entry::getKey)
                .toList();
        if (changed.isEmpty()) {
            return;
        }
        ScmProviderConfig provider = resolveScmProvider(run);
        integrationCalls.call("scm", provider == null ? null : provider.getName(), run.getId(), run.getProjectId(),
                true, "ok", null, Map.of("changed", changed, "pr_states", observed));
    }

    /** Живое состояние PR по репо-строкам рана; сбой fetch по репозиторию → unavailable=true. */
    @Override
    public List<RunPrStateView> fetchPrStates(UUID runId) {
        RunEntity run = runRepository.findById(runId).orElse(null);
        if (run == null) {
            return List.of();
        }
        return fetchPrStates(run);
    }

    private List<RunPrStateView> fetchPrStates(RunEntity run) {
        UUID runId = run.getId();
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
                states.add(unavailable(repository));
                continue;
            }
            try {
                PrCoordinates coordinates = scmPrService.parsePrUrl(repository.getPrUrl());
                PrState state = coordinates == null
                        ? null
                        : scmPrService.fetchPrState(coordinates, token, provider, apiBaseUrl, gitUsername);
                if (state == null) {
                    states.add(unavailable(repository));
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
                states.add(unavailable(repository));
            } catch (Exception ex) {
                states.add(unavailable(repository));
            }
        }
        return states;
    }

    private RunPrStateView unavailable(RunRepositoryEntity repository) {
        return new RunPrStateView(repository.getAlias(), repository.getPrUrl(), repository.getPrNumber(), null, null, null, true);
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
