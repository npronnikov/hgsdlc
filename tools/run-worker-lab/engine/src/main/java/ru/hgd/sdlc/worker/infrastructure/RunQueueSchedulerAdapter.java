package ru.hgd.sdlc.worker.infrastructure;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.worker.application.port.in.RunQueuePort;

@Component
public class RunQueueSchedulerAdapter {
    private final RunQueuePort queue;

    public RunQueueSchedulerAdapter(RunQueuePort queue) {
        this.queue = queue;
    }

    @Scheduled(fixedDelayString = "${lab.heartbeat-ms}")
    void heartbeat() throws InterruptedException {
        queue.heartbeat();
    }

    @Scheduled(fixedDelayString = "${lab.queue-ms}")
    void scan() {
        queue.scan();
    }

    @Scheduled(fixedDelayString = "${lab.stop-ms}")
    void stopScan() {
        queue.stopScan();
    }

    @Scheduled(fixedDelayString = "${lab.project-queue-ms:1000}")
    void admitProjectWaiters() {
        queue.admitProjectWaiters();
    }
}
