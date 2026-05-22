package ru.hgd.sdlc.application.project.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ProjectAutonomyResult(
        UUID projectId,
        Period period,
        Summary summary,
        List<FlowRow> flows
) {
    public record Period(
            String key,
            String label,
            String timezone,
            String bucketMode,
            Instant currentFrom,
            Instant currentTo,
            Instant previousFrom,
            Instant previousTo
    ) {
    }

    public record Summary(
            long successfulRunsCurrent,
            long successfulRunsPrevious,
            long deltaSuccessfulRuns,
            long successfulRunsWithGatesBypassedCurrent,
            long successfulRunsWithGatesBypassedPrevious,
            long deltaSuccessfulRunsWithGatesBypassed,
            long weightedStructuralAutonomyIndexPct,
            long deltaWeightedStructuralAutonomyIndexPp,
            double avgInputGateInstancesPerSuccessfulRun,
            double deltaAvgInputGateInstancesPerSuccessfulRun,
            double avgApprovalGateInstancesPerSuccessfulRun,
            double deltaAvgApprovalGateInstancesPerSuccessfulRun,
            double avgInputGateWaitMinutesPerSuccessfulRun,
            double deltaAvgInputGateWaitMinutesPerSuccessfulRun,
            double avgApprovalGateWaitMinutesPerSuccessfulRun,
            double deltaAvgApprovalGateWaitMinutesPerSuccessfulRun,
            long inputGateWaitMinutesTotal,
            long approvalGateWaitMinutesTotal,
            long reworkRequestedCount,
            long deltaReworkRequestedCount
    ) {
    }

    public record FlowRow(
            String flowCanonicalName,
            String rowStatus,
            long successfulRunsCurrent,
            long successfulRunsPrevious,
            long deltaSuccessfulRuns,
            Structural structural,
            Actual actual,
            WaitTime waitTime,
            Rework rework
    ) {
    }

    public record Structural(
            double nodesAvg,
            double inputGatesAvg,
            double approvalGatesAvg,
            long autonomyIndexPctAvg,
            long deltaAutonomyIndexPp
    ) {
    }

    public record Actual(
            double avgInputGateInstancesPerSuccessfulRun,
            double deltaAvgInputGateInstancesPerSuccessfulRun,
            double avgApprovalGateInstancesPerSuccessfulRun,
            double deltaAvgApprovalGateInstancesPerSuccessfulRun
    ) {
    }

    public record WaitTime(
            long inputGateWaitMinutesTotal,
            long approvalGateWaitMinutesTotal,
            double avgInputGateWaitMinutesPerSuccessfulRun,
            double deltaAvgInputGateWaitMinutesPerSuccessfulRun,
            double avgApprovalGateWaitMinutesPerSuccessfulRun,
            double deltaAvgApprovalGateWaitMinutesPerSuccessfulRun
    ) {
    }

    public record Rework(
            long reworkRequestedCount,
            long deltaReworkRequestedCount
    ) {
    }
}
