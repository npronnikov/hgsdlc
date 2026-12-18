package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OwnedRunStopServiceTest {
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final ExecutionRunScheduleRepository schedules = mock(ExecutionRunScheduleRepository.class);
    private final ExecutionAuditEventRepository audits = mock(ExecutionAuditEventRepository.class);
    private final RunWakeUseCase workers = mock(RunWakeUseCase.class);
    private final ActivityRequestContextPort requestContext = mock(ActivityRequestContextPort.class);
    private final OwnedRunStopService service = new OwnedRunStopService(runs, schedules,
            mock(AuthorizationService.class), mock(IdentityPort.class), audits,
            new JsonPayloads(new ObjectMapper()), mock(ClockPort.class), workers,
            mock(WorkerRegistryRepository.class), mock(RunWorkerQueueRepository.class));

    OwnedRunStopServiceTest() {
        ReflectionTestUtils.setField(service, "requestContext", requestContext);
        // хранилище возвращает сохранённое событие — его последовательность попадает в журнал приложения
        when(audits.save(any(AuditEventEntity.class))).thenAnswer(call -> call.getArgument(0));
    }

    @ParameterizedTest
    @EnumSource(value = RunStatus.class, names = {"COMPLETED", "FAILED", "CANCELLED"})
    void stopOfAFinishedRunChangesNothingAndIsLeftOnTheRequest(RunStatus status) {
        RunEntity run = run(status);
        lockReturns(run);

        RunEntity stopped = service.requestStop(run.getId(), null, locked -> { throw new AssertionError("guard ran"); },
                "too late");

        assertThat(stopped).isSameAs(run);
        assertThat(stopped.getStatus()).isEqualTo(status);
        verify(requestContext).markNoEffect("run_already_finished",
                "Run is already finished: " + status.name().toLowerCase(Locale.ROOT));
        // ни события остановки, ни пробуждения исполнителя
        verifyNoInteractions(audits, workers);
    }

    @Test
    void repeatedStopOfAStoppingRunIsNamedSo() {
        RunEntity run = run(RunStatus.STOPPING);
        lockReturns(run);

        service.requestStop(run.getId(), null, locked -> { }, null);

        verify(requestContext).markNoEffect("run_already_stopping", "Run is already stopping: stopping");
        verifyNoInteractions(audits, workers);
    }

    @Test
    void stopOfARunningRunKeepsTheCommentWithTheStopRequest() {
        RunEntity run = run(RunStatus.RUNNING);
        lockReturns(run);
        User user = User.builder().username("alice").build();

        RunEntity stopped = service.requestStop(run.getId(), user, locked -> { }, "  wrong branch  ");

        assertThat(stopped.getStatus()).isEqualTo(RunStatus.STOPPING);
        ArgumentCaptor<AuditEventEntity> saved = ArgumentCaptor.forClass(AuditEventEntity.class);
        verify(audits).save(saved.capture());
        assertThat(saved.getValue().getEventType()).isEqualTo(AuditEvent.RUN_STOP_REQUESTED);
        assertThat(saved.getValue().getPayloadJson())
                .isEqualTo("{\"from_status\":\"running\",\"comment\":\"wrong branch\"}");
        verify(workers).wakeAfterCommit(run.getId());
        verify(requestContext, never()).markNoEffect(anyString(), anyString());
    }

    @Test
    void longCommentIsCutToTheLimitOfAJournalString() {
        RunEntity run = run(RunStatus.RUNNING);
        lockReturns(run);

        service.requestStop(run.getId(), null, locked -> { }, "y".repeat(700));

        ArgumentCaptor<AuditEventEntity> saved = ArgumentCaptor.forClass(AuditEventEntity.class);
        verify(audits).save(saved.capture());
        assertThat(saved.getValue().getPayloadJson()).doesNotContain("y".repeat(501)).contains("y".repeat(500));
    }

    @Test
    void withoutACommentTheStopRequestIsWrittenAsBefore() {
        RunEntity run = run(RunStatus.RUNNING);
        lockReturns(run);

        service.requestStop(run.getId(), null, locked -> { }, "   ");

        ArgumentCaptor<AuditEventEntity> saved = ArgumentCaptor.forClass(AuditEventEntity.class);
        verify(audits).save(saved.capture());
        assertThat(saved.getValue().getPayloadJson()).isEqualTo("{\"from_status\":\"running\"}");
    }

    @Test
    void withoutTheJournalPortTheStopStillWorks() {
        RunEntity run = run(RunStatus.COMPLETED);
        lockReturns(run);
        ReflectionTestUtils.setField(service, "requestContext", null);

        assertThat(service.requestStop(run.getId(), null, locked -> { }, null)).isSameAs(run);
        verifyNoInteractions(audits, workers);
    }

    private void lockReturns(RunEntity run) {
        when(runs.findScheduleId(run.getId())).thenReturn(Optional.empty());
        when(runs.findByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
    }

    private static RunEntity run(RunStatus status) {
        return RunEntity.builder().id(UUID.randomUUID()).projectId(UUID.randomUUID()).targetBranch("main")
                .flowCanonicalName("flow@stop").flowSnapshotJson("{}").status(status).build();
    }
}
