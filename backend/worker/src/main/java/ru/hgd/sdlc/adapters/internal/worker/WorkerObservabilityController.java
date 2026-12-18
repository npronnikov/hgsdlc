package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.context.annotation.Conditional;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.adapters.http.sse.AppLogEventStream;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.result.DiskSpaceInfo;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.serverstate.service.WorkerLiveObservability;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.serverstate.WorkerObservation;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static ru.hgd.sdlc.adapters.internal.worker.WorkerObservabilityHttpContract.INCARNATION_HEADER;
import static ru.hgd.sdlc.adapters.internal.worker.WorkerObservabilityHttpContract.PATH;
import static ru.hgd.sdlc.adapters.internal.worker.WorkerObservabilityHttpContract.WORKER_HEADER;

@RestController
@Conditional(WorkerExecutionMode.V2Schema.class)
public class WorkerObservabilityController {
    private final AuthorizationService authorization;
    private final WorkerLiveObservability workers;
    private final AppLogEventStream logs;

    public WorkerObservabilityController(AuthorizationService authorization, WorkerLiveObservability workers,
            AppLogEventStream logs) {
        this.authorization = authorization;
        this.workers = workers;
        this.logs = logs;
    }

    @GetMapping(PATH + "acp")
    public WorkerObservation<AcpRuntimeStatusSnapshot> acp(@RequestHeader(WORKER_HEADER) String workerId,
            @RequestHeader(INCARNATION_HEADER) UUID incarnation, @AuthenticationPrincipal User user) {
        authorization.requirePlatformOperator(user, "ACP runtime status is available only to platform operators");
        return workers.localAcp(workers.addressedWorker(decode(workerId), incarnation));
    }

    @GetMapping(PATH + "disk")
    public WorkerObservation<DiskSpaceInfo> disk(@RequestHeader(WORKER_HEADER) String workerId,
            @RequestHeader(INCARNATION_HEADER) UUID incarnation, @AuthenticationPrincipal User user) {
        authorization.requireSettingsView(user);
        return workers.localDisk(workers.addressedWorker(decode(workerId), incarnation));
    }

    @GetMapping(PATH + "jobs")
    public WorkerObservation<List<SystemJobSchedule>> jobs(@RequestHeader(WORKER_HEADER) String workerId,
            @RequestHeader(INCARNATION_HEADER) UUID incarnation, @AuthenticationPrincipal User user) {
        authorization.requireSettingsView(user);
        return workers.localJobs(workers.addressedWorker(decode(workerId), incarnation));
    }

    @GetMapping(value = PATH + "logs", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> logs(@RequestHeader(WORKER_HEADER) String workerId,
            @RequestHeader(INCARNATION_HEADER) UUID incarnation, @AuthenticationPrincipal User user) {
        authorization.requireLogsView(user);
        var identity = workers.addressedWorker(decode(workerId), incarnation);
        workers.requireCurrent(identity);
        return logs.open(identity, () -> workers.isCurrent(identity));
    }

    private static String decode(String encoded) {
        return URLDecoder.decode(encoded, StandardCharsets.UTF_8);
    }
}
