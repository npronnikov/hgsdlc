package ru.hgd.sdlc.application.execution.service;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.ScheduleLeadership;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.Optional;
import java.util.function.Function;

/** Calendar leadership for worker-local timers. Each protected write checks the role in its own transaction. */
public final class WorkerScheduleLeadership implements ScheduleLeadership {
    private final WorkerRegistrationSession session;
    private final WorkerRegistryRepository registry;
    private final Function<String, Optional<SystemSetting>> settings;
    private final TransactionTemplate election;

    public WorkerScheduleLeadership(WorkerRegistrationSession session, WorkerRegistryRepository registry,
            Function<String, Optional<SystemSetting>> settings, PlatformTransactionManager transactions) {
        this.session = session;
        this.registry = registry;
        this.settings = settings;
        this.election = new TransactionTemplate(transactions);
        this.election.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Identity identity() {
        return session.identity();
    }

    @Override
    public java.util.UUID incarnationId() {
        return identity().incarnationId();
    }

    @Override
    public boolean elect() {
        if (!session.acceptsWork()) {
            return false;
        }
        var timeout = WorkerScheduleTimers.heartbeatStaleAfter(settings);
        return Boolean.TRUE.equals(election.execute(ignored -> registry.electScheduleLeader(identity(), timeout)));
    }

    @Override
    public boolean lockCurrentLeader() {
        return registry.lockScheduleLeader(identity(), WorkerScheduleTimers.heartbeatStaleAfter(settings));
    }

    @Override
    public void lockElection() {
        registry.lockScheduleLeadership();
    }

    @Override
    public boolean isCurrentLeader() {
        return registry.isCurrentScheduleLeader(identity(), WorkerScheduleTimers.heartbeatStaleAfter(settings));
    }
}
