package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.RunOwnerDataController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceReadController;
import ru.hgd.sdlc.adapters.rest.runtime.RunWorkspaceWriteController;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({RunWorkspaceReadController.class, RunWorkspaceWriteController.class, RunOwnerDataController.class,
        WorkerOwnerReadConfiguration.class})
public class ApiRunWorkspaceConfiguration {
}
