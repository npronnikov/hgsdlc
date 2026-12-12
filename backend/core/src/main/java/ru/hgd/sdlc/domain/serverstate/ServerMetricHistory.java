package ru.hgd.sdlc.domain.serverstate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ServerMetricHistory(String workerId, List<Sample> samples, Sample latest) {
    public record Sample(Instant capturedAt, Double cpuPercent, long memUsedBytes, long memTotalBytes,
                         UUID incarnationId) {
        public static Sample fromEntity(ServerMetricSampleEntity sample) {
            return new Sample(sample.getCapturedAt(), sample.getCpuPercent(), sample.getMemUsedBytes(),
                    sample.getMemTotalBytes(), null);
        }
    }

    public record Worker(String workerId, UUID incarnationId, boolean online, String state, String shutdownState,
                         String workspaceRoot, long settingsAppliedRevision, Instant lastHeartbeatAt,
                         boolean scheduleLeader) {}

    public record WorkerLoad(String workerId, long queuedRuns, long runningRuns, int configuredCapacity) {}
}
