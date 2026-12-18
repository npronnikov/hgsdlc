package ru.hgd.sdlc.application.project.port.in;

import java.util.UUID;

public interface ProjectSettingsCommands {
    int clearScmProviderId(UUID scmProviderId);
    boolean setOutboundWebhooksEnabled(UUID projectId, boolean enabled);
}
