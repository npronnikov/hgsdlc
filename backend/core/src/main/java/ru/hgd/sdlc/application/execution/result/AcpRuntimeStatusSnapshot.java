package ru.hgd.sdlc.application.execution.result;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record AcpRuntimeStatusSnapshot(
        int maxLiveProcesses,
        int liveProcesses,
        int assistantLiveProcesses,
        int benchmarkLiveSessions,
        Map<String, Integer> byAgent,
        List<ProcessSnapshot> processes,
        Integer configuredThreads,
        Pool pool
) {
    public AcpRuntimeStatusSnapshot(int maxLiveProcesses, int liveProcesses, int assistantLiveProcesses,
            int benchmarkLiveSessions, Map<String, Integer> byAgent, List<ProcessSnapshot> processes) {
        this(maxLiveProcesses, liveProcesses, assistantLiveProcesses, benchmarkLiveSessions, byAgent, processes, null, null);
    }

    public AcpRuntimeStatusSnapshot withConfiguredThreads(int threads) {
        return new AcpRuntimeStatusSnapshot(maxLiveProcesses, liveProcesses, assistantLiveProcesses,
                benchmarkLiveSessions, byAgent, processes, threads, pool);
    }

    public AcpRuntimeStatusSnapshot {
        byAgent = byAgent == null ? Map.of() : Map.copyOf(byAgent);
        processes = processes == null ? List.of() : List.copyOf(processes);
    }

    public record Pool(int occupied, int runSlots, int assistantSlots, int assistantLimit,
                       int benchmarkSlots, int benchmarkLimit, int modelProbeSlots) {}

    public record ProcessSnapshot(
            UUID runId,
            String codingAgent,
            String command,
            String status
    ) {
    }
}
