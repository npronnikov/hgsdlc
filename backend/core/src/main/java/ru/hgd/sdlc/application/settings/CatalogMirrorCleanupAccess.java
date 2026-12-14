package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

/** Shares the catalog writer lock through deletion and acknowledgement. */
public interface CatalogMirrorCleanupAccess {
    UUID ACTIVITY_ID = UUID.nameUUIDFromBytes("hgsdlc/catalog-mirror".getBytes(StandardCharsets.UTF_8));

    Optional<? extends Permit> tryAcquireCleanup(Identity addressed, Path path);

    interface Permit extends AutoCloseable {
        @Override
        void close();
    }
}
