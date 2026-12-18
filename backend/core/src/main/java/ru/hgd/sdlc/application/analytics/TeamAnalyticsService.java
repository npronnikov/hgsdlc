package ru.hgd.sdlc.application.analytics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.analytics.port.out.AnalyticsRunRepository;
import ru.hgd.sdlc.application.analytics.port.in.TeamAnalyticsQueryUseCase;
import ru.hgd.sdlc.application.analytics.result.AnalyticsRun;
import ru.hgd.sdlc.application.analytics.result.AnalyticsNodeTokenUsage;
import ru.hgd.sdlc.application.analytics.result.AnalyticsTimingInterval;
import ru.hgd.sdlc.application.analytics.result.AnalyticsInterventionCounts;
import ru.hgd.sdlc.application.analytics.result.AnalyticsHumanWaitPercentile;
import ru.hgd.sdlc.application.analytics.result.TeamAnalyticsResult;
import ru.hgd.sdlc.application.analytics.result.TeamAnalyticsResult.*;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.team.port.in.TeamIdentityQueries;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.team.Team;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class TeamAnalyticsService implements TeamAnalyticsQueryUseCase {
    private final TeamIdentityQueries teamRepository;
    private final ProjectRepository projects;
    private final UserIdentityQueries users;
    private final AnalyticsRunRepository runs;
    private final ObjectMapper mapper;
    private final AnalyticsErrorProperties errorProperties;

    @Override
    public Options options() {
        Scope scope = scope(null, null);
        return new Options(scope.teams().stream().map(t -> new TeamOption(t.getId(), t.getName())).toList(),
                scope.projects().stream().map(p -> new ProjectOption(p.getId(), p.getName(), p.getTeamId())).toList());
    }

    @Override
    public TeamAnalyticsResult teams(String periodKey, UUID teamId, UUID projectId) {
        Period period = period(periodKey);
        Scope scope = scope(teamId, projectId);
        List<AnalyticsRun> allRuns = load(scope, period.previousFrom(), period.currentTo());
        List<AnalyticsRun> currentRuns = allRuns.stream().filter(r -> !r.finishedAt().isBefore(period.currentFrom())).toList();
        List<UUID> currentRunIds = currentRuns.stream().map(AnalyticsRun::id).toList();
        Map<UUID, RunFacts> facts = loadFacts(currentRuns, true).stream()
                .collect(Collectors.toMap(fact -> fact.run().id(), Function.identity()));
        Map<PercentileKey, Double> percentiles = currentRunIds.isEmpty() ? Map.of() :
                runs.findHumanWaitPercentiles(currentRunIds).stream().filter(row -> row.value() != null)
                        .collect(Collectors.toMap(row -> new PercentileKey(row.scopeKind(), row.teamId(), row.username()),
                                AnalyticsHumanWaitPercentile::value));
        List<User> allUsers = users.findAllByOrderByCreatedAtAsc();
        Map<String, String> names = allUsers.stream().collect(Collectors.toMap(User::getUsername, User::getDisplayName));
        Map<UUID, UUID> projectTeams = scope.projects().stream().collect(Collectors.toMap(Project::getId, Project::getTeamId));
        Map<UUID, Set<String>> rosterByTeam = allUsers.stream().filter(u -> u.getTeamId() != null && u.isEnabled())
                .collect(Collectors.groupingBy(User::getTeamId, Collectors.mapping(User::getUsername, Collectors.toSet())));
        Map<UUID, List<AnalyticsRun>> runsByTeam = allRuns.stream().filter(run -> projectTeams.containsKey(run.projectId()))
                .collect(Collectors.groupingBy(run -> projectTeams.get(run.projectId())));
        List<TeamRow> rows = new ArrayList<>();
        for (Team team : scope.teams()) {
            List<AnalyticsRun> teamRuns = runsByTeam.getOrDefault(team.getId(), List.of());
            Map<Boolean, List<AnalyticsRun>> runsByAutomation = teamRuns.stream().collect(Collectors.partitioningBy(AnalyticsRun::automated));
            List<AnalyticsRun> automatedRuns = runsByAutomation.get(true);
            Map<String, List<AnalyticsRun>> runsByMember = runsByAutomation.get(false).stream()
                    .collect(Collectors.groupingBy(AnalyticsRun::username));
            Set<String> roster = rosterByTeam.getOrDefault(team.getId(), Set.of());
            Set<String> initiators = new TreeSet<>(roster);
            initiators.addAll(runsByMember.keySet());
            List<MemberRow> members = initiators.stream().map(name -> new MemberRow(name,
                    names.getOrDefault(name, name), roster.contains(name),
                    metrics(runsByMember.getOrDefault(name, List.of()), period,
                            roster.contains(name) ? 1 : 0, facts,
                            percentiles.get(new PercentileKey("MEMBER", team.getId(), name)))))
                    .toList();
            rows.add(new TeamRow(team.getId(), team.getName(), metrics(teamRuns, period, roster.size(), facts,
                    percentiles.get(new PercentileKey("TEAM", team.getId(), null))), members,
                    automatedRuns.isEmpty() ? null : metrics(automatedRuns, period, 0, facts,
                            percentiles.get(new PercentileKey("AUTOMATION", team.getId(), null)))));
        }
        long rosterCount = rows.stream().mapToLong(t -> t.metrics().currentMembers()).sum();
        return new TeamAnalyticsResult(period, metrics(allRuns, period, rosterCount, facts,
                percentiles.get(new PercentileKey("SUMMARY", null, null))), rows);
    }

    @Override
    public MemberRuns memberRuns(String periodKey, UUID teamId, UUID projectId, String username) {
        if (teamId == null || username == null || username.isBlank()) {
            throw new ValidationException("team_id and username are required");
        }
        Period period = period(periodKey);
        Scope scope = scope(teamId, projectId);
        Map<UUID, String> projectNames = scope.projects().stream().collect(Collectors.toMap(Project::getId, Project::getName));
        List<AnalyticsRun> memberRuns = projectNames.isEmpty() ? List.of()
                : runs.findFinishedManualByUsername(projectNames.keySet(), period.currentFrom(), period.currentTo(), username);
        return new MemberRuns(loadFacts(memberRuns, false).stream().map(fact -> {
            AnalyticsRun run = fact.run();
            return new RunDetail(run.id(), run.projectId(), projectNames.get(run.projectId()), run.flow(), run.status().name(),
                    run.finishedAt(), fact.durationMinutes(), fact.timing().aiMinutes(), fact.timing().aiComplete(),
                    fact.timing().humanMinutes(), fact.timing().humanComplete(),
                    fact.tokens().total(), run.errorCode(), fact.timing().aiAverage(), fact.reworkCount(), fact.completedTakeoverCount());
        }).toList());
    }

    private List<RunFacts> loadFacts(List<AnalyticsRun> data, boolean includeCacheHits) {
        TimingDataset timings = loadTimings(data);
        List<UUID> runIds = data.stream().map(AnalyticsRun::id).toList();
        Map<UUID, AnalyticsInterventionCounts> interventions = loadInterventions(runIds);
        Map<UUID, Long> cacheHits = includeCacheHits ? loadCacheHits(runIds) : Map.of();
        return data.stream().map(run -> {
            AnalyticsInterventionCounts counts = interventions.get(run.id());
            return new RunFacts(run, durationMinutes(run), timings.get(run.id()), tokenUsage(run), cacheHits.get(run.id()),
                    counts == null ? 0 : counts.reworkCount(), counts == null ? 0 : counts.completedTakeoverCount());
        }).toList();
    }

    private Map<UUID, AnalyticsInterventionCounts> loadInterventions(List<UUID> runIds) {
        return runIds.isEmpty() ? Map.of() : runs.findInterventionCounts(runIds).stream()
                .collect(Collectors.toMap(AnalyticsInterventionCounts::runId, value -> value));
    }

    private Scope scope(UUID teamId, UUID projectId) {
        List<Team> allTeams = teamRepository.findAllByOrderByNameAsc();
        if (teamId != null && allTeams.stream().noneMatch(t -> teamId.equals(t.getId()))) {
            throw new NotFoundException("Team not found: " + teamId);
        }
        List<Team> selected = allTeams.stream().filter(t -> teamId == null || teamId.equals(t.getId())).toList();
        List<Project> selectedProjects = projects.findAllByOrderByUpdatedAtDesc().stream()
                .filter(p -> teamId == null || teamId.equals(p.getTeamId())).toList();
        if (projectId != null) {
            Project project = selectedProjects.stream().filter(p -> projectId.equals(p.getId())).findFirst()
                    .orElseThrow(() -> new NotFoundException("Project not found in selected teams: " + projectId));
            selectedProjects = List.of(project);
            selected = selected.stream().filter(t -> t.getId().equals(project.getTeamId())).toList();
        }
        return new Scope(selected, selectedProjects);
    }

    private List<AnalyticsRun> load(Scope scope, Instant from, Instant to) {
        List<UUID> ids = scope.projects().stream().map(Project::getId).toList();
        return ids.isEmpty() ? List.of() : runs.findFinished(ids, from, to);
    }

    private Metrics metrics(List<AnalyticsRun> all, Period period, long rosterCount,
                            Map<UUID, RunFacts> facts, Double p90HumanWaitAverage) {
        List<RunFacts> current = all.stream().map(r -> facts.get(r.id())).filter(Objects::nonNull).toList();
        List<AnalyticsRun> previous = all.stream().filter(r -> r.finishedAt().isBefore(period.currentFrom())).toList();
        long successful = count(current, RunStatus.COMPLETED);
        long failed = count(current, RunStatus.FAILED) + count(current, RunStatus.CRASHED);
        long cancelled = count(current, RunStatus.CANCELLED);
        long previousSuccessful = previous.stream().filter(r -> r.status() == RunStatus.COMPLETED).count();
        List<Double> durations = current.stream().filter(fact -> fact.run().status() == RunStatus.COMPLETED)
                .map(RunFacts::durationMinutes).filter(Objects::nonNull).sorted().toList();
        TokenMetric knownTokens = tokenMetric(current, fact -> fact.tokens().total());
        long aiCoverage = current.stream().map(RunFacts::timing).mapToLong(RunTiming::aiCompletedCount).sum();
        long aiNodeCount = current.stream().map(RunFacts::timing).mapToLong(RunTiming::aiNodeCount).sum();
        double aiMinutes = current.stream().map(RunFacts::timing).mapToDouble(RunTiming::aiMinutes).sum();
        long humanCoverage = current.stream().map(RunFacts::timing).mapToLong(RunTiming::humanCompletedCount).sum();
        long humanGateCount = current.stream().map(RunFacts::timing).mapToLong(RunTiming::humanGateCount).sum();
        double humanMinutes = current.stream().map(RunFacts::timing).mapToDouble(RunTiming::humanMinutes).sum();
        Double median = durations.isEmpty() ? null : (durations.get((durations.size() - 1) / 2) + durations.get(durations.size() / 2)) / 2;
        return new Metrics(successful, failed, cancelled, previousSuccessful, rate(successful, current.size()),
                rate(previousSuccessful, previous.size()), median,
                knownTokens.value(), knownTokens.coverage(),
                current.stream().map(RunFacts::run).filter(r -> !r.automated()).map(AnalyticsRun::username).distinct().count(), rosterCount,
                aiCoverage == 0 ? null : aiMinutes / aiCoverage, aiCoverage,
                humanCoverage == 0 ? null : humanMinutes / humanCoverage, humanCoverage,
                current.stream().mapToLong(RunFacts::reworkCount).sum(),
                current.stream().mapToLong(RunFacts::completedTakeoverCount).sum(),
                countErrors(current, errorProperties.getApplicationErrorCodes()),
                countErrors(current, errorProperties.getHumanErrorCodes()), aiNodeCount, humanGateCount,
                tokenMetric(current, fact -> fact.tokens().input()), tokenMetric(current, fact -> fact.tokens().output()),
                tokenMetric(current, RunFacts::cacheHits), p90HumanWaitAverage);
    }

    private long countErrors(List<RunFacts> data, Set<String> codes) {
        return data.stream().map(RunFacts::run).filter(run -> run.status() == RunStatus.FAILED || run.status() == RunStatus.CRASHED)
                .filter(run -> codes.contains(AnalyticsErrorProperties.normalizeCode(run.errorCode()))).count();
    }

    private TimingDataset loadTimings(List<AnalyticsRun> data) {
        if (data.isEmpty()) return new TimingDataset(Map.of());
        List<UUID> runIds = data.stream().map(AnalyticsRun::id).toList();
        Map<UUID, List<AnalyticsTimingInterval>> ai = groupIntervals(runs.findAiNodeIntervals(runIds));
        Map<UUID, List<AnalyticsTimingInterval>> human = groupIntervals(runs.findHumanWaitIntervals(runIds));
        Map<UUID, RunTiming> byRun = new HashMap<>();
        for (UUID runId : runIds) {
            IntervalTotal aiTotal = total(ai.getOrDefault(runId, List.of()));
            IntervalTotal humanTotal = total(human.getOrDefault(runId, List.of()));
            byRun.put(runId, new RunTiming(aiTotal.minutes(), aiTotal.complete(),
                    humanTotal.minutes(), humanTotal.complete(), aiTotal.completedCount(),
                    ai.getOrDefault(runId, List.of()).size(), humanTotal.completedCount(),
                    human.getOrDefault(runId, List.of()).size()));
        }
        return new TimingDataset(byRun);
    }

    private Map<UUID, List<AnalyticsTimingInterval>> groupIntervals(List<AnalyticsTimingInterval> intervals) {
        if (intervals == null) return Map.of();
        return intervals.stream().collect(Collectors.groupingBy(AnalyticsTimingInterval::runId));
    }

    private IntervalTotal total(List<AnalyticsTimingInterval> intervals) {
        double minutes = 0;
        boolean complete = true;
        long completedCount = 0;
        for (AnalyticsTimingInterval interval : intervals) {
            if (interval.startedAt() == null || interval.finishedAt() == null
                    || interval.finishedAt().isBefore(interval.startedAt())) {
                complete = false;
                continue;
            }
            long millis = interval.activeMillis() == null
                    ? Duration.between(interval.startedAt(), interval.finishedAt()).toMillis()
                    : interval.activeMillis();
            minutes += millis / 60000.0;
            completedCount++;
        }
        return new IntervalTotal(minutes, complete, completedCount);
    }

    private long count(List<RunFacts> data, RunStatus status) {
        return data.stream().filter(fact -> fact.run().status() == status).count();
    }

    private Double rate(long count, long total) {
        return total == 0 ? null : round(100.0 * count / total);
    }

    private Double durationMinutes(AnalyticsRun run) {
        if (run.startedAt() == null || run.finishedAt() == null || run.finishedAt().isBefore(run.startedAt())) return null;
        return Duration.between(run.startedAt(), run.finishedAt()).toMillis() / 60000.0;
    }

    private TokenUsage tokenUsage(AnalyticsRun run) {
        JsonNode usage = knownTokenUsage(run.tokenUsageJson());
        if (usage == null) return new TokenUsage(null, null, null);
        JsonNode total = usage.path("total_tokens");
        Long totalValue = total.canConvertToLong() && total.asLong() >= 0 ? total.asLong() : null;
        return new TokenUsage(totalValue, tokenComponent(usage, "input_tokens"), tokenComponent(usage, "output_tokens"));
    }

    private JsonNode knownTokenUsage(String rawJson) {
        if (rawJson == null) return null;
        try {
            JsonNode usage = mapper.readTree(rawJson);
            if (usage == null || !usage.path("known").asBoolean(false) || usage.path("missing_node_executions").asInt(0) > 0) return null;
            return usage;
        } catch (Exception ignored) {
            return null;
        }
    }

    private Map<UUID, Long> loadCacheHits(List<UUID> runIds) {
        if (runIds.isEmpty()) return Map.of();
        Map<UUID, List<AnalyticsNodeTokenUsage>> byRun = runs.findAiNodeTokenUsage(runIds).stream()
                .collect(Collectors.groupingBy(AnalyticsNodeTokenUsage::runId));
        Map<UUID, Long> values = new HashMap<>();
        byRun.forEach((runId, executions) -> {
            long sum = 0;
            for (AnalyticsNodeTokenUsage execution : executions) {
                Long value = tokenComponent(knownTokenUsage(execution.tokenUsageJson()), "cached_input_tokens", "cache_read_input_tokens");
                // Coverage remains per run: an unknown execution makes its total unknown.
                if (value == null) return;
                sum += value;
            }
            values.put(runId, sum);
        });
        return values;
    }

    private TokenMetric tokenMetric(List<RunFacts> data, Function<RunFacts, Long> component) {
        List<Long> values = data.stream().map(component).filter(Objects::nonNull).toList();
        return new TokenMetric(values.isEmpty() ? null : values.stream().mapToLong(Long::longValue).sum(), values.size());
    }

    private Long tokenComponent(JsonNode usage, String... fields) {
        if (usage == null) return null;
        Long value = null;
        for (String field : fields) {
            JsonNode part = usage.path(field);
            if (part.isIntegralNumber() && part.canConvertToLong() && part.longValue() >= 0) {
                // Cache aliases can overlap within one execution, never across executions.
                value = value == null ? part.longValue() : Math.max(value, part.longValue());
            }
        }
        return value;
    }

    private double round(double value) { return Math.round(value * 10.0) / 10.0; }

    private Period period(String key) {
        int days = switch (key == null ? "30d" : key) {
            case "7d" -> 7;
            case "30d" -> 30;
            case "90d" -> 90;
            default -> throw new ValidationException("period must be one of: 7d, 30d, 90d");
        };
        Instant end = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant start = end.minus(Duration.ofDays(days));
        return new Period(start, end, start.minus(Duration.ofDays(days)), start);
    }

    private record Scope(List<Team> teams, List<Project> projects) {}
    private record TokenUsage(Long total, Long input, Long output) {}
    private record RunFacts(AnalyticsRun run, Double durationMinutes, RunTiming timing, TokenUsage tokens,
                            Long cacheHits, long reworkCount, long completedTakeoverCount) {}
    private record PercentileKey(String scopeKind, UUID teamId, String username) {}
    private record IntervalTotal(double minutes, boolean complete, long completedCount) {}
    private record RunTiming(double aiMinutes, boolean aiComplete, double humanMinutes, boolean humanComplete,
                             long aiCompletedCount, long aiNodeCount, long humanCompletedCount, long humanGateCount) {
        private Double aiAverage() { return aiCompletedCount == 0 ? null : aiMinutes / aiCompletedCount; }
    }
    private record TimingDataset(Map<UUID, RunTiming> byRun) {
        private RunTiming get(UUID runId) {
            return byRun.getOrDefault(runId, new RunTiming(0, true, 0, true, 0, 0, 0, 0));
        }
    }
}
