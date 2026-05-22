package ru.hgd.sdlc.adapters.rest.analytics;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record TeamAnalyticsResponse(Period period, Metrics summary, List<TeamRow> teams) {
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Period(Instant currentFrom, Instant currentTo, Instant previousFrom, Instant previousTo) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Metrics(long successful, long failed, long cancelled, long previousSuccessful,
                          Double successRate, Double previousSuccessRate, Double medianDurationMinutes,
                          Long knownTokens, long tokenCoverage, long activeMembers, long currentMembers,
                          Double averageAiExecutionMinutes, long aiTimingCoverage,
                          Double averageHumanWaitMinutes, long humanWaitTimingCoverage,
                          long reworkCount, long completedTakeoverCount,
                          long applicationErrors, long humanErrors, long aiNodeCount, long humanGateCount,
                          TokenMetric inputTokens, TokenMetric outputTokens, TokenMetric cacheHitTokens,
                          Double p90AverageHumanWaitMinutes) {}

    public record TokenMetric(Long value, long coverage) {}

    public record TeamRow(UUID id, String name, Metrics metrics, List<MemberRow> members, Metrics automation) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record MemberRow(String username, String displayName, boolean currentMember, Metrics metrics) {}

    public record Options(List<TeamOption> teams, List<ProjectOption> projects) {}
    public record TeamOption(UUID id, String name) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ProjectOption(UUID id, String name, UUID teamId) {}

    public record MemberRuns(List<RunDetail> runs) {}
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RunDetail(UUID id, UUID projectId, String projectName, String flow, String status,
                            Instant finishedAt, Double durationMinutes,
                            Double aiExecutionMinutes, boolean aiExecutionComplete,
                            Double humanWaitMinutes, boolean humanWaitComplete,
                            Long knownTokens, String errorCode, Double averageAiExecutionMinutes,
                            long reworkCount, long completedTakeoverCount) {}
}
