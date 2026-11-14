package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Component
@Profile("e2e")
public class E2eStubCodingAgentSeed implements ApplicationRunner {

    private static final String E2E_CODING_AGENT = "claude";
    private static final String E2E_SEED_ACTOR = "e2e-seed";

    private final SystemSettingStore systemSettingStore;
    private final String configuredWorkspaceRoot;

    public E2eStubCodingAgentSeed(
            SystemSettingStore systemSettingStore,
            @Value("${HGSDLC_E2E_WORKSPACE_ROOT:}") String configuredWorkspaceRoot
    ) {
        this.systemSettingStore = systemSettingStore;
        this.configuredWorkspaceRoot = configuredWorkspaceRoot;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        Path workspaceRoot;
        if (configuredWorkspaceRoot == null || configuredWorkspaceRoot.isBlank()) {
            workspaceRoot = Files.createTempDirectory("hgsdlc-e2e-workspace-");
        } else {
            workspaceRoot = Path.of(configuredWorkspaceRoot.trim());
            if (!workspaceRoot.isAbsolute()) {
                throw new IllegalArgumentException("HGSDLC_E2E_WORKSPACE_ROOT must be absolute");
            }
            workspaceRoot = Files.createDirectories(workspaceRoot).toRealPath();
        }
        systemSettingStore.updateWorkspaceRoot(workspaceRoot.toString(), E2E_SEED_ACTOR);
        systemSettingStore.updateRuntimeCodingAgent(E2E_CODING_AGENT, E2E_SEED_ACTOR);
    }
}
