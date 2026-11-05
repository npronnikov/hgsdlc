package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.result.ScheduleTriggerOutcome;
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
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;

import java.time.Instant;
import java.util.List;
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
                new ru.hgd.sdlc.application.execution.service.RunScheduleOutcomeTxService(scheduleRepository)
        );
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

    // V10: лимиты колонок расписания — до parseCron и любых side effects
    @Test
    void createScheduleRejectsOverlongCronAndTimezoneWithViolations() {
        CreateRunScheduleCommand overlongCron = new CreateRunScheduleCommand(
                UUID.randomUUID(), "main", "flow@test", "Scheduled work",
                "isolated_attempt_sessions", "local", "require_all_gates", null, Map.of(),
                java.util.List.of(), false, "0".repeat(129), "Europe/Moscow", "skip",
                java.util.List.of(), Map.of(), null, Map.of()
        );
        ValidationException cronError = Assertions.assertThrows(ValidationException.class,
                () -> service.create(overlongCron, null));
        Assertions.assertEquals("/cron_expr", cronError.getViolations().getFirst().path());
        Assertions.assertEquals("max_length", cronError.getViolations().getFirst().code());
        CreateRunScheduleCommand overlongZone = new CreateRunScheduleCommand(
                UUID.randomUUID(), "main", "flow@test", "Scheduled work",
                "isolated_attempt_sessions", "local", "require_all_gates", null, Map.of(),
                java.util.List.of(), false, "0 0 * * * *", "Z".repeat(65), "skip",
                java.util.List.of(), Map.of(), null, Map.of()
        );
        ValidationException zoneError = Assertions.assertThrows(ValidationException.class,
                () -> service.create(overlongZone, null));
        Assertions.assertEquals("/timezone", zoneError.getViolations().getFirst().path());
        Assertions.assertEquals("max_length", zoneError.getViolations().getFirst().code());
        Mockito.verify(scheduleRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void createScheduleAcceptsValidCronAtColumnLimit() {
        UUID projectId = UUID.randomUUID();
        Project project = new Project();
        project.setId(projectId);
        Mockito.when(projectRepository.findById(projectId)).thenReturn(java.util.Optional.of(project));
        Mockito.when(scheduleRepository.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));
        String cron = "0" + " ".repeat(118) + "0 * * * *";
        Assertions.assertEquals(128, cron.length());
        CreateRunScheduleCommand command = new CreateRunScheduleCommand(
                projectId, "main", "flow@test", "Scheduled work",
                "isolated_attempt_sessions", "local", "require_all_gates", null, Map.of(),
                java.util.List.of(), false, cron, "Europe/Moscow", "skip",
                java.util.List.of(), Map.of(), null, Map.of()
        );

        RunScheduleEntity saved = Assertions.assertDoesNotThrow(() -> service.create(command, null));

        Assertions.assertNotNull(saved.getNextFireAt());
        Mockito.verify(scheduleRepository).save(saved);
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
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull())).thenReturn(run);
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


    // === O01: достоверный исход trigger (readable-validation-errors 10.2) ===

    private RunScheduleEntity activeSchedule(UUID scheduleId, UUID projectId) {
        return RunScheduleEntity.builder().id(scheduleId).projectId(projectId)
                .targetBranch("main").flowCanonicalName("flow@test").featureRequest("Scheduled work")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL).gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .status(RunScheduleStatus.ACTIVE).build();
    }

    @Test
    void triggerNowValidationFailureReportsFailedOutcomeWithViolationsAndKeepsOldRunId() {
        UUID scheduleId = UUID.randomUUID();
        UUID previousRunId = UUID.randomUUID();
        RunScheduleEntity schedule = activeSchedule(scheduleId, UUID.randomUUID());
        schedule.setLastRunId(previousRunId);
        schedule.setLastRunStatus("succeeded");
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(scheduleRepository.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenThrow(ValidationException.ofViolations(List.of(new ru.hgd.sdlc.domain.shared.ValidationViolation(
                        "required", ru.hgd.sdlc.domain.shared.ValidationViolation.Location.BODY,
                        "/env/REQUIRED_TOKEN", "is required", Map.of())), false));

        ScheduleTriggerOutcome outcome = service.triggerNow(scheduleId);

        Assertions.assertFalse(outcome.result().created());
        Assertions.assertEquals("validation_error", outcome.result().errorCode());
        Assertions.assertEquals("failed_to_create", schedule.getLastRunStatus());
        Assertions.assertEquals("validation_error", schedule.getLastLaunchErrorCode());
        Assertions.assertTrue(schedule.getLastLaunchErrorJson().contains("/env/REQUIRED_TOKEN"));
        // старый run не выдаётся за результат нового trigger
        Assertions.assertEquals(previousRunId, schedule.getLastRunId());
        Mockito.verify(executionStartUseCase, Mockito.times(1)).createRun(Mockito.any(), Mockito.isNull());
    }

    @Test
    void triggerNowTechnicalFailureKeepsGenericCodeAndHidesRawMessage() {
        UUID scheduleId = UUID.randomUUID();
        RunScheduleEntity schedule = activeSchedule(scheduleId, UUID.randomUUID());
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(scheduleRepository.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenThrow(new IllegalStateException("jdbc connect to secret-host:5432 failed"));

        ScheduleTriggerOutcome outcome = service.triggerNow(scheduleId);

        Assertions.assertFalse(outcome.result().created());
        Assertions.assertEquals("SCHEDULE_RUN_CREATE_FAILED", outcome.result().errorCode());
        Assertions.assertFalse(schedule.getLastLaunchErrorJson().contains("secret-host"));
        Assertions.assertFalse(schedule.getLastLaunchErrorJson().contains("jdbc"));
        Assertions.assertTrue(schedule.getLastLaunchErrorJson().contains("Scheduled run could not be created"));
    }

    @Test
    void triggerNowSuccessClearsStoredDiagnostics() {
        UUID scheduleId = UUID.randomUUID();
        RunScheduleEntity schedule = activeSchedule(scheduleId, UUID.randomUUID());
        schedule.setLastRunStatus("failed_to_create");
        schedule.setLastLaunchErrorCode("SCHEDULE_RUN_CREATE_FAILED");
        schedule.setLastLaunchErrorJson("{\"code\":\"SCHEDULE_RUN_CREATE_FAILED\"}");
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(scheduleRepository.save(Mockito.any())).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenReturn(RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.CREATED).build());

        ScheduleTriggerOutcome outcome = service.triggerNow(scheduleId);

        Assertions.assertTrue(outcome.result().created());
        Assertions.assertNull(schedule.getLastLaunchErrorCode());
        Assertions.assertNull(schedule.getLastLaunchErrorJson());
        Assertions.assertNotEquals("failed_to_create", schedule.getLastRunStatus());
    }

    @Test
    void diagnosticsCommitConflictDoesNotRetryCreateRunOrFakeSuccess() {
        UUID scheduleId = UUID.randomUUID();
        UUID previousRunId = UUID.randomUUID();
        RunScheduleEntity schedule = activeSchedule(scheduleId, UUID.randomUUID());
        schedule.setLastRunId(previousRunId);
        Mockito.when(scheduleRepository.findById(scheduleId)).thenReturn(java.util.Optional.of(schedule));
        Mockito.when(executionStartUseCase.createRun(Mockito.any(), Mockito.isNull()))
                .thenThrow(new ValidationException("flow is not published"));
        // фиксация диагностик конфликтует (optimistic lock) — исход остаётся failed
        Mockito.when(scheduleRepository.save(Mockito.any()))
                .thenThrow(new org.springframework.orm.ObjectOptimisticLockingFailureException(
                        RunScheduleEntity.class, scheduleId));

        ScheduleTriggerOutcome outcome = service.triggerNow(scheduleId);

        Mockito.verify(executionStartUseCase, Mockito.times(1)).createRun(Mockito.any(), Mockito.isNull());
        Assertions.assertFalse(outcome.result().created());
        Assertions.assertEquals("validation_error", outcome.result().errorCode());
        Assertions.assertEquals(previousRunId, outcome.schedule().getLastRunId());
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

    private static CreateRunScheduleCommand updateCommand(UUID projectId, Map<String, String> bindings) {
        return new CreateRunScheduleCommand(projectId, "main", "flow@test", "Scheduled work",
                "isolated_attempt_sessions", "local", "require_all_gates", null, Map.of(),
                java.util.List.of(), false, "0 0 * * * *", "UTC", "skip", java.util.List.of(),
                Map.of(), null, Map.of(), bindings);
    }
}
