package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.execution.support.RunOperationWithoutEffect;
import ru.hgd.sdlc.application.execution.support.RunStatusChangeLock;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunStopReason;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/** Durable Stop for the owned runtime, enabled with the rest of worker execution v2. */
@RequiredArgsConstructor
public class OwnedRunStopService {
    private static final Logger log = LoggerFactory.getLogger(OwnedRunStopService.class);
    private static final int MAX_COMMENT = 500;

    private final ExecutionRunRepository runs;
    private final ExecutionRunScheduleRepository schedules;
    private final AuthorizationService authorization;
    private final IdentityPort identities;
    private final ExecutionAuditEventRepository audits;
    private final JsonPayloads json;
    private final ClockPort clock;
    private final RunWakeUseCase workers;
    private final WorkerRegistryRepository registry;
    private final RunWorkerQueueRepository queue;

    // служба собирается и в контекстах без адаптера запроса (тесты остановки): порт необязателен
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ActivityRequestContextPort requestContext;

    @Transactional
    public RunEntity requestStop(UUID runId, User user, Consumer<RunEntity> validate) {
        return requestStop(runId, user, validate, null);
    }

    /** {@code comment} — необязательный комментарий отмены: он остаётся в аудите запуска и переходит в журнал действий. */
    @Transactional
    public RunEntity requestStop(UUID runId, User user, Consumer<RunEntity> validate, String comment) {
        var run = RunStatusChangeLock.lock(runs, schedules, runId);
        if (user != null) {
            authorization.requireRunOperate(runId, user);
        }
        if (RunOperationWithoutEffect.cancelChangesNothing(run.getStatus())) {
            // ответ клиенту прежний; журналу исход известен здесь
            RunOperationWithoutEffect.mark(requestContext, run.getStatus());
            return run;
        }
        validate.accept(run);
        recordStopRequested(run, user == null ? ActorType.SYSTEM : ActorType.HUMAN,
                identities.resolveActorId(user), null, comment);
        workers.wakeAfterCommit(runId);
        return run;
    }

    @Transactional
    public void requestOperatorStop(Identity owner, UUID runId, String actorId) {
        if (!registry.lockOperatorShutdown(owner)) {
            return;
        }
        var run = RunStatusChangeLock.lock(runs, schedules, runId);
        if (queue.findOwner(runId).filter(owner.workerId()::equals).isEmpty() || !run.getStatus().isActive()
                || run.getStatus().isStoppingOrCancelled()) {
            return;
        }
        recordStopRequested(run, ActorType.HUMAN, actorId, RunStopReason.WORKER_OPERATOR_SHUTDOWN, null);
    }

    private void recordStopRequested(RunEntity run, ActorType actorType, String actorId, RunStopReason reason,
            String comment) {
        RunStatus previous = run.getStatus();
        run.setStatus(RunStatus.STOPPING);
        if (reason != null) {
            run.setErrorCode(reason.name());
            run.setErrorMessage(reason.message());
        }
        runs.save(run);
        RunScheduleStatus.updateLastRunStatus(schedules, run, clock);
        var details = json.mapOf("from_status", previous.name().toLowerCase(Locale.ROOT));
        if (reason != null) {
            details.put("reason", reason.name());
        }
        String text = TextUtil.trimToNull(comment);
        if (text != null) {
            // предел строки журнала: длиннее комментарий нигде не хранится
            details.put("comment", text.length() > MAX_COMMENT ? text.substring(0, MAX_COMMENT) : text);
        }
        var event = audits.save(AuditEventEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .eventType(AuditEvent.RUN_STOP_REQUESTED)
                .eventTime(clock.now())
                .actorType(actorType)
                .actorId(actorId)
                .payloadJson(json.toJson(details))
                .build());
        log.info("runtime_event seq={} run_id={} event_type={} actor_type={} actor_id={} "
                        + "node_execution_id={} gate_id={} payload={}",
                event.getSequenceNo(), event.getRunId(), event.getEventType(),
                event.getActorType().name().toLowerCase(Locale.ROOT), event.getActorId(),
                event.getNodeExecutionId(), event.getGateId(), event.getPayloadJson());
    }
}
