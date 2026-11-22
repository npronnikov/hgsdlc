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
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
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
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class TeamAnalyticsService implements TeamAnalyticsQueryUseCase {
    private final TeamRepository teamRepository;
    private final ProjectRepository projects;
    private final UserRepository users;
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
        TimingDataset timings = loadTimings(allRuns);
        List<UUID> currentRunIds = allRuns.stream().filter(r -> !r.finishedAt().isBefore(period.currentFrom()))
                .map(AnalyticsRun::id).toList();
        Map<UUID, AnalyticsInterventionCounts> interventions = loadInterventions(currentRunIds);
        Map<UUID, Long> cacheHits = loadCacheHits(currentRunIds);
        Map<PercentileKey, Double> percentiles = currentRunIds.isEmpty() ? Map.of() :
                runs.findHumanWaitPercentiles(currentRunIds).stream().filter(row -> row.value() != null)
                        .collect(Collectors.toMap(row -> new PercentileKey(row.scopeKind(), row.teamId(), row.username()),
                                AnalyticsHumanWaitPercentile::value));
        List<User> allUsers = users.findAllByOrderByCreatedAtAsc();
        Map<String, String> names = allUsers.stream().collect(Collectors.toMap(User::getUsername, User::getDisplayName));
        Map<UUID, UUID> projectTeams = scope.projects().stream().collect(Collectors.toMap(Project::getId, Project::getTeamId));
        List<TeamRow> rows = new ArrayList<>();
        for (Team team : scope.teams()) {
            List<AnalyticsRun> teamRuns = allRuns.stream().filter(r -> team.getId().equals(projectTeams.get(r.projectId()))).toList();
            List<AnalyticsRun> humanRuns = teamRuns.stream().filter(r -> !r.automated()).toList();
            List<AnalyticsRun> automatedRuns = teamRuns.stream().filter(AnalyticsRun::automated).toList();
            Set<String> roster = allUsers.stream().filter(u -> team.getId().equals(u.getTeamId()) && u.isEnabled())
                    .map(User::getUsername).collect(Collectors.toSet());
            Set<String> initiators = new TreeSet<>(roster);
            humanRuns.forEach(r -> initiators.add(r.username()));
            List<MemberRow> members = initiators.stream().map(name -> new MemberRow(name,
                    names.getOrDefault(name, name), roster.contains(name),
                    metrics(humanRuns.stream().filter(r -> name.equals(r.username())).toList(), period,
                            roster.contains(name) ? 1 : 0, timings, interventions, cacheHits,
                            percentiles.get(new PercentileKey("MEMBER", team.getId(), name)))))
                    .toList();
            rows.add(new TeamRow(team.getId(), team.getName(), metrics(teamRuns, period, roster.size(), timings, interventions, cacheHits,
                    percentiles.get(new PercentileKey("TEAM", team.getId(), null))), members,
                    automatedRuns.isEmpty() ? null : metrics(automatedRuns, period, 0, timings, interventions, cacheHits,
                            percentiles.get(new PercentileKey("AUTOMATION", team.getId(), null)))));
        }
        long rosterCount = rows.stream().mapToLong(t -> t.metrics().currentMembers()).sum();
        return new TeamAnalyticsResult(period, metrics(allRuns, period, rosterCount, timings, interventions, cacheHits,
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
        List<AnalyticsRun> memberRuns = load(scope, period.currentFrom(), period.currentTo()).stream()
                .filter(r -> !r.automated() && username.equals(r.username()))
                .toList();
        TimingDataset timings = loadTimings(memberRuns);
        Map<UUID, AnalyticsInterventionCounts> interventions = loadInterventions(memberRuns.stream().map(AnalyticsRun::id).toList());
        return new MemberRuns(memberRuns.stream()
                .map(r -> new RunDetail(r.id(), r.projectId(), projectNames.get(r.projectId()), r.flow(), r.status().name(),
                        r.finishedAt(), durationMinutes(r), timings.get(r.id()).aiMinutes(), timings.get(r.id()).aiComplete(),
                        timings.get(r.id()).humanMinutes(), timings.get(r.id()).humanComplete(),
                        tokens(r), r.errorCode(),
                        timings.get(r.id()).aiAverage(),
                        interventions.getOrDefault(r.id(), new AnalyticsInterventionCounts(r.id(), 0, 0)).reworkCount(),
                        interventions.getOrDefault(r.id(), new AnalyticsInterventionCounts(r.id(), 0, 0)).completedTakeoverCount())).toList());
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

    private Metrics metrics(List<AnalyticsRun> all, Period period, long rosterCount, TimingDataset timings,
                            Map<UUID, AnalyticsInterventionCounts> interventions, Map<UUID, Long> cacheHits, Double p90HumanWaitAverage) {
        List<AnalyticsRun> current = all.stream().filter(r -> !r.finishedAt().isBefore(period.currentFrom())).toList();
        List<AnalyticsRun> previous = all.stream().filter(r -> r.finishedAt().isBefore(period.currentFrom())).toList();
        long successful = count(current, RunStatus.COMPLETED);
        long failed = failures(current);
        long cancelled = count(current, RunStatus.CANCELLED);
        long previousSuccessful = count(previous, RunStatus.COMPLETED);
        List<Double> durations = current.stream().filter(r -> r.status() == RunStatus.COMPLETED)
                .map(this::durationMinutes).filter(Objects::nonNull).sorted().toList();
        List<Long> knownTokens = current.stream().map(this::tokens).filter(Objects::nonNull).toList();
        long aiCoverage = current.stream().map(r -> timings.get(r.id())).mapToLong(RunTiming::aiCompletedCount).sum();
        long aiNodeCount = current.stream().map(r -> timings.get(r.id())).mapToLong(RunTiming::aiNodeCount).sum();
        double aiMinutes = current.stream().map(r -> timings.get(r.id())).mapToDouble(RunTiming::aiMinutes).sum();
        long humanCoverage = current.stream().map(r -> timings.get(r.id())).mapToLong(RunTiming::humanCompletedCount).sum();
        long humanGateCount = current.stream().map(r -> timings.get(r.id())).mapToLong(RunTiming::humanGateCount).sum();
        double humanMinutes = current.stream().map(r -> timings.get(r.id())).mapToDouble(RunTiming::humanMinutes).sum();
        Double median = durations.isEmpty() ? null : (durations.get((durations.size() - 1) / 2) + durations.get(durations.size() / 2)) / 2;
        return new Metrics(successful, failed, cancelled, previousSuccessful, rate(successful, current.size()),
                rate(previousSuccessful, previous.size()), median,
                knownTokens.isEmpty() ? null : knownTokens.stream().mapToLong(Long::longValue).sum(), knownTokens.size(),
                current.stream().filter(r -> !r.automated()).map(AnalyticsRun::username).distinct().count(), rosterCount,
                aiCoverage == 0 ? null : aiMinutes / aiCoverage, aiCoverage,
                humanCoverage == 0 ? null : humanMinutes / humanCoverage, humanCoverage,
                current.stream().map(r -> interventions.get(r.id())).filter(Objects::nonNull)
                        .mapToLong(AnalyticsInterventionCounts::reworkCount).sum(),
                current.stream().map(r -> interventions.get(r.id())).filter(Objects::nonNull)
                        .mapToLong(AnalyticsInterventionCounts::completedTakeoverCount).sum(),
                countErrors(current, errorProperties.getApplicationErrorCodes()),
                countErrors(current, errorProperties.getHumanErrorCodes()), aiNodeCount, humanGateCount,
                tokenMetric(current, "input_tokens"), tokenMetric(current, "output_tokens"),
                cacheHitMetric(current, cacheHits), p90HumanWaitAverage);
    }

    private long countErrors(List<AnalyticsRun> data, Set<String> codes) {
        return data.stream().filter(run -> run.status() == RunStatus.FAILED || run.status() == RunStatus.CRASHED)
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

    private long count(List<AnalyticsRun> data, RunStatus status) {
        return data.stream().filter(r -> r.status() == status).count();
    }

    private long failures(List<AnalyticsRun> data) {
        return count(data, RunStatus.FAILED) + count(data, RunStatus.CRASHED);
    }

    private Double rate(long count, long total) {
        return total == 0 ? null : round(100.0 * count / total);
    }

    private Double durationMinutes(AnalyticsRun run) {
        if (run.startedAt() == null || run.finishedAt() == null || run.finishedAt().isBefore(run.startedAt())) return null;
        return Duration.between(run.startedAt(), run.finishedAt()).toMillis() / 60000.0;
    }

    private Long tokens(AnalyticsRun run) {
        if (run.tokenUsageJson() == null) return null;
        try {
            JsonNode node = mapper.readTree(run.tokenUsageJson());
            if (!node.path("known").asBoolean(false) || !node.path("total_tokens").canConvertToLong()
                    || node.path("missing_node_executions").asInt(0) > 0) return null;
            long value = node.path("total_tokens").asLong();
            return value < 0 ? null : value;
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
                Long value = tokenComponent(execution.tokenUsageJson(), "cached_input_tokens", "cache_read_input_tokens");
                // Coverage remains per run: an unknown execution makes its total unknown.
                if (value == null) return;
                sum += value;
            }
            values.put(runId, sum);
        });
        return values;
    }

    private TokenMetric cacheHitMetric(List<AnalyticsRun> data, Map<UUID, Long> cacheHits) {
        List<Long> values = data.stream().map(run -> cacheHits.get(run.id())).filter(Objects::nonNull).toList();
        return new TokenMetric(values.isEmpty() ? null : values.stream().mapToLong(Long::longValue).sum(), values.size());
    }

    private TokenMetric tokenMetric(List<AnalyticsRun> data, String field) {
        List<Long> values = data.stream().map(run -> tokenComponent(run.tokenUsageJson(), field))
                .filter(Objects::nonNull).toList();
        return new TokenMetric(values.isEmpty() ? null : values.stream().mapToLong(Long::longValue).sum(), values.size());
    }

    private Long tokenComponent(String rawJson, String... fields) {
        if (rawJson == null) return null;
        try {
            JsonNode usage = mapper.readTree(rawJson);
            if (!usage.path("known").asBoolean(false) || usage.path("missing_node_executions").asInt(0) > 0) return null;
            Long value = null;
            for (String field : fields) {
                JsonNode part = usage.path(field);
                if (part.isIntegralNumber() && part.canConvertToLong() && part.longValue() >= 0) {
                    // Cache aliases can overlap within one execution, never across executions.
                    value = value == null ? part.longValue() : Math.max(value, part.longValue());
                }
            }
            return value;
        } catch (Exception ignored) {
            return null;
        }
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
