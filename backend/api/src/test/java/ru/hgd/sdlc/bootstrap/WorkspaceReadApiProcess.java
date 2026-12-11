package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
@Import({CoreModuleConfiguration.class, ApiRunWorkspaceConfiguration.class})
class WorkspaceReadApiProcess {
    public static void main(String[] args) throws IOException {
        var loader = WorkspaceReadApiProcess.class.getClassLoader();
        if (loader.getResource("ru/hgd/sdlc/bootstrap/HgdSdlcApplication.class") != null
                || loader.getResource("ru/hgd/sdlc/application/execution/service/RunCodeViewService.class") != null) {
            throw new IllegalStateException("Workspace API fixture must run without root or worker classes");
        }

        var context = SpringApplication.run(WorkspaceReadApiProcess.class, args);
        Files.createFile(Path.of(context.getEnvironment().getRequiredProperty("hgsdlc.workspace-read-fixture.ready-file")));
    }
}
