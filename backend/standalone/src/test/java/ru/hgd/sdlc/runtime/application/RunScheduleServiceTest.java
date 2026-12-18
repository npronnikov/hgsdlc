package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

class RunScheduleServiceTest {

    private ExecutionRunScheduleRepository scheduleRepository;
    private CreateRunValidator createRunValidator;
    private ProjectRepository projectRepository;
    private ScmProviderUsageService scmProviderUsageService;
    private ExecutionStartUseCase executionStartUseCase;
    private ru.hgd.sdlc.application.externalgate.service.ExternalGateScheduleBindingService bindingService;
    private RunScheduleService service;
    private ExecutionRunRepository runRepository;

    @BeforeEach
    void setUp() {
        scheduleRepository = Mockito.mock(ExecutionRunScheduleRepository.class);
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        executionStartUseCase = Mockito.mock(ExecutionStartUseCase.class);
        Mockito.when(executionStartUseCase.canAcceptStart()).thenReturn(true);
        Mockito.when(executionStartUseCase.prepareRun(Mockito.any(), Mockito.isNull())).thenAnswer(invocation -> {
            // Simulate preparation failures before the transaction, as the real lifecycle does.
            RunEntity run = executionStartUseCase.createRun(invocation.getArgument(0), null);
            return new ru.hgd.sdlc.application.execution.service.PreparedRunCreation(() -> run, () -> {});
        });
        Mockito.when(scheduleRepository.findByIdForUpdate(Mockito.any())).thenAnswer(invocation ->
                scheduleRepository.findById(invocation.getArgument(0)));
        createRunValidator = Mockito.mock(CreateRunValidator.class);
        projectRepository = Mockito.mock(ProjectRepository.class);
        scmProviderUsageService = Mockito.mock(ScmProviderUsageService.class);
        bindingService = Mockito.mock(ru.hgd.sdlc.application.externalgate.service.ExternalGateScheduleBindingService.class);
        Mockito.when(bindingService.resolve(Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(Map.of());
        JsonPayloads jsonPayloads = new JsonPayloads(new ObjectMapper());
        ClockPort clockPort = Mockito.mock(ClockPort.class);
        IdentityPort identityPort = Mockito.mock(IdentityPort.class);
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-05-29T10:15:30Z"));
        Mockito.when(identityPort.resolveActorId(Mockito.any())).thenReturn("test-user");
        Mockito.when(createRunValidator.normalizeBranch(Mockito.any())).thenReturn("main");
        Mockito.when(createRunValidator.resolvePublishMode(Mockito.any())).thenReturn(RunPublishMode.PR);
        Mockito.when(createRunValidator.resolveGateMode(Mockito.any())).thenReturn(RunGateMode.REQUIRE_ALL_GATES);
        Mockito.when(createRunValidator.resolveAiSessionMode(Mockito.any()))
                .thenReturn(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS);

        service = new RunScheduleService(
                scheduleRepository,
                runRepository,
                executionStartUseCase,
                createRunValidator,
                jsonPayloads,
                new ObjectMapper(),
                clockPort,
                identityPort,
                projectRepository,
                scmProviderUsageService,
                bindingService,
                Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class),
                new RunWorkerApplicationService(executionStartUseCase::dispatchStartRun)
        );
    }

    @Test
    void skipConsumesWindowWhenGlobalParallelismPolicyBlocksLaunch() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.SKIP);
        rejectParallelLaunch();

        service.dispatchDueSchedule(schedule.getId(), Instant.parse("2026-05-29T10:15:30Z"));

        Assertions.assertEquals(Instant.parse("2026-05-29T10:30:00Z"), schedule.getNextFireAt());
        Assertions.assertFalse(schedule.isQueueOnePending());
        Assertions.assertEquals("completed", schedule.getLastRunStatus());
        Assertions.assertNull(schedule.getLastLaunchErrorCode());
        Mockito.verify(executionStartUseCase, Mockito.never()).dispatchStartRun(Mockito.any());
    }

    @Test
    void queueOneRetainsOneWindowUntilGlobalConflictClears() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        Instant window = schedule.getNextFireAt();
        Instant now = Instant.parse("2026-05-29T10:15:30Z");
        rejectParallelLaunch();

        service.dispatchDueSchedule(schedule.getId(), now);
        service.dispatchDueSchedule(schedule.getId(), now.plusSeconds(15));

        Assertions.assertTrue(schedule.isQueueOnePending());
        Assertions.assertEquals(Instant.parse("2026-05-29T10:30:00Z"), schedule.getNextFireAt());
        Mockito.verify(scheduleRepository, Mockito.times(1)).save(schedule);
        Assertions.assertEquals("completed", schedule.getLastRunStatus());
        Assertions.assertNull(schedule.getLastLaunchErrorCode());
        Mockito.verify(executionStartUseCase, Mockito.never()).dispatchStartRun(Mockito.any());

        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.CREATED).build();
        Mockito.doReturn(run).when(executionStartUseCase).createRun(Mockito.any(), Mockito.isNull());
        service.dispatchDueSchedule(schedule.getId(), now.plusSeconds(30));

        Assertions.assertFalse(schedule.isQueueOnePending());
        Assertions.assertEquals(run.getId(), schedule.getLastRunId());
        Assertions.assertTrue(schedule.getNextFireAt().isAfter(now.plusSeconds(30)));
        ArgumentCaptor<CreateRunCommand> command = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase, Mockito.times(3)).createRun(command.capture(), Mockito.isNull());
        Assertions.assertEquals(now.plusSeconds(30), command.getValue().scheduledFor());
        Mockito.verify(executionStartUseCase).dispatchStartRun(run.getId());
    }

    @Test
    void startAnywayReportsGlobalBlockAndConsumesWindow() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.START_ANYWAY);
        rejectParallelLaunch();

        service.dispatchDueSchedule(schedule.getId(), Instant.parse("2026-05-29T10:15:30Z"));

        Assertions.assertEquals("SCHEDULE_RUN_PARALLELISM_BLOCKED", schedule.getLastLaunchErrorCode());
        Assertions.assertEquals("branch occupied", schedule.getLastLaunchErrorMessage());
        Assertions.assertEquals("completed", schedule.getLastRunStatus());
        Assertions.assertFalse(schedule.isQueueOnePending());
        Assertions.assertEquals(Instant.parse("2026-05-29T10:30:00Z"), schedule.getNextFireAt());
    }

    @Test
    void triggerReportsGlobalBlockWithoutChangingCronOrQueuing() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        Instant window = schedule.getNextFireAt();
        rejectParallelLaunch();

        service.triggerNow(schedule.getId());

        Assertions.assertEquals("SCHEDULE_RUN_PARALLELISM_BLOCKED", schedule.getLastLaunchErrorCode());
        Assertions.assertEquals(window, schedule.getNextFireAt());
        Assertions.assertFalse(schedule.isQueueOnePending());
    }

    @Test
    void blockedScheduledLaunchIsJournaledAgainstTheSchedule() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.SKIP);
        rejectParallelLaunch();
        ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder = journalRecorder();

        service.dispatchDueSchedule(schedule.getId(), Instant.parse("2026-05-29T10:15:30Z"));

        ru.hgd.sdlc.application.useractivity.model.UserActivityRecord event = recorded(recorder);
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.UserActivityType.SCHEDULER_MUTATION, event.getType());
        Assertions.assertEquals("run.launch_blocked", event.getAction());
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.ActivityResult.FAILURE, event.getResult());
        Assertions.assertEquals("SCHEDULE_RUN_PARALLELISM_BLOCKED", event.getErrorCode());
        Assertions.assertEquals("run_schedule", event.getEntityType());
        Assertions.assertEquals(schedule.getId().toString(), event.getEntityId());
        Assertions.assertEquals(schedule.getProjectId(), event.getProjectId());
        Assertions.assertTrue(event.isScheduled());
        Assertions.assertEquals("system", event.getOnBehalfOf());
    }

    @Test
    void cronFireBlockedByAnActiveRunOfTheScheduleIsJournaledWithTheReason() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.SKIP);
        Mockito.when(runRepository.existsActiveByScheduleIdAndStatuses(Mockito.eq(schedule.getId()), Mockito.any()))
                .thenReturn(true);
        ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder = journalRecorder();

        service.dispatchDueSchedule(schedule.getId(), Instant.parse("2026-05-29T10:15:30Z"));

        ru.hgd.sdlc.application.useractivity.model.UserActivityRecord event = recorded(recorder);
        Assertions.assertEquals("run.launch_blocked", event.getAction());
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.ActivityResult.FAILURE, event.getResult());
        Assertions.assertEquals("SCHEDULE_RUN_PARALLELISM_BLOCKED", event.getErrorCode());
        Assertions.assertEquals("Another run of this schedule is still active", event.getErrorMessage());
        Assertions.assertNull(schedule.getLastLaunchErrorCode());
    }

    /** Путь исполнителя: срабатывание по таймеру проходит через finalizeOwnedSchedule, а не через dispatchPrepared. */
    @Test
    void cronFireBlockedByAnActiveRunIsJournaledOnTheOwnedPath() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.SKIP);
        Mockito.when(runRepository.existsActiveByScheduleIdAndStatuses(Mockito.eq(schedule.getId()), Mockito.any()))
                .thenReturn(true);
        Mockito.when(projectRepository.lockById(schedule.getProjectId()))
                .thenReturn(java.util.Optional.of(Project.builder().id(schedule.getProjectId()).build()));
        ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState calendar =
                Mockito.mock(ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState.class);
        Mockito.when(calendar.now()).thenReturn(Instant.parse("2026-05-29T10:15:30Z"));
        ru.hgd.sdlc.application.execution.port.out.ScheduleLeadership leadership =
                Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ScheduleLeadership.class);
        Mockito.when(leadership.lockCurrentLeader()).thenReturn(true);
        Mockito.when(leadership.isCurrentLeader()).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "ownedCalendar", calendar);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "receipts",
                Mockito.mock(ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository.class));
        ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder = journalRecorder();

        service.dispatchOwnedDueSchedule(schedule.getId(), leadership);

        ru.hgd.sdlc.application.useractivity.model.UserActivityRecord event = recorded(recorder);
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.UserActivityType.SCHEDULER_MUTATION, event.getType());
        Assertions.assertEquals("run.launch_blocked", event.getAction());
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.ActivityResult.FAILURE, event.getResult());
        Assertions.assertEquals("SCHEDULE_RUN_PARALLELISM_BLOCKED", event.getErrorCode());
        Assertions.assertEquals("Another run of this schedule is still active", event.getErrorMessage());
        Assertions.assertEquals(schedule.getId().toString(), event.getEntityId());
        Assertions.assertEquals(schedule.getProjectId(), event.getProjectId());
        // событие относится к автору расписания, а не к системной учётной записи
        Assertions.assertTrue(event.isScheduled());
        Assertions.assertEquals("system", event.getOnBehalfOf());
    }

    @Test
    void cronFireKeptWaitingByABusyExecutorIsJournaledWithTheReason() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        Mockito.when(executionStartUseCase.canAcceptStart()).thenReturn(false);
        ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder = journalRecorder();

        service.dispatchDueSchedule(schedule.getId(), Instant.parse("2026-05-29T10:15:30Z"));

        ru.hgd.sdlc.application.useractivity.model.UserActivityRecord event = recorded(recorder);
        Assertions.assertEquals("run.launch_blocked", event.getAction());
        Assertions.assertEquals("SCHEDULE_RUN_PARALLELISM_BLOCKED", event.getErrorCode());
        Assertions.assertEquals("Executor has no free capacity for the queued run", event.getErrorMessage());
        Assertions.assertTrue(schedule.isQueueOnePending());
    }

    @Test
    void failedScheduledLaunchIsJournaledWithTheScheduleErrorCode() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.SKIP);
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenThrow(new ru.hgd.sdlc.domain.shared.ConflictException("unrelated conflict"));
        ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder = journalRecorder();

        service.dispatchDueSchedule(schedule.getId(), Instant.parse("2026-05-29T10:15:30Z"));

        ru.hgd.sdlc.application.useractivity.model.UserActivityRecord event = recorded(recorder);
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.UserActivityType.SCHEDULER_MUTATION, event.getType());
        Assertions.assertEquals("run.launch_failed", event.getAction());
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.ActivityResult.FAILURE, event.getResult());
        Assertions.assertEquals("SCHEDULE_RUN_CREATE_FAILED", event.getErrorCode());
        Assertions.assertEquals("unrelated conflict", event.getErrorMessage());
        Assertions.assertEquals("run_schedule", event.getEntityType());
        Assertions.assertEquals(schedule.getId().toString(), event.getEntityId());
    }

    @Test
    void launchErrorReachesTheJournalUncutWhileTheScheduleColumnStaysBounded() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.SKIP);
        // секрет начинается до прежней границы усечения (2000) и заканчивается после неё,
        // а маскировка того, что раньше него, укорачивает текст больше чем на полторы тысячи знаков
        String jwt = "eyJ" + "b".repeat(150) + ".eyJsubIn0.signature";
        String message = "{\"password\":\"" + "p".repeat(1600) + "\"} " + "x".repeat(270) + jwt + " end";
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenThrow(new ru.hgd.sdlc.domain.shared.ConflictException(message));
        ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder = journalRecorder();

        service.dispatchDueSchedule(schedule.getId(), Instant.parse("2026-05-29T10:15:30Z"));

        ru.hgd.sdlc.application.useractivity.model.UserActivityRecord event = recorded(recorder);
        // в самой строке расписания — по-прежнему не длиннее 2000 знаков, в журнал — целиком
        Assertions.assertEquals(2000, schedule.getLastLaunchErrorMessage().length());
        Assertions.assertEquals(message, event.getErrorMessage());
        // маскировка узнаёт секрет целиком до усечения до колонки
        String masked = new ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer(
                new com.fasterxml.jackson.databind.ObjectMapper()).sanitizeValue(event.getErrorMessage());
        Assertions.assertTrue(masked.contains("[REDACTED:jwt]"), masked);
        Assertions.assertFalse(masked.substring(0, Math.min(500, masked.length())).contains("eyJ"), masked);
    }

    @Test
    void manualTriggerThatCreatedNoRunIsJournaledAsFailedTrigger() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.SKIP);
        Mockito.when(bindingService.validateStored(Mockito.eq(schedule.getProjectId()), Mockito.eq("flow@test"), Mockito.anyMap()))
                .thenThrow(new ru.hgd.sdlc.application.externalgate.service.ExternalGateScheduleBindingService.BindingException(
                        "EXTERNAL_ADAPTER_CHOICE_INVALID", "Adapter unavailable"));
        ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder = journalRecorder();

        service.triggerNow(schedule.getId());

        ru.hgd.sdlc.application.useractivity.model.UserActivityRecord event = recorded(recorder);
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.UserActivityType.USER_MUTATION, event.getType());
        Assertions.assertEquals("run_schedules.trigger", event.getAction());
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.ActivityResult.FAILURE, event.getResult());
        Assertions.assertEquals("EXTERNAL_ADAPTER_CHOICE_INVALID", event.getErrorCode());
        Assertions.assertEquals("run_schedule", event.getEntityType());
        Assertions.assertEquals(schedule.getId().toString(), event.getEntityId());
        Assertions.assertFalse(event.isScheduled());
        Assertions.assertNull(event.getOnBehalfOf());
    }

    @Test
    void triggerOfPausedScheduleIsJournaledBeforeItIsRejected() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.SKIP);
        schedule.setStatus(RunScheduleStatus.PAUSED);
        ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder = journalRecorder();

        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class, () -> service.triggerNow(schedule.getId()));

        ru.hgd.sdlc.application.useractivity.model.UserActivityRecord event = recordedIndependently(recorder);
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.UserActivityType.USER_MUTATION, event.getType());
        Assertions.assertEquals("run_schedules.trigger", event.getAction());
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.ActivityResult.FAILURE, event.getResult());
        Assertions.assertEquals("validation_error", event.getErrorCode());
        Assertions.assertEquals("Schedule is paused", event.getErrorMessage());
        Assertions.assertEquals(schedule.getId().toString(), event.getEntityId());
    }

    private ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder journalRecorder() {
        ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder =
                Mockito.mock(ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "activityRecorder", recorder);
        return recorder;
    }

    private ru.hgd.sdlc.application.useractivity.model.UserActivityRecord recordedIndependently(
            ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder) {
        ArgumentCaptor<ru.hgd.sdlc.application.useractivity.model.UserActivityRecord> event =
                ArgumentCaptor.forClass(ru.hgd.sdlc.application.useractivity.model.UserActivityRecord.class);
        Mockito.verify(recorder).recordIndependent(event.capture());
        return event.getValue();
    }

    private ru.hgd.sdlc.application.useractivity.model.UserActivityRecord recorded(
            ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder) {
        ArgumentCaptor<ru.hgd.sdlc.application.useractivity.model.UserActivityRecord> event =
                ArgumentCaptor.forClass(ru.hgd.sdlc.application.useractivity.model.UserActivityRecord.class);
        Mockito.verify(recorder).record(event.capture());
        return event.getValue();
    }

    @Test
    void publishFailedRunOfScheduleIsNotAnOverlap() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.SKIP);
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.CREATED).build();
        Mockito.doReturn(run).when(executionStartUseCase).createRun(Mockito.any(), Mockito.isNull());

        service.dispatchDueSchedule(schedule.getId(), Instant.parse("2026-05-29T10:15:30Z"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.Collection<RunStatus>> overlaps = ArgumentCaptor.forClass(java.util.Collection.class);
        Mockito.verify(runRepository, Mockito.atLeastOnce())
                .existsActiveByScheduleIdAndStatuses(Mockito.eq(schedule.getId()), overlaps.capture());
        Assertions.assertFalse(overlaps.getValue().contains(RunStatus.PUBLISH_FAILED));
        Assertions.assertTrue(overlaps.getValue().containsAll(java.util.List.of(
                RunStatus.RUNNING, RunStatus.QUEUED, RunStatus.WAITING_GATE, RunStatus.WAITING_PUBLISH,
                RunStatus.AWAITING_MERGE, RunStatus.WAITING_EXTERNAL_GATE)));
        Assertions.assertEquals(run.getId(), schedule.getLastRunId());
        Assertions.assertNull(schedule.getLastLaunchErrorCode());
    }

    @Test
    void unrelatedConflictRemainsFailureAndLogsOriginalException() {
        RunScheduleEntity schedule = dueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var failure = new ru.hgd.sdlc.domain.shared.ConflictException("unrelated conflict");
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull())).thenThrow(failure);
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(RunScheduleService.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            service.dispatchDueSchedule(schedule.getId(), Instant.parse("2026-05-29T10:15:30Z"));

            Assertions.assertEquals("SCHEDULE_RUN_CREATE_FAILED", schedule.getLastLaunchErrorCode());
            Assertions.assertEquals("unrelated conflict", schedule.getLastLaunchErrorMessage());
            Assertions.assertFalse(schedule.isQueueOnePending());
            Assertions.assertTrue(appender.list.stream().anyMatch(event ->
                    event.getFormattedMessage().contains("schedule_run_create_failed schedule_id=" + schedule.getId())
                            && event.getThrowableProxy() != null
                            && event.getThrowableProxy().getMessage().equals("unrelated conflict")));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private void rejectParallelLaunch() {
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenThrow(new RunParallelismConflictException("branch occupied"));
    }

    private RunScheduleEntity dueSchedule(RunScheduleOverlapStrategy strategy) {
        RunScheduleEntity schedule = RunScheduleEntity.builder()
                .id(UUID.randomUUID()).projectId(UUID.randomUUID())
                .flowCanonicalName("flow@test").targetBranch("main").featureRequest("Scheduled work")
                .status(RunScheduleStatus.ACTIVE).overlapStrategy(strategy)
                .cronExpr("0 */30 * * * *").timezone("UTC")
                .nextFireAt(Instant.parse("2026-05-29T10:00:00Z"))
                .lastRunId(UUID.randomUUID()).lastRunStatus("completed").build();
        Mockito.when(scheduleRepository.findById(schedule.getId())).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(scheduleRepository.save(schedule)).thenReturn(schedule);
        return schedule;
    }

    @Test
    void createScheduleFailsWhenCronInvalid() {
        CreateRunScheduleCommand command = new CreateRunScheduleCommand(
                UUID.randomUUID(),
                "main",
                "flow@test",
                "Implement schedule",
                "isolated_attempt_sessions",
                "local",
                "require_all_gates",
                null,
                Map.of("ticket", "ABC-1"),
                java.util.List.of(),
                false,
                "bad cron",
                "Europe/Moscow",
                "skip",
                java.util.List.of(),
                Map.of(),
                null,
                Map.of()
        );

        Assertions.assertThrows(ValidationException.class, () -> service.create(command, null));
        Mockito.verify(scheduleRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void createScheduleValidatesPublishModeAgainstSelectedProjectProvider() {
        UUID projectId = UUID.randomUUID();
        Project project = new Project();
        project.setId(projectId);
        Mockito.when(projectRepository.findById(projectId)).thenReturn(java.util.Optional.of(project));
        CreateRunScheduleCommand command = new CreateRunScheduleCommand(
                projectId,
                "main",
                "flow@test",
                "Implement schedule",
                "isolated_attempt_sessions",
                "pr",
                "require_all_gates",
                null,
                Map.of(),
                java.util.List.of(),
                false,
                "0 0 * * * *",
                "Europe/Moscow",
                "skip",
                java.util.List.of(),
                Map.of(),
                null,
                Map.of()
        );

        service.create(command, null);

        Mockito.verify(scmProviderUsageService).validateProjectPublishMode(project, RunPublishMode.PR);
    }

    @Test
    void triggerNowCreatesRunWithScheduleLaunchSource() {
        UUID scheduleId = UUID.randomUUID();
        RunScheduleEntity schedule = RunScheduleEntity.builder()
                .id(scheduleId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .featureRequest("Scheduled work")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .status(RunScheduleStatus.ACTIVE)
                .build();
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.CREATED)
                .build();
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.doReturn(run).when(executionStartUseCase).createRun(Mockito.any(), Mockito.isNull());
        Mockito.when(scheduleRepository.save(schedule)).thenReturn(schedule);

        service.triggerNow(scheduleId);

        ArgumentCaptor<CreateRunCommand> command = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(command.capture(), Mockito.isNull());
        Assertions.assertEquals("schedule", command.getValue().launchSource());
    }

    @Test
    void manualTriggerIsJournaledAsTheUsersActionReferencingTheCreatedRun() {
        UUID scheduleId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        RunScheduleEntity schedule = RunScheduleEntity.builder()
                .id(scheduleId)
                .projectId(projectId)
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .featureRequest("Scheduled work")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .status(RunScheduleStatus.ACTIVE)
                .build();
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.CREATED)
                .build();
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.doReturn(run).when(executionStartUseCase).createRun(Mockito.any(), Mockito.isNull());
        Mockito.when(scheduleRepository.save(schedule)).thenReturn(schedule);
        ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder recorder =
                Mockito.mock(ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "activityRecorder", recorder);

        service.triggerNow(scheduleId);

        ArgumentCaptor<ru.hgd.sdlc.application.useractivity.model.UserActivityRecord> event =
                ArgumentCaptor.forClass(ru.hgd.sdlc.application.useractivity.model.UserActivityRecord.class);
        Mockito.verify(recorder).record(event.capture());
        Assertions.assertEquals(ru.hgd.sdlc.domain.useractivity.UserActivityType.USER_MUTATION, event.getValue().getType());
        Assertions.assertEquals("run_schedules.trigger", event.getValue().getAction());
        Assertions.assertEquals("run", event.getValue().getEntityType());
        Assertions.assertEquals(run.getId().toString(), event.getValue().getEntityId());
        Assertions.assertEquals("flow@test", event.getValue().getEntityTitle());
        Assertions.assertEquals(projectId, event.getValue().getProjectId());
        // запустил человек, а не планировщик: ни пометки «по расписанию», ни системного исполнителя
        Assertions.assertFalse(event.getValue().isScheduled());
        Assertions.assertNull(event.getValue().getOnBehalfOf());
    }

    @Test
    void triggerUsesSavedAdapterBindingEvenWhenAnotherAdapterAppears() {
        UUID scheduleId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        Map<String, String> pinned = Map.of("gate", "jenkins@first");
        RunScheduleEntity schedule = RunScheduleEntity.builder().id(scheduleId).projectId(projectId)
                .targetBranch("main").flowCanonicalName("flow@test").featureRequest("Scheduled work")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL).gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .status(RunScheduleStatus.ACTIVE)
                .externalGateBindingsJson("{\"gate\":\"jenkins@first\"}").build();
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(bindingService.validateStored(projectId, "flow@test", pinned)).thenReturn(pinned);
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.CREATED).build());
        Mockito.when(scheduleRepository.save(schedule)).thenReturn(schedule);

        service.triggerNow(scheduleId);

        ArgumentCaptor<CreateRunCommand> command = ArgumentCaptor.forClass(CreateRunCommand.class);
        Mockito.verify(executionStartUseCase).createRun(command.capture(), Mockito.isNull());
        Assertions.assertEquals(pinned, command.getValue().externalGateBindings());
        Assertions.assertNull(schedule.getLastLaunchErrorCode());
    }

    @Test
    void staleBindingRecordsErrorWithoutCreatingRun() {
        UUID scheduleId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        RunScheduleEntity schedule = RunScheduleEntity.builder().id(scheduleId).projectId(projectId)
                .flowCanonicalName("flow@test").status(RunScheduleStatus.ACTIVE)
                .externalGateBindingsJson("{\"gate\":\"jenkins@missing\"}")
                .lastRunId(UUID.randomUUID()).build();
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(scheduleRepository.save(schedule)).thenReturn(schedule);
        Mockito.when(bindingService.validateStored(Mockito.eq(projectId), Mockito.eq("flow@test"), Mockito.anyMap()))
                .thenThrow(new ru.hgd.sdlc.application.externalgate.service.ExternalGateScheduleBindingService.BindingException(
                        "EXTERNAL_ADAPTER_CHOICE_INVALID", "Adapter unavailable"));

        service.triggerNow(scheduleId);

        Mockito.verify(executionStartUseCase, Mockito.never()).createRun(Mockito.any(), Mockito.any());
        Assertions.assertNull(schedule.getLastRunStatus());
        Assertions.assertEquals("EXTERNAL_ADAPTER_CHOICE_INVALID", schedule.getLastLaunchErrorCode());
        Assertions.assertNotNull(schedule.getLastRunId());
    }

    @Test
    void updateWithoutBindingFieldKeepsPinnedAdapter() {
        UUID projectId = UUID.randomUUID();
        UUID scheduleId = UUID.randomUUID();
        RunScheduleEntity schedule = RunScheduleEntity.builder()
                .id(scheduleId).projectId(projectId).flowCanonicalName("flow@test")
                .externalGateBindingsJson("{\"gate\":\"jenkins@pinned\"}").build();
        Project project = new Project();
        project.setId(projectId);
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(java.util.Optional.of(project));

        service.update(scheduleId, updateCommand(projectId, null));

        Mockito.verify(bindingService).resolve(projectId, "flow@test",
                Map.of("gate", "jenkins@pinned"));
    }

    @Test
    void updateWithExplicitEmptyBindingMapRequestsNewAutoSelection() {
        UUID projectId = UUID.randomUUID();
        UUID scheduleId = UUID.randomUUID();
        RunScheduleEntity schedule = RunScheduleEntity.builder()
                .id(scheduleId).projectId(projectId).flowCanonicalName("flow@test")
                .externalGateBindingsJson("{\"gate\":\"jenkins@pinned\"}").build();
        Project project = new Project();
        project.setId(projectId);
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(java.util.Optional.of(project));

        service.update(scheduleId, updateCommand(projectId, Map.of()));

        Mockito.verify(bindingService).resolve(projectId, "flow@test", Map.of());
    }

    @Test
    void impossibleCronCannotMutateScheduleOnUpdateOrResume() {
        var schedule = dueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var next = schedule.getNextFireAt();
        var impossible = withField(updateCommand(schedule.getProjectId(), Map.of()), "cronExpr", "0 0 0 31 2 *");
        Assertions.assertThrows(ValidationException.class, () -> service.update(schedule.getId(), impossible));
        Assertions.assertEquals(next, schedule.getNextFireAt());
        Assertions.assertEquals("0 */30 * * * *", schedule.getCronExpr());
        schedule.setCronExpr("0 0 0 31 2 *");
        schedule.setStatus(RunScheduleStatus.PAUSED);
        Assertions.assertThrows(ValidationException.class, () -> service.resume(schedule.getId()));
        Assertions.assertEquals(RunScheduleStatus.PAUSED, schedule.getStatus());
        Mockito.verify(scheduleRepository, Mockito.never()).save(Mockito.any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"cronExpr,cron_expr,128", "timezone,timezone,64",
            "flowCanonicalName,flow_canonical_name,255", "targetBranch,target_branch,255",
            "workBranch,work_branch,255", "flowRepositoryAlias,flow_repository_alias,64"})
    void oversizedFieldsFailBeforePersistence(String field, String apiField, int max) {
        var command = withField(updateCommand(UUID.randomUUID(), Map.of()), field, "x".repeat(max + 1));
        var error = Assertions.assertThrows(ValidationException.class, () -> service.create(command, null));
        Assertions.assertTrue(error.getMessage().contains(apiField));
        Mockito.verifyNoInteractions(scheduleRepository);
    }

    @Test
    void leapDayAndUnicodeBranchAtDatabaseLimitAreAccepted() {
        UUID projectId = UUID.randomUUID();
        Mockito.when(projectRepository.findById(projectId)).thenReturn(java.util.Optional.of(new Project()));
        Mockito.when(createRunValidator.normalizeBranch(Mockito.any())).thenAnswer(call -> call.getArgument(0));
        Mockito.when(scheduleRepository.save(Mockito.any())).thenAnswer(call -> call.getArgument(0));
        var command = withField(withField(updateCommand(projectId, Map.of()), "cronExpr", "0 0 0 29 2 *"),
                "targetBranch", "😀".repeat(255));
        var result = service.create(command, null);
        Assertions.assertEquals(Instant.parse("2028-02-29T00:00:00Z"), result.getNextFireAt());
        Assertions.assertEquals("😀".repeat(255), result.getTargetBranch());
        Assertions.assertThrows(ValidationException.class, () -> service.create(
                withField(command, "targetBranch", "😀".repeat(256)), null));
    }

    @Test
    void noOpSavePreservesPendingCronAndVersionButConfigurationChangeCancelsPending() {
        UUID projectId = UUID.randomUUID();
        Mockito.when(projectRepository.findById(projectId)).thenReturn(java.util.Optional.of(new Project()));
        Mockito.when(scheduleRepository.save(Mockito.any())).thenAnswer(call -> call.getArgument(0));
        var command = withField(updateCommand(projectId, Map.of()), "env", Map.of("A", 1, "B", 2));
        var schedule = service.create(command, null);
        Mockito.when(scheduleRepository.findById(schedule.getId())).thenReturn(java.util.Optional.of(schedule));
        schedule.setQueueOnePending(true);
        schedule.setEnvJson("{\"B\":2,\"A\":1}");
        schedule.setLastRunStatus("completed");
        var next = schedule.getNextFireAt();
        Mockito.clearInvocations(scheduleRepository);
        var result = service.update(schedule.getId(), command);
        Assertions.assertSame(schedule, result);
        Assertions.assertTrue(result.isQueueOnePending());
        Assertions.assertEquals(next, result.getNextFireAt());
        Mockito.verify(scheduleRepository, Mockito.never()).save(Mockito.any());
        result = service.update(schedule.getId(), withField(command, "featureRequest", "Changed"));
        Assertions.assertFalse(result.isQueueOnePending());
        Assertions.assertEquals("completed", result.getLastRunStatus());
        Mockito.verify(scheduleRepository).save(Mockito.any());
    }

    @Test
    void capacityWaitCreatesNoRunAndDoesNotRewriteUnchangedPending() {
        var schedule = dueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        Mockito.when(executionStartUseCase.canAcceptStart()).thenReturn(false);
        var now = Instant.parse("2026-05-29T10:15:30Z");
        service.dispatchDueSchedule(schedule.getId(), now);
        service.dispatchDueSchedule(schedule.getId(), now.plusSeconds(15));
        Assertions.assertTrue(schedule.isQueueOnePending());
        Assertions.assertTrue(schedule.getNextFireAt().isAfter(now));
        Mockito.verify(executionStartUseCase, Mockito.never()).prepareRun(Mockito.any(), Mockito.any());
        Mockito.verify(scheduleRepository).save(schedule);
        Mockito.when(executionStartUseCase.canAcceptStart()).thenReturn(true);
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.any()))
                .thenReturn(RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.CREATED).build());
        service.dispatchDueSchedule(schedule.getId(), now.plusSeconds(30));
        Assertions.assertFalse(schedule.isQueueOnePending());
        Mockito.verify(executionStartUseCase).dispatchStartRun(schedule.getLastRunId());
    }

    @Test
    void knownFailureConsumesPendingAndDoesNotRetryBeforeNextCronOrChangePreviousRun() {
        var schedule = dueSchedule(RunScheduleOverlapStrategy.QUEUE_ONE);
        var previousRun = schedule.getLastRunId();
        schedule.setQueueOnePending(true);
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.any()))
                .thenThrow(new ValidationException("invalid configuration"));
        var now = Instant.parse("2026-05-29T10:15:30Z");
        service.dispatchDueSchedule(schedule.getId(), now);
        service.dispatchDueSchedule(schedule.getId(), now.plusSeconds(15));
        Assertions.assertFalse(schedule.isQueueOnePending());
        Assertions.assertEquals(previousRun, schedule.getLastRunId());
        Assertions.assertEquals("completed", schedule.getLastRunStatus());
        Assertions.assertEquals("SCHEDULE_RUN_CREATE_FAILED", schedule.getLastLaunchErrorCode());
        Mockito.verify(executionStartUseCase).prepareRun(Mockito.any(), Mockito.any());
    }

    private CreateRunScheduleCommand withField(CreateRunScheduleCommand source, String name, Object value) {
        var mapper = new ObjectMapper();
        var fields = mapper.convertValue(source, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
        fields.put(name, value);
        return mapper.convertValue(fields, CreateRunScheduleCommand.class);
    }

    private static CreateRunScheduleCommand updateCommand(UUID projectId, Map<String, String> bindings) {
        return new CreateRunScheduleCommand(projectId, "main", "flow@test", "Scheduled work",
                "isolated_attempt_sessions", "local", "require_all_gates", null, Map.of(),
                java.util.List.of(), false, "0 0 * * * *", "UTC", "skip", java.util.List.of(),
                Map.of(), null, Map.of(), bindings);
    }
}
