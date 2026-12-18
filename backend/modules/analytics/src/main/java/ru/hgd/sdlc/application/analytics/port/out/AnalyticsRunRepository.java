package ru.hgd.sdlc.application.analytics.port.out;

import ru.hgd.sdlc.application.analytics.result.AnalyticsRun;
import ru.hgd.sdlc.application.analytics.result.AnalyticsTimingInterval;
import ru.hgd.sdlc.application.analytics.result.AnalyticsInterventionCounts;
import ru.hgd.sdlc.application.analytics.result.AnalyticsHumanWaitPercentile;
import ru.hgd.sdlc.application.analytics.result.AnalyticsNodeTokenUsage;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface AnalyticsRunRepository {
    List<AnalyticsNodeTokenUsage> findAiNodeTokenUsage(Collection<UUID> runIds);

    List<AnalyticsRun> findFinished(Collection<UUID> projectIds, Instant from, Instant to);

    List<AnalyticsRun> findFinishedManualByUsername(Collection<UUID> projectIds, Instant from, Instant to,
                                                    String username);

    List<AnalyticsTimingInterval> findAiNodeIntervals(Collection<UUID> runIds);

    List<AnalyticsTimingInterval> findHumanWaitIntervals(Collection<UUID> runIds);

    List<AnalyticsInterventionCounts> findInterventionCounts(Collection<UUID> runIds);

    List<AnalyticsHumanWaitPercentile> findHumanWaitPercentiles(Collection<UUID> runIds);
}
