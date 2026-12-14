package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimeStatusPort;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;

@Service
public class AcpRuntimeStatusService implements AcpRuntimeStatusPort {
    private final AcpProcessManager processManager;

    public AcpRuntimeStatusService(AcpProcessManager processManager) {
        this.processManager = processManager;
    }

    @Override
    public AcpRuntimeStatusSnapshot snapshot() {
        return processManager.snapshot();
    }
}
