package ru.hgd.sdlc.runtime.support;

import org.springframework.context.ApplicationContext;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;

import java.time.Instant;
import java.util.UUID;

/** Attaches a current Run to a persisted schedule without firing an additional scheduled Run. */
public final class ScheduledRunTestFixtures {
    private ScheduledRunTestFixtures() {}

    public static UUID attach(ApplicationContext context, UUID runId, String lastStatus) {
        var runs = context.getBean(ExecutionRunRepository.class);
        var schedules = context.getBean(ExecutionRunScheduleRepository.class);
        var run = runs.findById(runId).orElseThrow();
        var id = UUID.randomUUID();
        var now = Instant.now();
        schedules.save(RunScheduleEntity.builder()
                .id(id).projectId(run.getProjectId()).flowCanonicalName(run.getFlowCanonicalName())
                .targetBranch(run.getTargetBranch()).featureRequest(run.getFeatureRequest())
                .aiSessionMode(run.getAiSessionMode()).publishMode(run.getPublishMode()).gateMode(run.getGateMode())
                .cronExpr("0 0 * * * *").timezone("UTC").overlapStrategy(RunScheduleOverlapStrategy.SKIP)
                .status(RunScheduleStatus.ACTIVE).lastRunId(runId).lastRunStatus(lastStatus)
                .createdBy("test").createdAt(now).updatedAt(now).build());
        run.setScheduleId(id);
        runs.save(run);
        return id;
    }
}
