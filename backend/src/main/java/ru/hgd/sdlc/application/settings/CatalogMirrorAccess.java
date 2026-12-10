package ru.hgd.sdlc.application.settings;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRuntimeSchedule;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

@Component
public class CatalogMirrorAccess {
    // Catalog launches share one activity identity distinct from generated Run IDs.
    static final UUID ACTIVITY_ID = UUID.nameUUIDFromBytes("hgsdlc/catalog-mirror".getBytes(StandardCharsets.UTF_8));

    private final WorkerRegistryRepository registry;
    private final SystemSettingStore settings;
    private final ObjectProvider<WorkerRegistrationSession> registrations;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final boolean unmanagedStandalone;
    private final ReentrantLock mirrorLock = new ReentrantLock();

    public CatalogMirrorAccess(WorkerRegistryRepository registry, SystemSettingStore settings,
            ObjectProvider<WorkerRegistrationSession> registrations, ObjectProvider<RunActivityRegistry> activities,
            @Value("${hgsdlc.application.role:standalone}") String role,
            @Value("${hgsdlc.worker.enabled:false}") boolean managed) {
        this.registry = registry;
        this.settings = settings;
        this.registrations = registrations;
        this.activities = activities;
        this.unmanagedStandalone = "standalone".equalsIgnoreCase(role.trim()) && !managed;
    }

    public static Path resolvePath(String workspaceRoot, String repoUrl) {
        String suffix = Integer.toHexString(repoUrl.toLowerCase(Locale.ROOT).hashCode());
        return Path.of(workspaceRoot).toAbsolutePath().normalize().resolve(".catalog-repo").resolve(suffix);
    }

    public Optional<Registration> readyOwner() {
        return registry.findReadyCatalogOwner(WorkerRuntimeSchedule.heartbeatStaleAfter(settings));
    }

    public Optional<Lease> tryAcquire(Identity addressed) {
        String workspaceRoot = workspaceRoot(addressed);
        if (!mirrorLock.tryLock()) {
            return Optional.empty();
        }
        try {
            var writer = unmanagedStandalone ? null : activities.getObject().enterWriter(ACTIVITY_ID);
            return Optional.of(new Lease(workspaceRoot, writer));
        } catch (RunActivityRegistry.RunStoppingException closed) {
            mirrorLock.unlock();
            throw new CatalogOwnerUnavailableException();
        } catch (RuntimeException | Error failure) {
            mirrorLock.unlock();
            throw failure;
        }
    }

    private String workspaceRoot(Identity addressed) {
        if (unmanagedStandalone && addressed == null) {
            return settings.getWorkspaceRoot();
        }
        var local = registrations.getIfAvailable();
        if (local == null || addressed != null && !local.identity().equals(addressed) || !local.acceptsWork()) {
            throw new CatalogOwnerUnavailableException();
        }
        return readyOwner().filter(entry -> entry.identity().equals(local.identity()))
                .orElseThrow(CatalogOwnerUnavailableException::new).workspaceRoot();
    }

    public final class Lease implements AutoCloseable {
        private final String workspaceRoot;
        private final RunActivityRegistry.Permit writer;

        private Lease(String workspaceRoot, RunActivityRegistry.Permit writer) {
            this.workspaceRoot = workspaceRoot;
            this.writer = writer;
        }

        public String workspaceRoot() {
            return workspaceRoot;
        }

        @Override
        public void close() {
            try {
                if (writer != null) {
                    writer.close();
                }
            } finally {
                mirrorLock.unlock();
            }
        }
    }
}
