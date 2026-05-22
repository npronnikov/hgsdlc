package ru.hgd.sdlc.adapters.rest.analytics;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.project.result.ProjectAutonomyResult;
import ru.hgd.sdlc.application.analytics.result.TeamAnalyticsResult;
import ru.hgd.sdlc.adapters.rest.analytics.ProjectAutonomyResponse.*;

@Component
public class AnalyticsRestMapper {
    public ProjectAutonomyResponse toProjectAutonomyResponse(ProjectAutonomyResult result) {
        return new ProjectAutonomyResponse(
                result.projectId(),
                new AutonomyPeriodResponse(
                        result.period().key(),
                        result.period().label(),
                        result.period().timezone(),
                        result.period().bucketMode(),
                        result.period().currentFrom(),
                        result.period().currentTo(),
                        result.period().previousFrom(),
                        result.period().previousTo()
                ),
                new AutonomySummaryResponse(
                        result.summary().successfulRunsCurrent(),
                        result.summary().successfulRunsPrevious(),
                        result.summary().deltaSuccessfulRuns(),
                        result.summary().successfulRunsWithGatesBypassedCurrent(),
                        result.summary().successfulRunsWithGatesBypassedPrevious(),
                        result.summary().deltaSuccessfulRunsWithGatesBypassed(),
                        result.summary().weightedStructuralAutonomyIndexPct(),
                        result.summary().deltaWeightedStructuralAutonomyIndexPp(),
                        result.summary().avgInputGateInstancesPerSuccessfulRun(),
                        result.summary().deltaAvgInputGateInstancesPerSuccessfulRun(),
                        result.summary().avgApprovalGateInstancesPerSuccessfulRun(),
                        result.summary().deltaAvgApprovalGateInstancesPerSuccessfulRun(),
                        result.summary().avgInputGateWaitMinutesPerSuccessfulRun(),
                        result.summary().deltaAvgInputGateWaitMinutesPerSuccessfulRun(),
                        result.summary().avgApprovalGateWaitMinutesPerSuccessfulRun(),
                        result.summary().deltaAvgApprovalGateWaitMinutesPerSuccessfulRun(),
                        result.summary().inputGateWaitMinutesTotal(),
                        result.summary().approvalGateWaitMinutesTotal(),
                        result.summary().reworkRequestedCount(),
                        result.summary().deltaReworkRequestedCount()
                ),
                result.flows().stream()
                        .map((flow) -> new AutonomyFlowRowResponse(
                                flow.flowCanonicalName(),
                                flow.rowStatus(),
                                flow.successfulRunsCurrent(),
                                flow.successfulRunsPrevious(),
                                flow.deltaSuccessfulRuns(),
                                new AutonomyStructuralResponse(
                                        flow.structural().nodesAvg(),
                                        flow.structural().inputGatesAvg(),
                                        flow.structural().approvalGatesAvg(),
                                        flow.structural().autonomyIndexPctAvg(),
                                        flow.structural().deltaAutonomyIndexPp()
                                ),
                                new AutonomyActualResponse(
                                        flow.actual().avgInputGateInstancesPerSuccessfulRun(),
                                        flow.actual().deltaAvgInputGateInstancesPerSuccessfulRun(),
                                        flow.actual().avgApprovalGateInstancesPerSuccessfulRun(),
                                        flow.actual().deltaAvgApprovalGateInstancesPerSuccessfulRun()
                                ),
                                new AutonomyWaitTimeResponse(
                                        flow.waitTime().inputGateWaitMinutesTotal(),
                                        flow.waitTime().approvalGateWaitMinutesTotal(),
                                        flow.waitTime().avgInputGateWaitMinutesPerSuccessfulRun(),
                                        flow.waitTime().deltaAvgInputGateWaitMinutesPerSuccessfulRun(),
                                        flow.waitTime().avgApprovalGateWaitMinutesPerSuccessfulRun(),
                                        flow.waitTime().deltaAvgApprovalGateWaitMinutesPerSuccessfulRun()
                                ),
                                new AutonomyReworkResponse(
                                        flow.rework().reworkRequestedCount(),
                                        flow.rework().deltaReworkRequestedCount()
                                )
                        ))
                        .toList()
        );
    }

    public TeamAnalyticsResponse toResponse(TeamAnalyticsResult result) {
        return new TeamAnalyticsResponse(
                toResponse(result.period()),
                toResponse(result.summary()),
                result.teams().stream().map(this::toResponse).toList()
        );
    }

    private TeamAnalyticsResponse.Period toResponse(TeamAnalyticsResult.Period result) {
        return new TeamAnalyticsResponse.Period(
                result.currentFrom(),
                result.currentTo(),
                result.previousFrom(),
                result.previousTo()
        );
    }

    private TeamAnalyticsResponse.Metrics toResponse(TeamAnalyticsResult.Metrics result) {
        if (result == null) {
            return null;
        }
        return new TeamAnalyticsResponse.Metrics(
                result.successful(),
                result.failed(),
                result.cancelled(),
                result.previousSuccessful(),
                result.successRate(),
                result.previousSuccessRate(),
                result.medianDurationMinutes(),
                result.knownTokens(),
                result.tokenCoverage(),
                result.activeMembers(),
                result.currentMembers(),
                result.averageAiExecutionMinutes(),
                result.aiTimingCoverage(),
                result.averageHumanWaitMinutes(),
                result.humanWaitTimingCoverage(),
                result.reworkCount(),
                result.completedTakeoverCount(),
                result.applicationErrors(),
                result.humanErrors(),
                result.aiNodeCount(),
                result.humanGateCount(),
                new TeamAnalyticsResponse.TokenMetric(result.inputTokens().value(), result.inputTokens().coverage()),
                new TeamAnalyticsResponse.TokenMetric(result.outputTokens().value(), result.outputTokens().coverage()),
                new TeamAnalyticsResponse.TokenMetric(result.cacheHitTokens().value(), result.cacheHitTokens().coverage()),
                result.p90AverageHumanWaitMinutes()
        );
    }

    private TeamAnalyticsResponse.TeamRow toResponse(TeamAnalyticsResult.TeamRow result) {
        return new TeamAnalyticsResponse.TeamRow(
                result.id(),
                result.name(),
                toResponse(result.metrics()),
                result.members().stream().map(this::toResponse).toList(),
                toResponse(result.automation())
        );
    }

    private TeamAnalyticsResponse.MemberRow toResponse(TeamAnalyticsResult.MemberRow result) {
        return new TeamAnalyticsResponse.MemberRow(
                result.username(),
                result.displayName(),
                result.currentMember(),
                toResponse(result.metrics())
        );
    }

    public TeamAnalyticsResponse.Options toResponse(TeamAnalyticsResult.Options result) {
        return new TeamAnalyticsResponse.Options(
                result.teams().stream().map(this::toResponse).toList(),
                result.projects().stream().map(this::toResponse).toList()
        );
    }

    private TeamAnalyticsResponse.TeamOption toResponse(TeamAnalyticsResult.TeamOption result) {
        return new TeamAnalyticsResponse.TeamOption(
                result.id(),
                result.name()
        );
    }

    private TeamAnalyticsResponse.ProjectOption toResponse(TeamAnalyticsResult.ProjectOption result) {
        return new TeamAnalyticsResponse.ProjectOption(
                result.id(),
                result.name(),
                result.teamId()
        );
    }

    public TeamAnalyticsResponse.MemberRuns toResponse(TeamAnalyticsResult.MemberRuns result) {
        return new TeamAnalyticsResponse.MemberRuns(
                result.runs().stream().map(this::toResponse).toList()
        );
    }

    private TeamAnalyticsResponse.RunDetail toResponse(TeamAnalyticsResult.RunDetail result) {
        return new TeamAnalyticsResponse.RunDetail(
                result.id(),
                result.projectId(),
                result.projectName(),
                result.flow(),
                result.status(),
                result.finishedAt(),
                result.durationMinutes(),
                result.aiExecutionMinutes(),
                result.aiExecutionComplete(),
                result.humanWaitMinutes(),
                result.humanWaitComplete(),
                result.knownTokens(),
                result.errorCode(),
                result.averageAiExecutionMinutes(),
                result.reworkCount(),
                result.completedTakeoverCount()
        );
    }
}
