package ru.hgd.sdlc.adapters.internal.worker;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticsService;
import ru.hgd.sdlc.domain.auth.User;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
@Conditional(WorkerExecutionMode.V2Schema.class)
public class WorkerMcpDiagnosticsController {
    private final WorkerRegistrationSession session;
    private final RuntimeModelSelection selections;
    private final McpDiagnosticsService diagnostics;

    @PostMapping(WorkerMcpDiagnosticsRequest.PATH)
    ResponseEntity<McpDiagnosticResult> diagnose(@RequestBody WorkerMcpDiagnosticsRequest request,
                                                 @AuthenticationPrincipal User actor) {
        var target = session.identity();
        if (!target.workerId().equals(request.workerId()) || !target.incarnationId().equals(request.incarnationId())
                || !session.acceptsWork() || selections.current().settingsRevision() != request.settingsRevision()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        return ResponseEntity.ok(diagnostics.diagnose(actor, request.projectId(), request.command()));
    }
}
