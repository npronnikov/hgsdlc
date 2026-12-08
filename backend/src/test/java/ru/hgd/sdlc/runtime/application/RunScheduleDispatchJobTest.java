package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatcher;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

class RunScheduleDispatchJobTest {
    private static final Instant NOW = Instant.parse("2026-05-29T11:00:00Z");

    private ExecutionRunScheduleRepository scheduleRepository;
    private ExecutionRunRepository runRepository;
    private ExecutionStartUseCase executionStartUseCase;
    private RunScheduleDispatchJob job;

    @BeforeEach
    void setUp() {
        scheduleRepository = Mockito.mock(ExecutionRunScheduleRepository.class);
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        executionStartUseCase = Mockito.mock(ExecutionStartUseCase.class);
        ClockPort clockPort = Mockito.mock(ClockPort.class);
        CreateRunValidator createRunValidator = Mockito.mock(CreateRunValidator.class);
        IdentityPort identityPort = Mockito.mock(IdentityPort.class);
        Mockito.when(clockPort.now()).thenReturn(NOW);
        Mockito.when(identityPort.resolveActorId(Mockito.any())).thenReturn("scheduler");
        Mockito.when(scheduleRepository.save(Mockito.any(RunScheduleEntity.class)))
                .thenAnswer((invocation) -> invocation.getArgument(0));

        RunScheduleService runScheduleService = new RunScheduleService(
                scheduleRepository,
                runRepository,
                executionStartUseCase,
                createRunValidator,
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                clockPort,
                identityPort,
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(ScmProviderUsageService.class),
                Mockito.mock(ru.hgd.sdlc.application.externalgate.service.ExternalGateScheduleBindingService.class),
                Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class),
                new RunWorkerApplicationService(executionStartUseCase::dispatchStartRun)
        );
        job = new RunScheduleDispatchJob(scheduleRepository, runScheduleService, clockPort);
    }

    @Test
    void dueScheduleSkipStrategySkipsWhenActiveRunExists() {
        UUID scheduleId = UUID.randomUUID();
        RunScheduleEntity schedule = RunScheduleEntity.builder()
                .id(scheduleId)
                .projectId(UUID.randomUUID())
                .flowCanonicalName("flow@test")
                .targetBranch("main")
                .featureRequest("request")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .envJson("{}")
                .cronExpr("0 */30 * * * *")
                .timezone("UTC")
                .overlapStrategy(RunScheduleOverlapStrategy.SKIP)
                .status(RunScheduleStatus.ACTIVE)
                .nextFireAt(NOW.minusSeconds(30))
                .createdBy("tester")
                .createdAt(NOW.minusSeconds(60))
                .updatedAt(NOW.minusSeconds(60))
                .build();
        Mockito.when(scheduleRepository.findDispatchCandidates(Mockito.eq(NOW), Mockito.isNull(), Mockito.any()))
                .thenReturn(List.of(schedule));
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(scheduleRepository.findByIdForUpdate(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(runRepository.existsActiveByScheduleIdAndStatuses(Mockito.eq(scheduleId), Mockito.any()))
                .thenReturn(true);

        job.dispatchDueSchedules();

        Mockito.verify(executionStartUseCase, Mockito.never()).createRun(Mockito.any(), Mockito.any());
        Mockito.verify(scheduleRepository).save(Mockito.argThat(hasNextFireAt()));
    }

    @Test
    void blockedFirstPageDoesNotStarveLaterCandidatesAndCursorSurvivesTickLimit() {
        var service = Mockito.mock(RunScheduleService.class);
        var clock = Mockito.mock(ClockPort.class);
        Mockito.when(clock.now()).thenReturn(NOW);
        var job = new RunScheduleDispatchJob(scheduleRepository, service, clock);
        var candidates = java.util.stream.IntStream.rangeClosed(1, 260)
                .mapToObj(i -> RunScheduleEntity.builder().id(new UUID(0, i)).build()).toList();
        Mockito.when(scheduleRepository.findDispatchCandidates(Mockito.eq(NOW), Mockito.any(), Mockito.any()))
                .thenAnswer(call -> {
                    UUID cursor = call.getArgument(1);
                    return candidates.stream().filter(s -> cursor == null || s.getId().compareTo(cursor) > 0)
                            .limit(50).toList();
                });
        // A failed candidate must advance the cursor just like a blocked one.
        Mockito.when(service.dispatchDueSchedule(candidates.get(0).getId(), NOW))
                .thenThrow(new IllegalStateException("one bad schedule"));
        job.dispatchDueSchedules();
        Mockito.verify(service, Mockito.times(200)).dispatchDueSchedule(Mockito.any(), Mockito.eq(NOW));
        job.dispatchDueSchedules();
        for (var candidate : candidates) Mockito.verify(service).dispatchDueSchedule(candidate.getId(), NOW);
        Mockito.verify(service, Mockito.times(260)).dispatchDueSchedule(Mockito.any(), Mockito.eq(NOW));
        // Simulate candidates disappearing after processing. A completed pass starts from the beginning.
        Mockito.when(scheduleRepository.findDispatchCandidates(Mockito.eq(NOW), Mockito.isNull(), Mockito.any()))
                .thenReturn(List.of(candidates.get(5)));
        job.dispatchDueSchedules();
        Mockito.verify(service, Mockito.times(2)).dispatchDueSchedule(candidates.get(5).getId(), NOW);
    }

    private ArgumentMatcher<RunScheduleEntity> hasNextFireAt() {
        return schedule -> schedule != null
                && schedule.getNextFireAt() != null;
    }
}
