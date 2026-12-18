package ru.hgd.sdlc.application.project;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.in.ProjectAutonomyQueryUseCase;
import ru.hgd.sdlc.application.analytics.port.out.ProjectAutonomyFacts;
import ru.hgd.sdlc.application.analytics.port.out.ProjectAutonomyFacts.Run;
import ru.hgd.sdlc.application.analytics.port.out.ProjectAutonomyFacts.Gate;
import ru.hgd.sdlc.application.project.query.GetProjectAutonomyQuery;
import ru.hgd.sdlc.application.project.result.ProjectAutonomyResult;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class ProjectAutonomyService implements ProjectAutonomyQueryUseCase {
    private static final String TIMEZONE = "UTC";
    private static final String BUCKET_MODE = "day";

    private final ProjectAutonomyFacts source;

    public ProjectAutonomyService(ProjectAutonomyFacts source) {
        this.source = source;
    }

    @Override
    @Transactional(readOnly = true)
    public ProjectAutonomyResult getAutonomy(GetProjectAutonomyQuery query) {
        UUID projectId = query == null ? null : query.projectId();
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        PeriodKey periodKey = PeriodKey.fromKey(query.periodKey());
        if (!source.projectExists(projectId)) throw new NotFoundException("Project not found: " + projectId);

        Instant utcTodayStart = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
        PeriodWindow window = PeriodWindow.of(periodKey, utcTodayStart);

        List<Run> currentRuns = source.completed(
                projectId,
                window.currentFrom(),
                window.currentTo()
        );
        List<Run> previousRuns = source.completed(
                projectId,
                window.previousFrom(),
                window.previousTo()
        );

        DatasetSummary currentSummary = summarize(currentRuns);
        DatasetSummary previousSummary = summarize(previousRuns);
        List<ProjectAutonomyResult.FlowRow> flowRows = buildFlowRows(currentSummary.flows(), previousSummary.flows());

        return new ProjectAutonomyResult(
                projectId,
                new ProjectAutonomyResult.Period(
                        periodKey.key,
                        periodKey.label,
                        TIMEZONE,
                        BUCKET_MODE,
                        window.currentFrom(),
                        window.currentTo(),
                        window.previousFrom(),
                        window.previousTo()
                ),
                new ProjectAutonomyResult.Summary(
                        currentSummary.successfulRuns(),
                        previousSummary.successfulRuns(),
                        currentSummary.successfulRuns() - previousSummary.successfulRuns(),
                        currentSummary.bypassedRuns(),
                        previousSummary.bypassedRuns(),
                        currentSummary.bypassedRuns() - previousSummary.bypassedRuns(),
                        currentSummary.weightedAutonomyPct(),
                        currentSummary.weightedAutonomyPct() - previousSummary.weightedAutonomyPct(),
                        currentSummary.avgInputGateInstancesPerRun(),
                        round2(currentSummary.avgInputGateInstancesPerRun() - previousSummary.avgInputGateInstancesPerRun()),
                        currentSummary.avgApprovalGateInstancesPerRun(),
                        round2(currentSummary.avgApprovalGateInstancesPerRun() - previousSummary.avgApprovalGateInstancesPerRun()),
                        currentSummary.avgInputGateWaitMinutesPerRun(),
                        round2(currentSummary.avgInputGateWaitMinutesPerRun() - previousSummary.avgInputGateWaitMinutesPerRun()),
                        currentSummary.avgApprovalGateWaitMinutesPerRun(),
                        round2(currentSummary.avgApprovalGateWaitMinutesPerRun() - previousSummary.avgApprovalGateWaitMinutesPerRun()),
                        currentSummary.inputGateWaitMinutesTotal(),
                        currentSummary.approvalGateWaitMinutesTotal(),
                        currentSummary.reworkRequestedCount(),
                        currentSummary.reworkRequestedCount() - previousSummary.reworkRequestedCount()
                ),
                flowRows
        );
    }

    private DatasetSummary summarize(List<Run> runs) {
        Map<UUID, List<Gate>> gatesByRunId = loadGates(runs);
        List<RunFacts> facts = runs.stream()
                .map((run) -> toFacts(run, gatesByRunId.getOrDefault(run.id(), List.of())))
                .toList();

        Map<String, FlowAggregate> flowMap = new HashMap<>();
        for (RunFacts fact : facts) {
            flowMap.computeIfAbsent(fact.flowCanonicalName(), (ignored) -> new FlowAggregate())
                    .add(fact);
        }

        long successfulRuns = facts.size();
        long bypassedRuns = facts.stream().filter(RunFacts::bypassed).count();
        long weightedAutonomyPct = roundPct(average(facts.stream().mapToDouble(RunFacts::structuralAutonomyPct).toArray()));
        double avgInputGateInstancesPerRun = divide(facts.stream().mapToLong(RunFacts::inputGateInstances).sum(), successfulRuns);
        double avgApprovalGateInstancesPerRun = divide(facts.stream().mapToLong(RunFacts::approvalGateInstances).sum(), successfulRuns);
        long inputGateWaitMinutesTotal = facts.stream().mapToLong(RunFacts::inputGateWaitMinutes).sum();
        long approvalGateWaitMinutesTotal = facts.stream().mapToLong(RunFacts::approvalGateWaitMinutes).sum();
        double avgInputGateWaitMinutesPerRun = divide(inputGateWaitMinutesTotal, successfulRuns);
        double avgApprovalGateWaitMinutesPerRun = divide(approvalGateWaitMinutesTotal, successfulRuns);
        long reworkRequestedCount = facts.stream().mapToLong(RunFacts::reworkRequestedCount).sum();

        Map<String, FlowSummary> flowSummaries = flowMap.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, (entry) -> entry.getValue().toSummary()));

        return new DatasetSummary(
                successfulRuns,
                bypassedRuns,
                weightedAutonomyPct,
                avgInputGateInstancesPerRun,
                avgApprovalGateInstancesPerRun,
                inputGateWaitMinutesTotal,
                approvalGateWaitMinutesTotal,
                avgInputGateWaitMinutesPerRun,
                avgApprovalGateWaitMinutesPerRun,
                reworkRequestedCount,
                flowSummaries
        );
    }

    private Map<UUID, List<Gate>> loadGates(List<Run> runs) {
        if (runs.isEmpty()) {
            return Map.of();
        }
        Collection<UUID> runIds = runs.stream().map(Run::id).toList();
        return source.gates(runIds).stream()
                .collect(Collectors.groupingBy(Gate::runId));
    }

    private RunFacts toFacts(Run run, List<Gate> gates) {
        long autonomyPct = run.totalNodes() == 0 ? 0
                : roundPct((1d - ((double) (run.inputGateCount() + run.approvalGateCount()) / run.totalNodes())) * 100d);
        long inputGateInstances = gates.stream().filter((gate) -> "HUMAN_INPUT".equals(gate.kind())).count();
        long approvalGateInstances = gates.stream().filter((gate) -> "HUMAN_APPROVAL".equals(gate.kind())).count();
        long inputGateWaitMinutes = gates.stream()
                .filter((gate) -> "HUMAN_INPUT".equals(gate.kind()))
                .mapToLong(this::waitMinutes)
                .sum();
        long approvalGateWaitMinutes = gates.stream()
                .filter((gate) -> "HUMAN_APPROVAL".equals(gate.kind()))
                .mapToLong(this::waitMinutes)
                .sum();
        long reworkRequestedCount = gates.stream()
                .filter((gate) -> "REWORK_REQUESTED".equals(gate.status()))
                .count();
        boolean bypassed = run.bypassed();

        return new RunFacts(
                run.flow(),
                run.totalNodes(),
                run.inputGateCount(),
                run.approvalGateCount(),
                autonomyPct,
                inputGateInstances,
                approvalGateInstances,
                inputGateWaitMinutes,
                approvalGateWaitMinutes,
                reworkRequestedCount,
                bypassed
        );
    }

    private List<ProjectAutonomyResult.FlowRow> buildFlowRows(
            Map<String, FlowSummary> currentFlows,
            Map<String, FlowSummary> previousFlows
    ) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        names.addAll(currentFlows.keySet());
        names.addAll(previousFlows.keySet());

        List<ProjectAutonomyResult.FlowRow> rows = names.stream()
                .map((name) -> toFlowRow(name, currentFlows.get(name), previousFlows.get(name)))
                .sorted(
                        Comparator.comparingLong(ProjectAutonomyResult.FlowRow::successfulRunsCurrent).reversed()
                                .thenComparing(Comparator.comparingLong(ProjectAutonomyResult.FlowRow::successfulRunsPrevious).reversed())
                                .thenComparing(ProjectAutonomyResult.FlowRow::flowCanonicalName)
                )
                .toList();
        return rows;
    }

    private ProjectAutonomyResult.FlowRow toFlowRow(String name, FlowSummary current, FlowSummary previous) {
        FlowSummary currentValue = current == null ? FlowSummary.empty() : current;
        FlowSummary previousValue = previous == null ? FlowSummary.empty() : previous;
        String rowStatus = current == null ? "gone" : previous == null ? "new" : "active";

        return new ProjectAutonomyResult.FlowRow(
                name,
                rowStatus,
                currentValue.successfulRuns(),
                previousValue.successfulRuns(),
                currentValue.successfulRuns() - previousValue.successfulRuns(),
                new ProjectAutonomyResult.Structural(
                        currentValue.nodesAvg(),
                        currentValue.inputGatesAvg(),
                        currentValue.approvalGatesAvg(),
                        currentValue.autonomyIndexPctAvg(),
                        currentValue.autonomyIndexPctAvg() - previousValue.autonomyIndexPctAvg()
                ),
                new ProjectAutonomyResult.Actual(
                        currentValue.avgInputGateInstancesPerRun(),
                        round2(currentValue.avgInputGateInstancesPerRun() - previousValue.avgInputGateInstancesPerRun()),
                        currentValue.avgApprovalGateInstancesPerRun(),
                        round2(currentValue.avgApprovalGateInstancesPerRun() - previousValue.avgApprovalGateInstancesPerRun())
                ),
                new ProjectAutonomyResult.WaitTime(
                        currentValue.inputGateWaitMinutesTotal(),
                        currentValue.approvalGateWaitMinutesTotal(),
                        currentValue.avgInputGateWaitMinutesPerRun(),
                        round2(currentValue.avgInputGateWaitMinutesPerRun() - previousValue.avgInputGateWaitMinutesPerRun()),
                        currentValue.avgApprovalGateWaitMinutesPerRun(),
                        round2(currentValue.avgApprovalGateWaitMinutesPerRun() - previousValue.avgApprovalGateWaitMinutesPerRun())
                ),
                new ProjectAutonomyResult.Rework(
                        currentValue.reworkRequestedCount(),
                        currentValue.reworkRequestedCount() - previousValue.reworkRequestedCount()
                )
        );
    }

    private long waitMinutes(Gate gate) {
        Instant openedAt = gate.openedAt();
        Instant closedAt = gate.closedAt();
        if (openedAt == null || closedAt == null || closedAt.isBefore(openedAt)) {
            return 0L;
        }
        return ChronoUnit.MINUTES.between(openedAt, closedAt);
    }

    private double divide(long numerator, long denominator) {
        if (denominator <= 0) {
            return 0d;
        }
        return round2((double) numerator / (double) denominator);
    }

    private double average(double[] values) {
        if (values.length == 0) {
            return 0d;
        }
        double sum = 0d;
        for (double value : values) {
            sum += value;
        }
        return sum / values.length;
    }

    private long roundPct(double value) {
        return Math.round(value);
    }

    private double round2(double value) {
        return Math.round(value * 100d) / 100d;
    }

    private record RunFacts(
            String flowCanonicalName,
            int totalNodes,
            int inputGateCountStructural,
            int approvalGateCountStructural,
            long structuralAutonomyPct,
            long inputGateInstances,
            long approvalGateInstances,
            long inputGateWaitMinutes,
            long approvalGateWaitMinutes,
            long reworkRequestedCount,
            boolean bypassed
    ) {
    }

    private record DatasetSummary(
            long successfulRuns,
            long bypassedRuns,
            long weightedAutonomyPct,
            double avgInputGateInstancesPerRun,
            double avgApprovalGateInstancesPerRun,
            long inputGateWaitMinutesTotal,
            long approvalGateWaitMinutesTotal,
            double avgInputGateWaitMinutesPerRun,
            double avgApprovalGateWaitMinutesPerRun,
            long reworkRequestedCount,
            Map<String, FlowSummary> flows
    ) {
    }

    private record FlowSummary(
            long successfulRuns,
            double nodesAvg,
            double inputGatesAvg,
            double approvalGatesAvg,
            long autonomyIndexPctAvg,
            double avgInputGateInstancesPerRun,
            double avgApprovalGateInstancesPerRun,
            long inputGateWaitMinutesTotal,
            long approvalGateWaitMinutesTotal,
            double avgInputGateWaitMinutesPerRun,
            double avgApprovalGateWaitMinutesPerRun,
            long reworkRequestedCount
    ) {
        private static FlowSummary empty() {
            return new FlowSummary(0, 0d, 0d, 0d, 0L, 0d, 0d, 0L, 0L, 0d, 0d, 0L);
        }
    }

    private final class FlowAggregate {
        private final List<RunFacts> runs = new ArrayList<>();

        private void add(RunFacts facts) {
            runs.add(facts);
        }

        private FlowSummary toSummary() {
            long successfulRuns = runs.size();
            return new FlowSummary(
                    successfulRuns,
                    round2(runs.stream().mapToInt(RunFacts::totalNodes).average().orElse(0d)),
                    round2(runs.stream().mapToInt(RunFacts::inputGateCountStructural).average().orElse(0d)),
                    round2(runs.stream().mapToInt(RunFacts::approvalGateCountStructural).average().orElse(0d)),
                    roundPct(runs.stream().mapToLong(RunFacts::structuralAutonomyPct).average().orElse(0d)),
                    divide(runs.stream().mapToLong(RunFacts::inputGateInstances).sum(), successfulRuns),
                    divide(runs.stream().mapToLong(RunFacts::approvalGateInstances).sum(), successfulRuns),
                    runs.stream().mapToLong(RunFacts::inputGateWaitMinutes).sum(),
                    runs.stream().mapToLong(RunFacts::approvalGateWaitMinutes).sum(),
                    divide(runs.stream().mapToLong(RunFacts::inputGateWaitMinutes).sum(), successfulRuns),
                    divide(runs.stream().mapToLong(RunFacts::approvalGateWaitMinutes).sum(), successfulRuns),
                    runs.stream().mapToLong(RunFacts::reworkRequestedCount).sum()
            );
        }
    }

    private record PeriodWindow(
            Instant currentFrom,
            Instant currentTo,
            Instant previousFrom,
            Instant previousTo
    ) {
        private static PeriodWindow of(PeriodKey periodKey, Instant utcTodayStart) {
            Instant currentFrom = utcTodayStart.minus(periodKey.days, ChronoUnit.DAYS);
            Instant previousFrom = utcTodayStart.minus(periodKey.days * 2L, ChronoUnit.DAYS);
            return new PeriodWindow(currentFrom, utcTodayStart, previousFrom, currentFrom);
        }
    }

    private enum PeriodKey {
        DAYS_7("7d", "Last 7 days", 7),
        DAYS_30("30d", "Last 30 days", 30),
        DAYS_90("90d", "Last 90 days", 90);

        private final String key;
        private final String label;
        private final int days;

        PeriodKey(String key, String label, int days) {
            this.key = key;
            this.label = label;
            this.days = days;
        }

        private static PeriodKey fromKey(String value) {
            if (value == null || value.isBlank()) {
                return DAYS_30;
            }
            for (PeriodKey candidate : values()) {
                if (candidate.key.equals(value)) {
                    return candidate;
                }
            }
            throw new ValidationException("period must be one of: 7d, 30d, 90d");
        }
    }
}
