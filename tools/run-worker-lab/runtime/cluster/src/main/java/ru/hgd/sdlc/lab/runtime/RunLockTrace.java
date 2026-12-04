package ru.hgd.sdlc.lab.runtime;

import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Aspect;
import org.hibernate.Hibernate;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.domain.execution.GateReviewCycleEntity;

@Aspect
@Component
@RequiredArgsConstructor
public class RunLockTrace {
    private final JdbcTemplate db;

    @AfterReturning(
            pointcut = "execution(java.util.Optional ru.hgd.sdlc.adapters.persistence..*JpaRepository.*(..))"
                    + " && @annotation(lock) && args(id)",
            returning = "row", argNames = "lock,id,row")
    public void repositoryLock(Lock lock, Object id, Optional<?> row) {
        if (lock.value() == LockModeType.PESSIMISTIC_READ || lock.value() == LockModeType.PESSIMISTIC_WRITE
                || lock.value() == LockModeType.PESSIMISTIC_FORCE_INCREMENT) {
            recordRow(lock.value(), id, row);
        }
    }

    @AfterReturning(pointcut = """
            (execution(* ru.hgd.sdlc.adapters.persistence.execution.RunScheduleRepositoryImpl.findByIdForUpdate(..))
            || execution(* ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateExecutionRepositoryImpl.findByIdForUpdate(..)))
            && args(id)
            """, returning = "row", argNames = "id,row")
    public void refreshedRowLock(Object id, Optional<?> row) {
        recordRow(LockModeType.PESSIMISTIC_WRITE, id, row);
    }

    @AfterReturning(pointcut = """
            execution(* ru.hgd.sdlc.adapters.persistence.execution.GateReviewCycleRepositoryImpl.advanceVersion(..))
            && args(cycle)
            """, argNames = "cycle")
    public void reviewCycleLock(GateReviewCycleEntity cycle) {
        acquired("PESSIMISTIC_FORCE_INCREMENT", "gate_review_cycles", cycle.getId());
    }

    private void recordRow(LockModeType mode, Object id, Optional<?> row) {
        row.ifPresent(entity -> acquired(mode.name(), Hibernate.getClass(entity).getAnnotation(Table.class).name(), id));
    }

    public void acquired(String mode, String table, Object key) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return;
        // The lock has already been acquired. A deferred trigger measures the remaining hold up to commit.
        db.update("""
                INSERT INTO run_worker_trace_lock(target,mode) VALUES (?,?) ON CONFLICT DO NOTHING
                """, table + " [" + key + "]", mode);
    }
}
