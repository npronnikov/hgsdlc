package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

@Component
@Profile("e2e")
public class E2eStubCodingAgentSeed implements ApplicationRunner {

    private static final String E2E_SEED_ACTOR = "e2e-seed";

    private final SystemSettingStore systemSettingStore;
    private final AgentTemplateLoader agents;

    public E2eStubCodingAgentSeed(SystemSettingStore systemSettingStore, AgentTemplateLoader agents) {
        this.systemSettingStore = systemSettingStore;
        this.agents = agents;
    }

    @Override
    public void run(ApplicationArguments args) {
        systemSettingStore.updateRuntimeCodingAgent(agents.defaultCodingAgent(), E2E_SEED_ACTOR);
    }
}
