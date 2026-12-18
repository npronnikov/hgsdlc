package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.worker.WorkerHttpConfiguration;
import ru.hgd.sdlc.bootstrap.worker.WorkerModuleConfiguration;

@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
@Import({RuntimeCompositionConfiguration.class, RuntimeStartupConfiguration.class,
        WorkerModuleConfiguration.class, WorkerHttpConfiguration.class})
public class WorkerApplication {
    public static void main(String[] args) {
        RoleApplication.run(WorkerApplication.class, ApplicationRole.WORKER, args);
    }
}
