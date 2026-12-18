package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.execution.port.out.ScheduledRunPreparation;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.project.Project;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

class RunScheduleServiceTest {

    private ExecutionRunScheduleRepository scheduleRepository;
    private CreateRunValidator createRunValidator;
    private ProjectRepository projectRepository;
    private ScmProviderUsageService scmProviderUsageService;
    private OwnedRunScheduleState calendar;
    private ru.hgd.sdlc.application.externalgate.service.ExternalGateScheduleBindingService bindingService;
    private RunScheduleService service;
    private ExecutionRunRepository runRepository;

    @BeforeEach
    void setUp() {
        scheduleRepository = Mockito.mock(ExecutionRunScheduleRepository.class);
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        var preparation = Mockito.mock(ScheduledRunPreparation.class);
        calendar = Mockito.mock(OwnedRunScheduleState.class);
        Mockito.when(calendar.now()).thenReturn(Instant.parse("2026-05-29T10:15:30Z"));
        Mockito.when(scheduleRepository.findByIdForUpdate(Mockito.any())).thenAnswer(invocation ->
                scheduleRepository.findById(invocation.getArgument(0)));
        createRunValidator = Mockito.mock(CreateRunValidator.class);
        projectRepository = Mockito.mock(ProjectRepository.class);
        scmProviderUsageService = Mockito.mock(ScmProviderUsageService.class);
        bindingService = Mockito.mock(ru.hgd.sdlc.application.externalgate.service.ExternalGateScheduleBindingService.class);
        Mockito.when(bindingService.resolve(Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(Map.of());
        JsonPayloads jsonPayloads = new JsonPayloads(new ObjectMapper());
        IdentityPort identityPort = Mockito.mock(IdentityPort.class);
        Mockito.when(identityPort.resolveActorId(Mockito.any())).thenReturn("test-user");
        Mockito.when(createRunValidator.normalizeBranch(Mockito.any())).thenReturn("main");
        Mockito.when(createRunValidator.resolvePublishMode(Mockito.any())).thenReturn(RunPublishMode.PR);
        Mockito.when(createRunValidator.resolveGateMode(Mockito.any())).thenReturn(RunGateMode.REQUIRE_ALL_GATES);
        Mockito.when(createRunValidator.resolveAiSessionMode(Mockito.any()))
                .thenReturn(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS);

        service = new RunScheduleService(
                scheduleRepository,
                runRepository,
                preparation,
                createRunValidator,
                jsonPayloads,
                new ObjectMapper(),
                identityPort,
                projectRepository,
                scmProviderUsageService,
                bindingService,
                Mockito.mock(RunWakeUseCase.class),
                new RuntimeStartupAdmission(),
                calendar,
                Mockito.mock(OperationGateway.class),
                Mockito.mock(IdempotencyService.class),
                Mockito.mock(IdempotencyRepository.class),
                Mockito.mock(RunAccess.class)
        );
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
        Mockito.verify(calendar, Mockito.never()).setPendingFire(Mockito.any(), Mockito.any());
        result = service.update(schedule.getId(), withField(command, "featureRequest", "Changed"));
        Assertions.assertFalse(result.isQueueOnePending());
        Assertions.assertEquals("completed", result.getLastRunStatus());
        Mockito.verify(scheduleRepository).save(Mockito.any());
        Mockito.verify(calendar).setPendingFire(schedule.getId(), null);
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
