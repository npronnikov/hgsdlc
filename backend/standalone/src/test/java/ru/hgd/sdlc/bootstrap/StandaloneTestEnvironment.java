package ru.hgd.sdlc.bootstrap;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;

public class StandaloneTestEnvironment implements ApplicationContextInitializer<GenericApplicationContext> {
    @Override
    public void initialize(GenericApplicationContext context) {
        try {
            var workspace = Files.createTempDirectory("hgsdlc-test-");
            var lease = new AtomicReference<WorkerWorkspaceLease>();
            var beans = context.getDefaultListableBeanFactory();
            beans.addBeanPostProcessor(new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof WorkerProcessConfiguration.WorkerProcessResources resources) {
                        lease.set(resources.lease());
                    }
                    return bean;
                }
            });
            // The production process holds the lease for the JVM lifetime. Tests discard the volume after shutdown.
            beans.registerDisposableBean("standaloneTestWorkspace", () -> {
                try {
                    var workspaceLease = lease.get();
                    if (workspaceLease != null) {
                        workspaceLease.close();
                    }
                } finally {
                    FileSystemUtils.deleteRecursively(workspace);
                }
            });
            TestPropertyValues.of(
                    "spring.datasource.url=jdbc:h2:mem:" + workspace.getFileName() + ";MODE=PostgreSQL",
                    "hgsdlc.application.role=standalone",
                    "hgsdlc.worker.id=",
                    "hgsdlc.worker.standalone-id=worker_solo",
                    "hgsdlc.worker.workspace-root=" + workspace,
                    "hgsdlc.worker.workspace-volume-id=",
                    "catalog.seed.repo-url="
            ).applyTo(context);
        } catch (IOException failure) {
            throw new UncheckedIOException("Create standalone test workspace", failure);
        }
    }
}
