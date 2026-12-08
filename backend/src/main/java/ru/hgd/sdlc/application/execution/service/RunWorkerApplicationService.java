package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;

import java.util.UUID;

@Service
public class RunWorkerApplicationService implements RunWakeUseCase {
    private final RunWorkerAdapter worker;

    public RunWorkerApplicationService(RunWorkerAdapter worker) {
        this.worker = worker;
    }

    @Override
    public void wakeAfterCommit(UUID runId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    worker.wake(runId);
                }
            });
            return;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Run wake requires transaction synchronization");
        }
        worker.wake(runId);
    }
}
