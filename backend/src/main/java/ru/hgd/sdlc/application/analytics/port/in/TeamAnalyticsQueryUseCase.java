package ru.hgd.sdlc.application.analytics.port.in;

import ru.hgd.sdlc.application.analytics.result.TeamAnalyticsResult;
import java.util.UUID;

public interface TeamAnalyticsQueryUseCase {
    TeamAnalyticsResult.Options options();
    TeamAnalyticsResult teams(String periodKey, UUID teamId, UUID projectId);
    TeamAnalyticsResult.MemberRuns memberRuns(String periodKey, UUID teamId, UUID projectId, String username);
}
