package ru.hgd.sdlc.application.analytics.result;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record TeamAnalyticsResult(Period period, Metrics summary, List<TeamRow> teams) {
    public record Period(Instant currentFrom, Instant currentTo, Instant previousFrom, Instant previousTo) {}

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

    public record MemberRow(String username, String displayName, boolean currentMember, Metrics metrics) {}

    public record Options(List<TeamOption> teams, List<ProjectOption> projects) {}
    public record TeamOption(UUID id, String name) {}
    public record ProjectOption(UUID id, String name, UUID teamId) {}

    public record MemberRuns(List<RunDetail> runs) {}
    public record RunDetail(UUID id, UUID projectId, String projectName, String flow, String status,
                            Instant finishedAt, Double durationMinutes,
                            Double aiExecutionMinutes, boolean aiExecutionComplete,
                            Double humanWaitMinutes, boolean humanWaitComplete,
                            Long knownTokens, String errorCode, Double averageAiExecutionMinutes,
                            long reworkCount, long completedTakeoverCount) {}
}
