package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CheckState;
import ru.hgd.sdlc.application.execution.service.CodingAgentCheckService;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Profile("e2e")
public class E2eStubCodingAgentSeed implements ApplicationRunner {

    private static final String E2E_SEED_ACTOR = "e2e-seed";

    private final SystemSettingStore systemSettingStore;
    private final String configuredWorkspaceRoot;
    private final String configuredCodingAgent;
    private final ObjectProvider<CodingAgentCheckService> checks;

    public E2eStubCodingAgentSeed(
            SystemSettingStore systemSettingStore,
            ObjectProvider<CodingAgentCheckService> checks,
            @Value("${HGSDLC_E2E_WORKSPACE_ROOT:}") String configuredWorkspaceRoot,
            @Value("${HGSDLC_E2E_CODING_AGENT:claude}") String configuredCodingAgent
    ) {
        this.systemSettingStore = systemSettingStore;
        this.checks = checks;
        this.configuredWorkspaceRoot = configuredWorkspaceRoot;
        this.configuredCodingAgent = configuredCodingAgent;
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
        systemSettingStore.updateRuntimeCodingAgent(configuredCodingAgent, E2E_SEED_ACTOR);
        // The assistant launches a separate ACP process even when Run execution is stubbed.
        Path stub = new ClassPathResource("assistant-acp.cjs").getFile().toPath().toRealPath();
        String agent = systemSettingStore.getRuntimeCodingAgent();
        if (!CodingAgents.isSupported(agent)) throw new IllegalArgumentException("Unknown E2E coding agent");
        String command = "node '" + stub.toString().replace("'", "'\\''") + "' " + agent;
        systemSettingStore.updateRuntimeAgentLaunchCommand(agent, command, E2E_SEED_ACTOR);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seedModelCatalog() throws InterruptedException {
        var service = checks.getIfAvailable();
        if (service == null) {
            return;
        }
        var check = service.start();
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            var status = service.status(check.checkId());
            if (status.state() == CheckState.SUCCEEDED) {
                return;
            }
            if (status.state() == CheckState.FAILED || status.state() == CheckState.SUPERSEDED) {
                throw new IllegalStateException("E2E model catalog failed: " + status.state());
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("E2E model catalog did not publish");
    }
}
