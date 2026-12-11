package ru.hgd.sdlc.application.execution.service;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

/** Calendar leadership for worker-local timers. Each protected write checks the role in its own transaction. */
public final class WorkerScheduleLeadership {
    private final WorkerRegistrationSession session;
    private final WorkerRegistryRepository registry;
    private final SystemSettingStore settings;
    private final TransactionTemplate election;

    public WorkerScheduleLeadership(WorkerRegistrationSession session, WorkerRegistryRepository registry,
            SystemSettingStore settings, PlatformTransactionManager transactions) {
        this.session = session;
        this.registry = registry;
        this.settings = settings;
        this.election = new TransactionTemplate(transactions);
        this.election.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Identity identity() {
        return session.identity();
    }

    public boolean elect() {
        if (!session.acceptsWork()) {
            return false;
        }
        var timeout = WorkerScheduleTimers.heartbeatStaleAfter(settings::findSetting);
        return Boolean.TRUE.equals(election.execute(ignored -> registry.electScheduleLeader(identity(), timeout)));
    }

    public boolean lockCurrentLeader() {
        return registry.lockScheduleLeader(identity(), WorkerScheduleTimers.heartbeatStaleAfter(settings::findSetting));
    }

    public void lockElection() {
        registry.lockScheduleLeadership();
    }

    public boolean isCurrentLeader() {
        return registry.isCurrentScheduleLeader(identity(), WorkerScheduleTimers.heartbeatStaleAfter(settings::findSetting));
    }
}
