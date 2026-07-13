package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

class RunScheduleServiceTest {

    private ExecutionRunScheduleRepository scheduleRepository;
    private RunScheduleService service;

    @BeforeEach
    void setUp() {
        scheduleRepository = Mockito.mock(ExecutionRunScheduleRepository.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionStartUseCase executionStartUseCase = Mockito.mock(ExecutionStartUseCase.class);
        CreateRunValidator createRunValidator = Mockito.mock(CreateRunValidator.class);
        JsonPayloads jsonPayloads = new JsonPayloads(new ObjectMapper());
        ClockPort clockPort = Mockito.mock(ClockPort.class);
        IdentityPort identityPort = Mockito.mock(IdentityPort.class);
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-05-29T10:15:30Z"));
        Mockito.when(identityPort.resolveActorId(Mockito.any())).thenReturn("test-user");

        service = new RunScheduleService(
                scheduleRepository,
                runRepository,
                executionStartUseCase,
                createRunValidator,
                jsonPayloads,
                new ObjectMapper(),
                clockPort,
                identityPort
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
}
