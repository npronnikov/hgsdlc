package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.benchmark.BenchmarkGateOwnership.GateTarget;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.service.OwnedGateAdmission;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

@RequiredArgsConstructor
public class OwnedBenchmarkGateApproval {
    private final BenchmarkGateOwnership cases;
    private final OwnedGateAdmission gates;
    private final IdempotencyService idempotency;

    public OperationGateway.Response<AcceptedGateReply> accept(GateTarget target, Identity owner) {
        if (target.kind() != GateKind.HUMAN_APPROVAL) {
            throw new ConflictException("The automatic benchmark Gate does not accept approval");
        }
        UUID gateId = target.gateId();
        String scope = "benchmark_gate_approve:" + target.caseId() + ":" + gateId;
        String key = UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8)).toString();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("gate_id", gateId);
        payload.put("candidate_id", target.candidateId());
        // Earlier API JVMs serialized the two Map.of entries in either order.
        var request = new OperationGateway.Request<>(key, scope, idempotency.hashPayload(payload), AcceptedGateReply.class,
                idempotency.hashPayload(payload.reversed()));
        var command = new ApproveGateCommand(target.gateVersion(), "Benchmark automatic approval", List.of());
        return gates.acceptSystemApproval(gateId, target.candidateId(), command,
                BenchGatePolicyService.benchmarkSystemUser(), request,
                () -> cases.requireAssigned(target, owner), () -> cases.lockAutomaticCase(target, owner));
    }
}
