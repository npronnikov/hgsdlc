package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

@Component
@Profile("e2e")
public class E2eStubCodingAgentSeed implements ApplicationRunner {

    private static final String E2E_CODING_AGENT = "claude";
    private static final String E2E_SEED_ACTOR = "e2e-seed";

    private final SystemSettingStore systemSettingStore;

    public E2eStubCodingAgentSeed(SystemSettingStore systemSettingStore) {
        this.systemSettingStore = systemSettingStore;
    }

    @Override
    public void run(ApplicationArguments args) {
        systemSettingStore.updateRuntimeCodingAgent(E2E_CODING_AGENT, E2E_SEED_ACTOR);
    }
}
