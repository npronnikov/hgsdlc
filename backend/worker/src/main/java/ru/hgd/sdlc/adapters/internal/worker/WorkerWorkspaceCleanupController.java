package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.WorkerWorkspaceCleanupSchedule;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
@Conditional(WorkerExecutionMode.V2Schema.class)
public class WorkerWorkspaceCleanupController {
    private final ObjectProvider<WorkerWorkspaceCleanupJob> cleanup;
    private final ObjectProvider<WorkerWorkspaceCleanupSchedule> schedule;
    private final WorkerRegistrationSession session;
    private final AuthorizationService authorization;

    public WorkerWorkspaceCleanupController(ObjectProvider<WorkerWorkspaceCleanupJob> cleanup,
            ObjectProvider<WorkerWorkspaceCleanupSchedule> schedule, WorkerRegistrationSession session,
            AuthorizationService authorization) {
        this.cleanup = cleanup;
        this.schedule = schedule;
        this.session = session;
        this.authorization = authorization;
    }

    @PostMapping(WorkerWorkspaceCleanupWakeRequest.PATH)
    ResponseEntity<Void> wake(@RequestBody WorkerWorkspaceCleanupWakeRequest request, @AuthenticationPrincipal User actor) {
        authorization.requirePlatformOperator(actor, "Workspace cleanup requires platform operator access");
        if (!request.validTarget()) {
            return ResponseEntity.badRequest().build();
        }
        var target = new Identity(request.workerId(), request.incarnationId());
        var job = cleanup.getIfAvailable();
        if (job == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        return job.wake(target) ? ResponseEntity.accepted().build()
                : ResponseEntity.status(HttpStatus.CONFLICT).build();
    }

    @PostMapping(WorkerWorkspaceCleanupWakeRequest.SCHEDULE_REFRESH_PATH)
    ResponseEntity<Void> refreshSchedule(@RequestBody WorkerWorkspaceCleanupWakeRequest request,
            @AuthenticationPrincipal User actor) {
        authorization.requireSettingsEdit(actor);
        if (!request.validTarget()) {
            return ResponseEntity.badRequest().build();
        }
        if (!new Identity(request.workerId(), request.incarnationId()).equals(session.identity())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        var timer = schedule.getIfAvailable();
        if (timer == null || !timer.reschedule()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        return ResponseEntity.noContent().build();
    }
}
