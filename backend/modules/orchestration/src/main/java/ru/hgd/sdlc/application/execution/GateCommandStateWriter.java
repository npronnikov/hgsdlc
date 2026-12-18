package ru.hgd.sdlc.application.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.support.RunScheduleStatus;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.Map;

@Service
@RequiredArgsConstructor
public class GateCommandStateWriter {
    private final ExecutionRunRepository runs;
    private final ExecutionRunScheduleRepository schedules;
    private final ClockPort clock;
    private final AuditTxService audit;

    @Transactional(propagation = Propagation.MANDATORY)
    public void save(RunEntity run, GateInstanceEntity gate, String event, ActorType actorType,
                     String actor, Map<String, Object> details) {
        runs.save(run);
        RunScheduleStatus.updateLastRunStatus(schedules, run, clock);
        audit.appendAuditInCurrentTransaction(run.getId(), gate.getNodeExecutionId(), gate.getId(), event,
                actorType, actor, details, clock.now());
    }
}
