package ru.hgd.sdlc.application.settings;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.publication.PublicationJob;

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
    private final Optional<CatalogMirrorCleanup> cleanup;
    private final ReentrantLock mirrorLock = new ReentrantLock();

    public CatalogMirrorAccess(WorkerRegistryRepository registry, SystemSettingStore settings,
            ObjectProvider<WorkerRegistrationSession> registrations, ObjectProvider<RunActivityRegistry> activities,
            @Value("${hgsdlc.application.role:standalone}") String role,
            @Value(WorkerExecutionMode.MANAGED_EXPRESSION) boolean managed,
            Optional<CatalogMirrorCleanup> cleanup) {
        this.registry = registry;
        this.settings = settings;
        this.registrations = registrations;
        this.activities = activities;
        this.cleanup = cleanup;
        this.unmanagedStandalone = "standalone".equalsIgnoreCase(role.trim()) && !managed;
    }

    public static UUID activityId() {
        return ACTIVITY_ID;
    }

    public static String repoKey(String repoUrl) {
        return Integer.toHexString(repoUrl.toLowerCase(Locale.ROOT).hashCode());
    }

    public static String publicationMirrorBinding(String repoKey) {
        return PublicationJob.CATALOG_MIRROR_BINDING_PREFIX + repoKey;
    }

    public static Path resolvePath(String workspaceRoot, String repoUrl) {
        return mirrorRoot(workspaceRoot).resolve(repoKey(repoUrl));
    }

    private static Path mirrorRoot(String workspaceRoot) {
        return Path.of(workspaceRoot).toAbsolutePath().normalize().resolve(".catalog-repo");
    }

    public Optional<Registration> readyOwner() {
        return registry.findReadyCatalogOwner(WorkerScheduleTimers.heartbeatStaleAfter(settings::findSetting));
    }

    public Optional<Lease> tryAcquire(Identity addressed) {
        String workspaceRoot = workspaceRoot(addressed);
        if (!mirrorLock.tryLock()) {
            return Optional.empty();
        }
        try {
            cleanup.ifPresent(purge -> purge.requireWritable(registrations.getObject().identity().workerId(),
                    workspaceRoot, settings.getCatalogRepoUrl()));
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

    /** Shares the writer lock through filesystem deletion and queue acknowledgement. */
    public Optional<Lease> tryAcquireCleanup(Identity addressed, Path path) {
        if (cleanup.isEmpty() || addressed == null || path == null || path.getFileName() == null) {
            return Optional.empty();
        }
        var local = registrations.getIfAvailable();
        if (local == null || !local.identity().equals(addressed) || !local.canAccessOwnedWorkspace()
                || !mirrorLock.tryLock()) {
            return Optional.empty();
        }
        boolean retained = false;
        try {
            var purge = cleanup.get();
            var owner = purge.owner().filter(entry -> entry.identity().equals(addressed)
                    && (entry.state() == State.READY || entry.state() == State.DRAINING)).orElse(null);
            String key = path.getFileName().toString();
            if (owner == null || !key.matches("[0-9a-f]{1,8}")
                    || !path.equals(mirrorRoot(owner.workspaceRoot()).resolve(key)) || !purge.canDelete(key)) {
                return Optional.empty();
            }
            retained = true;
            return Optional.of(new Lease(owner.workspaceRoot(), null));
        } finally {
            if (!retained) {
                mirrorLock.unlock();
            }
        }
    }

    public void requireWritable(String workspaceRoot, String repoUrl) {
        cleanup.ifPresent(purge -> purge.requireWritable(registrations.getObject().identity().workerId(),
                workspaceRoot, repoUrl));
    }

    public boolean managedCleanup() {
        return cleanup.isPresent();
    }

    void requireFullRepairAllowed() {
        cleanup.ifPresent(CatalogMirrorCleanup::requireFullRepairAllowed);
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
