package ru.hgd.sdlc.application.analytics.port.out;

import ru.hgd.sdlc.application.analytics.result.AnalyticsRun;
import ru.hgd.sdlc.application.analytics.result.AnalyticsTimingInterval;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface AnalyticsRunRepository {
    List<AnalyticsRun> findFinished(Collection<UUID> projectIds, Instant from, Instant to);

    List<AnalyticsTimingInterval> findAiNodeIntervals(Collection<UUID> runIds);

    List<AnalyticsTimingInterval> findHumanWaitIntervals(Collection<UUID> runIds);
}
