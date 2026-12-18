package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.api.ApiModuleConfiguration;
import ru.hgd.sdlc.bootstrap.worker.WorkerModuleConfiguration;

@SpringBootConfiguration
@EnableAutoConfiguration
@Import({RuntimeCompositionConfiguration.class, RuntimeStartupConfiguration.class,
        ApiModuleConfiguration.class, WorkerModuleConfiguration.class,
        StandaloneRunConfiguration.class, StaticFrontendController.class})
public class HgdSdlcApplication {
    public static void main(String[] args) {
        RoleApplication.run(HgdSdlcApplication.class, ApplicationRole.STANDALONE, args);
    }
}
