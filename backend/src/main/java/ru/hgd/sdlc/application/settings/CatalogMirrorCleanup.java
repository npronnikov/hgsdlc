package ru.hgd.sdlc.application.settings;

import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Job;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.port.out.CatalogMirrorCleanupStore;
import ru.hgd.sdlc.application.settings.port.out.CatalogMirrorCleanupStore.Owner;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.file.Path;
import java.util.Optional;

@Service
@Conditional(WorkerExecutionMode.V2Schema.class)
public class CatalogMirrorCleanup {
    private final WorkspaceCleanupQueue queue;
    private final CatalogMirrorCleanupStore state;
    private final SystemSettingStore settings;

    public CatalogMirrorCleanup(WorkspaceCleanupQueue queue, CatalogMirrorCleanupStore state, SystemSettingStore settings) {
        this.queue = queue;
        this.state = state;
        this.settings = settings;
    }

    void prepareSettingsChange(String previousRaw, String nextRaw) {
        String previous = previousRaw.trim();
        String next = nextRaw.trim();
        if (!previous.equals(next) && !previous.isBlank() && !next.isBlank()
                && CatalogMirrorAccess.repoKey(previous).equals(CatalogMirrorAccess.repoKey(next))) {
            throw new ConflictException("Disable the current catalog mirror and wait for cleanup before reusing its path");
        }
        Optional<Owner> current = state.lockOwner();
        if (current.isEmpty()) {
            return;
        }
        Owner owner = current.get();
        requireWritable(owner.identity().workerId(), owner.workspaceRoot(), next);
        if (!previous.isBlank() && !previous.equals(next)) {
            var retired = job(owner.identity().workerId(), owner.workspaceRoot(), previous);
            queue.enqueue(retired.workerId(), retired.kind(), retired.targetKey(), retired.path());
        }
    }

    void requireWritable(String workerId, String workspaceRoot, String repoUrl) {
        if (!repoUrl.isBlank() && queue.find(job(workerId, workspaceRoot, repoUrl.trim())).isPresent()) {
            throw new ConflictException("Catalog mirror cleanup is pending");
        }
    }

    void requireFullRepairAllowed() {
        if (state.hasUnresolvedPublication(null)) {
            throw new ConflictException("Full catalog repair waits for unresolved publications");
        }
    }

    Optional<Owner> owner() {
        return state.findOwner();
    }

    boolean canDelete(String key) {
        String configured = settings.getCatalogRepoUrl().trim();
        return (configured.isBlank() || !CatalogMirrorAccess.repoKey(configured).equals(key))
                && !state.hasUnresolvedPublication(key);
    }

    private Job job(String workerId, String workspaceRoot, String repoUrl) {
        Path path = CatalogMirrorAccess.resolvePath(workspaceRoot, repoUrl);
        return new Job(workerId, Kind.CATALOG_MIRROR, CatalogMirrorAccess.repoKey(repoUrl), path);
    }
}
