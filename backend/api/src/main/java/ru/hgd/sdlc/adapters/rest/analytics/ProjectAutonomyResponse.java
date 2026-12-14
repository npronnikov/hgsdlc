package ru.hgd.sdlc.adapters.rest.analytics;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ru.hgd.sdlc.adapters.rest.analytics.ProjectAutonomyResponse.*;

public record ProjectAutonomyResponse(
        @JsonProperty("project_id") UUID projectId,
        @JsonProperty("period") AutonomyPeriodResponse period,
        @JsonProperty("summary") AutonomySummaryResponse summary,
        @JsonProperty("flows") List<AutonomyFlowRowResponse> flows
) {

    public record AutonomyPeriodResponse(
            @JsonProperty("key") String key,
            @JsonProperty("label") String label,
            @JsonProperty("timezone") String timezone,
            @JsonProperty("bucket_mode") String bucketMode,
            @JsonProperty("current_from") Instant currentFrom,
            @JsonProperty("current_to") Instant currentTo,
            @JsonProperty("previous_from") Instant previousFrom,
            @JsonProperty("previous_to") Instant previousTo
    ) {
    }

    public record AutonomySummaryResponse(
            @JsonProperty("successful_runs_current") long successfulRunsCurrent,
            @JsonProperty("successful_runs_previous") long successfulRunsPrevious,
            @JsonProperty("delta_successful_runs") long deltaSuccessfulRuns,
            @JsonProperty("successful_runs_with_gates_bypassed_current") long successfulRunsWithGatesBypassedCurrent,
            @JsonProperty("successful_runs_with_gates_bypassed_previous") long successfulRunsWithGatesBypassedPrevious,
            @JsonProperty("delta_successful_runs_with_gates_bypassed") long deltaSuccessfulRunsWithGatesBypassed,
            @JsonProperty("weighted_structural_autonomy_index_pct") long weightedStructuralAutonomyIndexPct,
            @JsonProperty("delta_weighted_structural_autonomy_index_pp") long deltaWeightedStructuralAutonomyIndexPp,
            @JsonProperty("avg_input_gate_instances_per_successful_run") double avgInputGateInstancesPerSuccessfulRun,
            @JsonProperty("delta_avg_input_gate_instances_per_successful_run") double deltaAvgInputGateInstancesPerSuccessfulRun,
            @JsonProperty("avg_approval_gate_instances_per_successful_run") double avgApprovalGateInstancesPerSuccessfulRun,
            @JsonProperty("delta_avg_approval_gate_instances_per_successful_run") double deltaAvgApprovalGateInstancesPerSuccessfulRun,
            @JsonProperty("avg_input_gate_wait_minutes_per_successful_run") double avgInputGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("delta_avg_input_gate_wait_minutes_per_successful_run") double deltaAvgInputGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("avg_approval_gate_wait_minutes_per_successful_run") double avgApprovalGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("delta_avg_approval_gate_wait_minutes_per_successful_run") double deltaAvgApprovalGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("input_gate_wait_minutes_total") long inputGateWaitMinutesTotal,
            @JsonProperty("approval_gate_wait_minutes_total") long approvalGateWaitMinutesTotal,
            @JsonProperty("rework_requested_count") long reworkRequestedCount,
            @JsonProperty("delta_rework_requested_count") long deltaReworkRequestedCount
    ) {
    }

    public record AutonomyFlowRowResponse(
            @JsonProperty("flow_canonical_name") String flowCanonicalName,
            @JsonProperty("row_status") String rowStatus,
            @JsonProperty("successful_runs_current") long successfulRunsCurrent,
            @JsonProperty("successful_runs_previous") long successfulRunsPrevious,
            @JsonProperty("delta_successful_runs") long deltaSuccessfulRuns,
            @JsonProperty("structural") AutonomyStructuralResponse structural,
            @JsonProperty("actual") AutonomyActualResponse actual,
            @JsonProperty("wait_time") AutonomyWaitTimeResponse waitTime,
            @JsonProperty("rework") AutonomyReworkResponse rework
    ) {
    }

    public record AutonomyStructuralResponse(
            @JsonProperty("nodes_avg") double nodesAvg,
            @JsonProperty("input_gates_avg") double inputGatesAvg,
            @JsonProperty("approval_gates_avg") double approvalGatesAvg,
            @JsonProperty("autonomy_index_pct_avg") long autonomyIndexPctAvg,
            @JsonProperty("delta_autonomy_index_pp") long deltaAutonomyIndexPp
    ) {
    }

    public record AutonomyActualResponse(
            @JsonProperty("avg_input_gate_instances_per_successful_run") double avgInputGateInstancesPerSuccessfulRun,
            @JsonProperty("delta_avg_input_gate_instances_per_successful_run") double deltaAvgInputGateInstancesPerSuccessfulRun,
            @JsonProperty("avg_approval_gate_instances_per_successful_run") double avgApprovalGateInstancesPerSuccessfulRun,
            @JsonProperty("delta_avg_approval_gate_instances_per_successful_run") double deltaAvgApprovalGateInstancesPerSuccessfulRun
    ) {
    }

    public record AutonomyWaitTimeResponse(
            @JsonProperty("input_gate_wait_minutes_total") long inputGateWaitMinutesTotal,
            @JsonProperty("approval_gate_wait_minutes_total") long approvalGateWaitMinutesTotal,
            @JsonProperty("avg_input_gate_wait_minutes_per_successful_run") double avgInputGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("delta_avg_input_gate_wait_minutes_per_successful_run") double deltaAvgInputGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("avg_approval_gate_wait_minutes_per_successful_run") double avgApprovalGateWaitMinutesPerSuccessfulRun,
            @JsonProperty("delta_avg_approval_gate_wait_minutes_per_successful_run") double deltaAvgApprovalGateWaitMinutesPerSuccessfulRun
    ) {
    }

    public record AutonomyReworkResponse(
            @JsonProperty("rework_requested_count") long reworkRequestedCount,
            @JsonProperty("delta_rework_requested_count") long deltaReworkRequestedCount
    ) {
    }
}
