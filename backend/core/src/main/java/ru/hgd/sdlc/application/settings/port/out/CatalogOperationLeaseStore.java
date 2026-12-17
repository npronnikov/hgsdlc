package ru.hgd.sdlc.application.settings.port.out;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

public interface CatalogOperationLeaseStore {
    enum Kind { PULL_REMOTE, FULL_REPAIR, PUBLISH, POLL }

    Optional<UUID> tryAcquire(Kind kind, Duration ttl);

    boolean renew(UUID token, Duration ttl);

    boolean isCurrent(UUID token);

    void lockCurrent(UUID token);

    void lockForMutation();

    void lockForSnapshot();

    void release(UUID token);
}
