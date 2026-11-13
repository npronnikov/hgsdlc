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

    @BeforeEach
    void setUp() {
        scheduleRepository = Mockito.mock(ExecutionRunScheduleRepository.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        executionStartUseCase = Mockito.mock(ExecutionStartUseCase.class);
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
                Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class)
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
        Assertions.assertEquals(window, schedule.getNextFireAt());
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
        Assertions.assertEquals("failed_to_create", schedule.getLastRunStatus());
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
        Assertions.assertEquals("failed_to_create", schedule.getLastRunStatus());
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
