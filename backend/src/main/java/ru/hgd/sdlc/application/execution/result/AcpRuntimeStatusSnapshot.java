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
        List<ProcessSnapshot> processes
) {
    public AcpRuntimeStatusSnapshot {
        byAgent = byAgent == null ? Map.of() : Map.copyOf(byAgent);
        processes = processes == null ? List.of() : List.copyOf(processes);
    }

    public record ProcessSnapshot(
            UUID runId,
            String codingAgent,
            String command,
            String status
    ) {
    }
}
