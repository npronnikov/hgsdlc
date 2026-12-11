package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.settings.AcpCapacityLimits;

public interface AcpProcessSettings {
    AcpCapacityLimits getAcpCapacityLimits();

    int getAiTimeoutSeconds();

    String getRuntimeAgentLaunchCommand(String codingAgent);
}
